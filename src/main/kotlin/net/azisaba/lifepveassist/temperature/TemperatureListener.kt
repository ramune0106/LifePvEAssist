package net.azisaba.lifepveassist.temperature

import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.AsyncPlayerPreLoginEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TemperatureListener(
    private val plugin: Plugin,
    private val configProvider: () -> TemperatureConfig,
    private val store: TemperatureStore,
    private val database: TemperatureDatabase,
    private val effects: TemperatureEffectApplier,
    private val task: TemperatureTask,
) : Listener {

    private val mini = MiniMessage.miniMessage()
    private val pendingLoads = ConcurrentHashMap<UUID, TemperatureDatabase.PlayerRecord>()

    @EventHandler
    fun onPreLogin(event: AsyncPlayerPreLoginEvent) {
        if (event.loginResult != AsyncPlayerPreLoginEvent.Result.ALLOWED) return
        val record = database.loadPlayer(event.uniqueId) ?: return
        pendingLoads[event.uniqueId] = record
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val config = configProvider()
        val now = System.currentTimeMillis()
        val uuid = event.player.uniqueId
        val loaded = pendingLoads.remove(uuid)
        val state = store.getOrCreate(uuid, config.defaultTemp, now)

        if (loaded != null) {
            val elapsedSec = maxOf(0L, (now - loaded.updatedAt) / 1000L)
            state.temperature = TemperatureRules.recoverOffline(
                TemperatureRules.clamp(loaded.temperature, config.defaultTemp),
                config.defaultTemp,
                elapsedSec,
                config.recoveryDelaySeconds,
                config.recoveryRatePerSecond,
            )
            state.lastQuitMillis = null
            state.lastChangedMillis = now
        } else {
            val quitAt = state.lastQuitMillis
            if (quitAt != null) {
                val elapsedSec = maxOf(0L, (now - quitAt) / 1000L)
                state.temperature = TemperatureRules.recoverOffline(
                    state.temperature, config.defaultTemp, elapsedSec,
                    config.recoveryDelaySeconds, config.recoveryRatePerSecond,
                )
                state.lastQuitMillis = null
                state.lastChangedMillis = now
            }
        }
        task.evaluateNow(event.player)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        pendingLoads.remove(uuid)
        effects.clearAllEffects(event.player)
        val state = store.remove(uuid) ?: return
        val temp = state.temperature
        val now = System.currentTimeMillis()
        Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
            database.savePlayer(uuid, temp, now)
        })
    }

    @EventHandler
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        val player = event.player
        val config = configProvider()
        if (!config.isEnabledWorld(player.world)) {
            effects.clearAllEffects(player)
            return
        }
        val state = store.getOrCreate(player.uniqueId, config.defaultTemp, System.currentTimeMillis())
        state.lastChangedMillis = System.currentTimeMillis()
        task.evaluateNow(player)
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onDeath(event: PlayerDeathEvent) {
        val player = event.entity
        val config = configProvider()
        val state = store.get(player.uniqueId) ?: return

        val cause = state.pendingDeathCause
        if (cause != null) {
            val template = when (cause) {
                TemperatureStore.DeathCause.HEAT -> config.heatDeathMessage
                TemperatureStore.DeathCause.COLD -> config.coldDeathMessage
            }
            val formatted = template
                .replace("<player>", player.name)
                .replace("<temp>", TemperatureEffectApplier.formatTemp(state.temperature))
            event.deathMessage(mini.deserialize(formatted))
        }

        state.temperature = config.defaultTemp
        state.lastChangedMillis = System.currentTimeMillis()
        effects.clearAllEffects(player)
    }

    @EventHandler
    fun onRespawn(event: PlayerRespawnEvent) {
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (event.player.isOnline) {
                task.evaluateNow(event.player)
            }
        })
    }
}
