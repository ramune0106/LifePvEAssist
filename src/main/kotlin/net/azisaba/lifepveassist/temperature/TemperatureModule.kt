package net.azisaba.lifepveassist.temperature

import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.event.HandlerList
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask

class TemperatureModule(private val plugin: JavaPlugin) {

    private val heatKey = NamespacedKey(plugin, "temp_heat")
    private val coldKey = NamespacedKey(plugin, "temp_cold")

    private val store = TemperatureStore()
    private val database = TemperatureDatabase(plugin.logger)
    private val zones = TemperatureZoneManager(plugin, database)
    private val effects = TemperatureEffectApplier()
    private var config: TemperatureConfig = TemperatureConfig()

    private val task = TemperatureTask({ config }, store, zones, effects, heatKey, coldKey)
    private val lifecycleListener = TemperatureListener(plugin, { config }, store, database, effects, task)
    private val mythicListener = TemperatureMythicListener({ config }, store, task)

    val command = TemperatureCommand({ config }, store, zones, task, effects, heatKey, coldKey, ::reload)

    private var tickTask: BukkitTask? = null
    private var saveTask: BukkitTask? = null
    private var listenersRegistered = false

    fun enable() {
        config = TemperatureConfig.load(plugin.config.getConfigurationSection("temperature"), plugin.logger)
        if (!config.isEnabled) {
            plugin.logger.info("[Temperature] enabled-worlds が空のため待機状態で起動しました。")
            return
        }
        startRuntime()
    }

    fun reload() {
        plugin.reloadConfig()
        config = TemperatureConfig.load(plugin.config.getConfigurationSection("temperature"), plugin.logger)
        if (config.isEnabled) {
            if (startRuntime()) {
                for (player in Bukkit.getOnlinePlayers()) {
                    task.evaluateNow(player)
                }
            }
        } else {
            stopRuntime()
        }
    }

    fun disable() {
        stopRuntime()
    }

    private fun startRuntime(): Boolean {
        if (!database.isConnected && !database.connect(plugin.config.getConfigurationSection("database"))) {
            stopRuntime()
            return false
        }
        zones.load()
        if (!listenersRegistered) {
            val pm = plugin.server.pluginManager
            pm.registerEvents(lifecycleListener, plugin)
            if (pm.getPlugin("MythicMobs") != null) {
                pm.registerEvents(mythicListener, plugin)
            }
            listenersRegistered = true
        }
        if (tickTask == null) {
            tickTask = Bukkit.getScheduler().runTaskTimer(plugin, task, 20L, 20L)
        }
        if (saveTask == null) {
            saveTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
                val entries = store.snapshot(System.currentTimeMillis())
                if (entries.isNotEmpty()) {
                    Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
                        database.savePlayersBatch(entries)
                    })
                }
            }, 1200L, 1200L)
        }
        plugin.logger.info("[Temperature] 温度管理機能を有効化しました (worlds=${config.enabledWorlds})")
        return true
    }

    private fun stopRuntime() {
        tickTask?.cancel()
        tickTask = null
        saveTask?.cancel()
        saveTask = null
        if (listenersRegistered) {
            HandlerList.unregisterAll(lifecycleListener)
            HandlerList.unregisterAll(mythicListener)
            listenersRegistered = false
        }
        val remaining = store.snapshot(System.currentTimeMillis())
        if (remaining.isNotEmpty() && database.isConnected) {
            database.savePlayersBatch(remaining)
        }
        database.close()
        zones.clear()
        effects.shutdown()
        store.clear()
    }
}
