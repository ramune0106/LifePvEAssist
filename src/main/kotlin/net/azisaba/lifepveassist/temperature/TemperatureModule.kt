package net.azisaba.lifepveassist.temperature

import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.event.HandlerList
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.io.File

class TemperatureModule(private val plugin: JavaPlugin) {

    private val heatKey = NamespacedKey(plugin, "temp_heat")
    private val coldKey = NamespacedKey(plugin, "temp_cold")

    private val store = TemperatureStore()
    private val zones = TemperatureZoneManager(File(plugin.dataFolder, "temperature_zones.yml"))
    private val effects = TemperatureEffectApplier()
    private var config: TemperatureConfig = TemperatureConfig()

    private val task = TemperatureTask({ config }, store, zones, effects, heatKey, coldKey)
    private val lifecycleListener = TemperatureListener(plugin, { config }, store, effects, task)
    private val mythicListener = TemperatureMythicListener({ config }, store, task)

    val command = TemperatureCommand({ config }, store, zones, task, effects, heatKey, coldKey, ::reload)

    private var tickTask: BukkitTask? = null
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
            zones.load()
            startRuntime()
            for (player in Bukkit.getOnlinePlayers()) {
                task.evaluateNow(player)
            }
        } else {
            stopRuntime()
        }
    }

    fun disable() {
        stopRuntime()
    }

    private fun startRuntime() {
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
        plugin.logger.info("[Temperature] 温度管理機能を有効化しました (worlds=${config.enabledWorlds})")
    }

    private fun stopRuntime() {
        tickTask?.cancel()
        tickTask = null
        if (listenersRegistered) {
            HandlerList.unregisterAll(lifecycleListener)
            HandlerList.unregisterAll(mythicListener)
            listenersRegistered = false
        }
        effects.shutdown()
        store.clear()
    }
}
