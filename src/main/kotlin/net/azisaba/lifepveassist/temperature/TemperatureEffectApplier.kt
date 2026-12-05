package net.azisaba.lifepveassist.temperature

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.WorldBorder
import org.bukkit.entity.Player
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Duration
import java.util.Locale
import java.util.UUID

class TemperatureEffectApplier {

    private val mini = MiniMessage.miniMessage()
    private val bossBars = HashMap<UUID, BossBar>()
    private val savedBorders = HashMap<UUID, WorldBorder?>()
    private val activeRedBorders = HashMap<UUID, WorldBorder>()
    private val frozenPlayers = HashSet<UUID>()

    fun apply(
        player: Player,
        config: TemperatureConfig,
        state: TemperatureStore.PlayerState,
        result: TemperatureRules.Result,
        nowMillis: Long,
    ) {
        updateBossBar(player, result)

        if (result.stage.isLethal) {
            killByTemperature(player, state, result.stage.isHot)
            return
        }

        if (result.applyStage1Debuff) {
            player.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 60, 1, true, false, true))
            player.addPotionEffect(PotionEffect(PotionEffectType.BLINDNESS, 60, 0, true, false, true))
        }

        if (result.applyStage2Damage) {
            applyDamage(player, config, state, result.stage.isHot)
            if (player.isDead) return
        }

        updateVisuals(player, config, result)

        if (result.applyVisual && nowMillis - state.lastWarningMillis >= config.warningIntervalSeconds * 1000L) {
            state.lastWarningMillis = nowMillis
            sendWarning(player, config, result)
        }
    }

    fun clearAllEffects(player: Player) {
        hideBossBar(player)
        clearRedOverlay(player)
        clearFreezeOverlay(player)
    }

    fun shutdown() {
        for ((uuid, bar) in bossBars) {
            Bukkit.getPlayer(uuid)?.hideBossBar(bar)
        }
        bossBars.clear()
        for (uuid in activeRedBorders.keys.toList()) {
            Bukkit.getPlayer(uuid)?.let { clearRedOverlay(it) }
        }
        for (uuid in frozenPlayers.toList()) {
            Bukkit.getPlayer(uuid)?.let { clearFreezeOverlay(it) }
        }
    }

    private fun updateBossBar(player: Player, result: TemperatureRules.Result) {
        val (label, color, barColor) = when (result.stage) {
            TemperatureRules.Stage.NORMAL -> Triple("<green>[安定]", "<green>", BossBar.Color.GREEN)
            TemperatureRules.Stage.HOT_STAGE1 -> Triple("<yellow>[高温注意]", "<yellow>", BossBar.Color.YELLOW)
            TemperatureRules.Stage.HOT_STAGE2, TemperatureRules.Stage.HOT_LETHAL -> Triple("<red><bold>[高温危険]", "<red>", BossBar.Color.RED)
            TemperatureRules.Stage.COLD_STAGE1 -> Triple("<aqua>[低温注意]", "<aqua>", BossBar.Color.BLUE)
            TemperatureRules.Stage.COLD_STAGE2, TemperatureRules.Stage.COLD_LETHAL -> Triple("<blue><bold>[低温危険]", "<blue>", BossBar.Color.PURPLE)
        }

        val title = mini.deserialize(
            "$label <white>温度: $color${formatTemp(result.temp)}℃ " +
                "<gray>[<aqua>${formatTemp(result.minLimit)}℃ <gray>～ <red>${formatTemp(result.maxLimit)}℃<gray>]"
        )
        val span = result.maxLimit - result.minLimit
        val progress = if (span <= 0.0) 0.5f else ((result.temp - result.minLimit) / span).coerceIn(0.0, 1.0).toFloat()

        val bar = bossBars[player.uniqueId]
        if (bar == null) {
            val created = BossBar.bossBar(title, progress, barColor, BossBar.Overlay.NOTCHED_10)
            bossBars[player.uniqueId] = created
            player.showBossBar(created)
        } else {
            bar.name(title)
            bar.progress(progress)
            bar.color(barColor)
        }
    }

    private fun hideBossBar(player: Player) {
        bossBars.remove(player.uniqueId)?.let { player.hideBossBar(it) }
    }

    private fun applyDamage(player: Player, config: TemperatureConfig, state: TemperatureStore.PlayerState, isHot: Boolean) {
        if (player.isDead || player.health <= 0.0) return
        if (!config.bypassArmorDamage) {
            player.damage(config.damageAmount)
            return
        }
        var remaining = config.damageAmount
        val absorbed = minOf(player.absorptionAmount, remaining)
        if (absorbed > 0.0) {
            player.absorptionAmount -= absorbed
            remaining -= absorbed
        }
        if (remaining <= 0.0) return

        val nextHealth = (player.health - remaining).coerceAtLeast(0.0)
        if (nextHealth <= 0.0) {
            killByTemperature(player, state, isHot)
        } else {
            player.health = nextHealth
        }
    }

    private fun killByTemperature(player: Player, state: TemperatureStore.PlayerState, isHot: Boolean) {
        clearRedOverlay(player)
        clearFreezeOverlay(player)
        state.pendingDeathCause = if (isHot) TemperatureStore.DeathCause.HEAT else TemperatureStore.DeathCause.COLD
        try {
            player.health = 0.0
        } finally {
            state.pendingDeathCause = null
        }
    }

    private fun updateVisuals(player: Player, config: TemperatureConfig, result: TemperatureRules.Result) {
        val showHeat = result.applyVisual && result.stage.isHot && config.heatRedOverlay
        if (showHeat) applyRedOverlay(player) else clearRedOverlay(player)

        val showCold = result.applyVisual && !result.stage.isHot && config.coldFreezeOverlay
        if (showCold) {
            player.lockFreezeTicks(true)
            player.freezeTicks = 140
            frozenPlayers.add(player.uniqueId)
        } else {
            clearFreezeOverlay(player)
        }
    }

    private fun applyRedOverlay(player: Player) {
        val real = player.world.worldBorder
        val existing = activeRedBorders[player.uniqueId]
        if (existing != null && player.worldBorder === existing) {
            existing.center = real.center
            existing.size = real.size
            return
        }
        savedBorders[player.uniqueId] = player.worldBorder
        val red = Bukkit.createWorldBorder().apply {
            center = real.center
            size = real.size
            damageAmount = 0.0
            damageBuffer = 0.0
            warningDistance = Int.MAX_VALUE
        }
        activeRedBorders[player.uniqueId] = red
        player.worldBorder = red
    }

    private fun clearRedOverlay(player: Player) {
        val red = activeRedBorders.remove(player.uniqueId) ?: return
        val prev = savedBorders.remove(player.uniqueId)
        if (player.worldBorder === red) {
            player.worldBorder = prev
        }
    }

    private fun clearFreezeOverlay(player: Player) {
        if (frozenPlayers.remove(player.uniqueId)) {
            player.lockFreezeTicks(false)
            player.freezeTicks = 0
        }
    }

    private fun sendWarning(player: Player, config: TemperatureConfig, result: TemperatureRules.Result) {
        val titleText = if (result.stage.isHot) config.warningHeatTitle else config.warningColdTitle
        val limit = if (result.stage.isHot) result.maxLimit else result.minLimit
        val subText = config.warningSubtitle
            .replace("<temp>", formatTemp(result.temp))
            .replace("<limit>", formatTemp(limit))
        val times = Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1500), Duration.ofMillis(500))
        player.showTitle(Title.title(mini.deserialize(titleText), mini.deserialize(subText), times))
        player.playSound(Sound.sound(Key.key("minecraft:block.note_block.pling"), Sound.Source.MASTER, 1.0f, 0.6f))
    }

    companion object {
        private val TEMP_FORMAT = DecimalFormat("0.#", DecimalFormatSymbols.getInstance(Locale.ROOT))

        fun formatTemp(value: Double): String {
            val rounded = Math.round(value * 10.0) / 10.0
            return TEMP_FORMAT.format(if (rounded == -0.0) 0.0 else rounded)
        }
    }
}
