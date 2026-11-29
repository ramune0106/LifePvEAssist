package net.azisaba.lifepveassist.temperature

import io.lumine.mythic.api.adapters.AbstractEntity
import io.lumine.mythic.api.skills.ITargetedEntitySkill
import io.lumine.mythic.api.skills.SkillResult
import io.lumine.mythic.api.skills.conditions.IEntityCondition
import io.lumine.mythic.bukkit.events.MythicConditionLoadEvent
import io.lumine.mythic.bukkit.events.MythicMechanicLoadEvent
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener

class TemperatureMythicListener(
    private val configProvider: () -> TemperatureConfig,
    private val store: TemperatureStore,
    private val task: TemperatureTask,
) : Listener {

    @EventHandler
    fun onMechanicLoad(event: MythicMechanicLoadEvent) {
        when (event.mechanicName.lowercase()) {
            "addtemp", "tempadd" -> {
                val amount = event.config.getDouble(arrayOf("amount", "a"), 0.0)
                event.register(ITargetedEntitySkill { _, target ->
                    applyToPlayer(target) { player, config, now ->
                        store.addTemperature(player.uniqueId, amount, config.defaultTemp, now)
                        task.evaluateNow(player)
                    }
                })
            }
            "settemp", "tempset" -> {
                val amount = event.config.getDouble(arrayOf("amount", "a"), configProvider().defaultTemp)
                event.register(ITargetedEntitySkill { _, target ->
                    applyToPlayer(target) { player, config, now ->
                        store.setTemperature(player.uniqueId, amount, config.defaultTemp, now)
                        task.evaluateNow(player)
                    }
                })
            }
            "resettemp", "tempreset" -> {
                event.register(ITargetedEntitySkill { _, target ->
                    applyToPlayer(target) { player, config, now ->
                        store.setTemperature(player.uniqueId, config.defaultTemp, config.defaultTemp, now)
                        task.evaluateNow(player)
                    }
                })
            }
        }
    }

    @EventHandler
    fun onConditionLoad(event: MythicConditionLoadEvent) {
        val condName = event.conditionName.lowercase()
        if (condName != "temperature" && condName != "tempinrange") return
        val min = event.config.getDouble(arrayOf("min"), Double.NEGATIVE_INFINITY)
        val max = event.config.getDouble(arrayOf("max"), Double.POSITIVE_INFINITY)
        event.register(IEntityCondition { entity ->
            val player = entity.bukkitEntity as? Player ?: return@IEntityCondition false
            val config = configProvider()
            if (!config.isEnabledWorld(player.world)) return@IEntityCondition false
            val temp = store.get(player.uniqueId)?.temperature ?: config.defaultTemp
            temp in min..max
        })
    }

    private fun applyToPlayer(
        target: AbstractEntity,
        action: (Player, TemperatureConfig, Long) -> Unit,
    ): SkillResult {
        val player = target.bukkitEntity as? Player ?: return SkillResult.INVALID_TARGET
        val config = configProvider()
        if (!config.isEnabledWorld(player.world)) return SkillResult.CONDITION_FAILED
        val state = store.get(player.uniqueId)
        if (task.isExempt(player, state)) return SkillResult.CONDITION_FAILED
        action(player, config, System.currentTimeMillis())
        return SkillResult.SUCCESS
    }
}
