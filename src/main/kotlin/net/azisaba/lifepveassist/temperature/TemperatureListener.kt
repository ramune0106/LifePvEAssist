package net.azisaba.lifepveassist.temperature

import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.plugin.Plugin

class TemperatureListener(
    private val plugin: Plugin,
    private val configProvider: () -> TemperatureConfig,
    private val store: TemperatureStore,
    private val effects: TemperatureEffectApplier,
    private val task: TemperatureTask,
) : Listener {

    private val mini = MiniMessage.miniMessage()

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val config = configProvider()
        val now = System.currentTimeMillis()
        val state = store.getOrCreate(event.player.uniqueId, config.defaultTemp, now)
        val quitAt = state.lastQuitMillis
        if (quitAt !=null) {
            val elapsedSec = maxOf(0L, (now - quitAt) / 1000L)
            state.temperature = TemperatureRules.recoverOffline(
                state.temperature, config.defaultTemp, elapsedSec,
            config.recoveryDelaySeconds, config.recoveryRatePerSecond,
            )
            state.lastQuitMillis = null
            state.lastChangedMillis = now
        }
        task.evaluateNow(event.player)
    }
    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        effects.clearAllEffects(event.player)
        val state = store.get(event.player.uniqueId) ?: return
        state.bypass = false
        state.lastQuitMillis = System.currentTimeMillis()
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
