package net.azisaba.lifepveassist.temperature

import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player

class TemperatureTask(
    private val configProvider: () -> TemperatureConfig,
    private val store: TemperatureStore,
    private val zones: TemperatureZoneManager,
    private val effects: TemperatureEffectApplier,
    private val heatKey: NamespacedKey,
    private val coldKey: NamespacedKey,
) : Runnable {

    override fun run() {
        val config = configProvider()
        val now = System.currentTimeMillis()
        for (player in Bukkit.getOnlinePlayers()) {
            tickPlayer(player, config, now)
        }
    }

    fun evaluateNow(player: Player) {
        val config = configProvider()
        if (!config.isEnabledWorld(player.world) || player.isDead) return
        val now = System.currentTimeMillis()
        val state = store.getOrCreate(player.uniqueId, config.defaultTemp, now)
        if (isExempt(player, state)) {
            effects.clearAllEffects(player)
            return
        }
        val armor = ArmorResistance.fromPlayer(player, heatKey, coldKey, config.armorMaxBonus)
        val result = TemperatureRules.evaluate(
            temp = state.temperature,
            defaultTemp = config.defaultTemp,
            baseMin = config.baseMinLimit,
            baseMax = config.baseMaxLimit,
            armor = armor,
            stage1Offset = config.stage1Offset,
            stage2Offset = config.stage2Offset,
        )
        effects.apply(player, config, state, result, now)
    }

    fun isExempt(player: Player, state: TemperatureStore.PlayerState?): Boolean {
        if (state?.bypass == true) return true
        return player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR
    }

    private fun tickPlayer(player: Player, config: TemperatureConfig, now: Long) {
        if (!config.isEnabledWorld(player.world)) {
            effects.clearAllEffects(player)
            return
        }
        if (player.isDead) return

        val state = store.getOrCreate(player.uniqueId, config.defaultTemp, now)
        if (isExempt(player, state)) {
            effects.clearAllEffects(player)
            return
        }

        val zone = zones.findAt(player.location)
        if (zone != null) {
            if (state.currentZoneName == zone.name) {
                state.zoneStaySeconds++
            } else {
                state.currentZoneName = zone.name
                state.zoneStaySeconds = 1
            }
            if (state.zoneStaySeconds % zone.intervalSeconds == 0) {
                state.temperature = TemperatureRules.clamp(state.temperature + zone.delta, config.defaultTemp)
                state.lastChangedMillis = now
            }
        } else {
            state.currentZoneName = null
            state.zoneStaySeconds = 0

            val elapsedMillis = now - state.lastChangedMillis
            if (elapsedMillis >= config.recoveryDelaySeconds * 1000L) {
                state.temperature = TemperatureRules.recoverOneSecond(
                    state.temperature,
                    config.defaultTemp,
                    config.recoveryRatePerSecond,
                )
            }
        }

        val armor = ArmorResistance.fromPlayer(player, heatKey, coldKey, config.armorMaxBonus)
        val result = TemperatureRules.evaluate(
            temp = state.temperature,
            defaultTemp = config.defaultTemp,
            baseMin = config.baseMinLimit,
            baseMax = config.baseMaxLimit,
            armor = armor,
            stage1Offset = config.stage1Offset,
            stage2Offset = config.stage2Offset,
        )
        effects.apply(player, config, state, result, now)
    }
}
