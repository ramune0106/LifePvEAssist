package net.azisaba.lifepveassist.temperature

import org.bukkit.World
import org.bukkit.configuration.ConfigurationSection
import java.util.logging.Logger

data class TemperatureConfig(
    val enabledWorlds: Set<String> = emptySet(),
    val defaultTemp: Double = 20.0,
    val baseMinLimit: Double = -80.0,
    val baseMaxLimit: Double = 100.0,
    val recoveryDelaySeconds: Int = 10,
    val recoveryRatePerSecond: Double = 20.0,
    val armorMaxBonus: Double = 300.0,
    val stage1Offset: Double = 40.0,
    val stage2Offset: Double = 20.0,
    val damageAmount: Double = 2.0,
    val bypassArmorDamage: Boolean = true,
    val heatRedOverlay: Boolean = true,
    val coldFreezeOverlay: Boolean = true,
    val warningIntervalSeconds: Int = 5,
    val warningHeatTitle: String = "<red><bold>⚠ 高温警告 ⚠",
    val warningColdTitle: String = "<aqua><bold>⚠ 低温警告 ⚠",
    val warningSubtitle: String = "<gray>現在 <white><temp>℃ <gray>(即死ライン: <limit>℃)",
    val heatDeathMessage: String = "<red><bold><player> は灼熱の高温に耐えられず力尽きた... (<temp>℃)",
    val coldDeathMessage: String = "<aqua><bold><player> は極寒の低温に耐えられず凍え死んだ... (<temp>℃)",
) {
    val isEnabled: Boolean get() = enabledWorlds.isNotEmpty()

    fun isEnabledWorld(world: World): Boolean = world.name.lowercase() in enabledWorlds

    companion object {
        fun load(section: ConfigurationSection?, logger: Logger): TemperatureConfig {
            if (section == null) return TemperatureConfig()

            val worlds = section.getStringList("enabled-worlds")
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()

            var defaultTemp = section.getDouble("default", 20.0)
            var baseMin = section.getDouble("base-min-limit", -80.0)
            var baseMax = section.getDouble("base-max-limit", 100.0)
            if (!defaultTemp.isFinite() || !baseMin.isFinite() || !baseMax.isFinite()
                || baseMin >= baseMax || defaultTemp <= baseMin || defaultTemp >= baseMax
            ) {
                logger.warning("[Temperature] 基本温度範囲が不正なため既定値 (-80 / 20 / 100) を使用します。")
                defaultTemp = 20.0
                baseMin = -80.0
                baseMax = 100.0
            }

            val delay = section.getInt("recovery.delay-seconds", 10).coerceAtLeast(0)
            val rate = section.getDouble("recovery.rate-per-second", 20.0).takeIf { it.isFinite() && it >= 0.0 } ?: 20.0
            val maxBonus = section.getDouble("armor.max-bonus", 300.0).takeIf { it.isFinite() && it >= 0.0 } ?: 300.0

            val stage1 = section.getDouble("penalties.stage1.offset-from-lethal", 40.0)
                .takeIf { it.isFinite() && it > 0.0 } ?: 40.0
            var stage2 = section.getDouble("penalties.stage2.offset-from-lethal", 20.0)
                .takeIf { it.isFinite() && it > 0.0 } ?: 20.0
            if (stage2 > stage1) {
                logger.warning("[Temperature] stage2.offset-from-lethal は stage1 以下にしてください。補正します。")
                stage2 = minOf(20.0, stage1)
            }

            return TemperatureConfig(
                enabledWorlds = worlds,
                defaultTemp = defaultTemp,
                baseMinLimit = baseMin,
                baseMaxLimit = baseMax,
                recoveryDelaySeconds = delay,
                recoveryRatePerSecond = rate,
                armorMaxBonus = maxBonus,
                stage1Offset = stage1,
                stage2Offset = stage2,
                damageAmount = section.getDouble("penalties.stage2.damage.amount", 2.0)
                    .takeIf { it.isFinite() && it > 0.0 } ?: 2.0,
                bypassArmorDamage = section.getBoolean("penalties.stage2.damage.bypass-armor", true),
                heatRedOverlay = section.getBoolean("penalties.stage2.visual-effects.heat-red-overlay", true),
                coldFreezeOverlay = section.getBoolean("penalties.stage2.visual-effects.cold-freeze-overlay", true),
                warningIntervalSeconds = section.getInt("warning.interval-seconds", 5).coerceAtLeast(1),
                warningHeatTitle = section.getString("warning.heat-title") ?: "<red><bold>⚠ 高温警告 ⚠",
                warningColdTitle = section.getString("warning.cold-title") ?: "<aqua><bold>⚠ 低温警告 ⚠",
                warningSubtitle = section.getString("warning.subtitle")
                    ?: "<gray>現在 <white><temp>℃ <gray>(即死ライン: <limit>℃)",
                heatDeathMessage = section.getString("penalties.lethal.heat-death-message")
                    ?: "<red><bold><player> は灼熱の高温に耐えられず力尽きた... (<temp>℃)",
                coldDeathMessage = section.getString("penalties.lethal.cold-death-message")
                    ?: "<aqua><bold><player> は極寒の低温に耐えられず凍え死んだ... (<temp>℃)",
            )
        }
    }
}
