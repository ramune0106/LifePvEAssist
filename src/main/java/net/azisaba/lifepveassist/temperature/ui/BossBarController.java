package net.azisaba.lifepveassist.temperature.ui;

import net.azisaba.lifepveassist.temperature.config.TemperatureConfig;
import net.azisaba.lifepveassist.temperature.model.ArmorTempResistance;
import net.azisaba.lifepveassist.temperature.model.TemperatureCalculator;
import net.azisaba.lifepveassist.temperature.model.TemperatureEvaluation;
import net.azisaba.lifepveassist.temperature.model.TemperatureSeverity;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * プレイヤーごとの BossBar を管理し、リアルタイム温度表示を更新するコントローラ。
 */
public class BossBarController {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final DecimalFormat TEMP_FORMAT = new DecimalFormat("0.#", DecimalFormatSymbols.getInstance(Locale.ROOT));

    private final Map<UUID, BossBar> activeBars = new ConcurrentHashMap<>();

    public void update(Player player, TemperatureConfig config, TemperatureEvaluation eval, ArmorTempResistance resistance) {
        TemperatureConfig.BossBarConfig barCfg = config.bossBar();
        if (!barCfg.enabled()) {
            hide(player);
            return;
        }

        if (barCfg.hideWhenNormal()
                && eval.severity() == TemperatureSeverity.NORMAL
                && Math.abs(eval.temperature() - config.defaultTemp()) < 0.05) {
            hide(player);
            return;
        }

        Component title = buildTitle(barCfg, eval, resistance);
        float progress = (float) TemperatureCalculator.computeBossBarProgress(
                eval.temperature(), eval.minLimit(), eval.maxLimit());
        BossBar.Color color = resolveColor(eval.severity());
        BossBar.Overlay overlay = barCfg.overlay();

        showOrUpdateBar(player, title, progress, color, overlay);
    }

    /**
     * 他サーバーがロックを保持中のため読み取り専用モードになっているプレイヤー向けの BossBar 表示を更新します。
     */
    public void updateReadOnly(Player player, TemperatureConfig config, double temperature) {
        TemperatureConfig.BossBarConfig barCfg = config.bossBar();
        if (!barCfg.enabled()) {
            hide(player);
            return;
        }
        String label = barCfg.statusLabels().readOnly();
        Component title = MINI.deserialize(
                label + " <white>温度: <gray>" + formatTemp(temperature) + "℃"
        );
        showOrUpdateBar(player, title, 0.5f, BossBar.Color.WHITE, barCfg.overlay());
    }

    public void hide(Player player) {
        BossBar bar = activeBars.remove(player.getUniqueId());
        if (bar != null) {
            player.hideBossBar(bar);
        }
    }

    public void clearAll() {
        for (Map.Entry<UUID, BossBar> entry : activeBars.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) {
                player.hideBossBar(entry.getValue());
            }
        }
        activeBars.clear();
    }

    private void showOrUpdateBar(Player player, Component title, float progress, BossBar.Color color, BossBar.Overlay overlay) {
        BossBar bar = activeBars.get(player.getUniqueId());
        if (bar == null) {
            bar = BossBar.bossBar(title, progress, color, overlay);
            activeBars.put(player.getUniqueId(), bar);
            player.showBossBar(bar);
        } else {
            bar.name(title);
            bar.progress(progress);
            bar.color(color);
            bar.overlay(overlay);
        }
    }

    private Component buildTitle(
            TemperatureConfig.BossBarConfig barCfg,
            TemperatureEvaluation eval,
            ArmorTempResistance resistance
    ) {
        TemperatureConfig.StatusLabels labels = barCfg.statusLabels();
        String status = switch (eval.severity()) {
            case HOT_STAGE1 -> labels.hotStage1();
            case HOT_STAGE2, HOT_LETHAL -> labels.hotStage2();
            case COLD_STAGE1 -> labels.coldStage1();
            case COLD_STAGE2, COLD_LETHAL -> labels.coldStage2();
            case NORMAL -> labels.normal();
        };

        String tempColor = switch (eval.severity()) {
            case HOT_STAGE1 -> "<yellow>";
            case HOT_STAGE2, HOT_LETHAL -> "<red>";
            case COLD_STAGE1 -> "<aqua>";
            case COLD_STAGE2, COLD_LETHAL -> "<blue>";
            case NORMAL -> "<green>";
        };

        String formatted = barCfg.titleFormat()
                .replace("<status>", status)
                .replace("<temp_color>", tempColor)
                .replace("<temp>", formatTemp(eval.temperature()))
                .replace("<min>", formatTemp(eval.minLimit()))
                .replace("<max>", formatTemp(eval.maxLimit()))
                .replace("<heat_pieces>", String.valueOf(resistance.heatPieces()))
                .replace("<cold_pieces>", String.valueOf(resistance.coldPieces()));

        return MINI.deserialize(formatted);
    }

    private BossBar.Color resolveColor(TemperatureSeverity severity) {
        return switch (severity) {
            case HOT_STAGE1 -> BossBar.Color.YELLOW;
            case HOT_STAGE2, HOT_LETHAL -> BossBar.Color.RED;
            case COLD_STAGE1 -> BossBar.Color.BLUE;
            case COLD_STAGE2, COLD_LETHAL -> BossBar.Color.PURPLE;
            case NORMAL -> BossBar.Color.GREEN;
        };
    }

    public static String formatTemp(double value) {
        double rounded = Math.round(value * 10.0) / 10.0;
        if (rounded == 0.0) {
            rounded = 0.0;
        }
        return TEMP_FORMAT.format(rounded);
    }
}
