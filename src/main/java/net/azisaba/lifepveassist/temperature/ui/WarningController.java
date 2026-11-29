package net.azisaba.lifepveassist.temperature.ui;

import net.azisaba.lifepveassist.temperature.config.TemperatureConfig;
import net.azisaba.lifepveassist.temperature.model.PlayerTemperatureState;
import net.azisaba.lifepveassist.temperature.model.TemperatureEvaluation;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.entity.Player;

import java.time.Duration;

/**
 * 即死ライン前の警告 Title・サウンドを config 指定間隔で表示するコントローラ。
 */
public class WarningController {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    public void update(
            Player player,
            TemperatureConfig.WarningConfig warningCfg,
            PlayerTemperatureState state,
            TemperatureEvaluation eval,
            long nowMillis
    ) {
        if (!warningCfg.enabled()) {
            return;
        }

        if (!eval.inWarningZone()) {
            state.setLastWarningMillis(0L);
            return;
        }

        long intervalMillis = warningCfg.intervalSeconds() * 1000L;
        if (state.getLastWarningMillis() != 0L && (nowMillis - state.getLastWarningMillis()) < intervalMillis) {
            return;
        }

        state.setLastWarningMillis(nowMillis);

        TemperatureConfig.WarningAlertConfig alert = eval.hotWarning() ? warningCfg.heat() : warningCfg.cold();
        Component titleComp = MINI.deserialize(replacePlaceholders(alert.title(), eval));
        Component subtitleComp = MINI.deserialize(replacePlaceholders(alert.subtitle(), eval));

        Title.Times times = Title.Times.times(
                Duration.ofMillis(warningCfg.fadeInTicks() * 50L),
                Duration.ofMillis(warningCfg.stayTicks() * 50L),
                Duration.ofMillis(warningCfg.fadeOutTicks() * 50L)
        );
        player.showTitle(Title.title(titleComp, subtitleComp, times));

        playSoundSafely(player, alert.sound(), alert.soundVolume(), alert.soundPitch());
    }

    private String replacePlaceholders(String template, TemperatureEvaluation eval) {
        return template
                .replace("<temp>", BossBarController.formatTemp(eval.temperature()))
                .replace("<min>", BossBarController.formatTemp(eval.minLimit()))
                .replace("<max>", BossBarController.formatTemp(eval.maxLimit()));
    }

    private void playSoundSafely(Player player, String soundKey, float volume, float pitch) {
        if (soundKey == null || soundKey.isBlank()) {
            return;
        }
        try {
            Key key = Key.key(soundKey.trim());
            player.playSound(Sound.sound(key, Sound.Source.MASTER, volume, pitch));
        } catch (Exception ignored) {
        }
    }
}
