package net.azisaba.lifepveassist.temperature.config;

import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

/**
 * config.yml の {@code temperature:} セクションを不変 (immutable) スナップショットとして保持する設定クラス。
 * 関連する設定項目ごとにレコードクラスへ分割し、リロード時は新しいインスタンスを生成して
 * {@code volatile} 参照をアトミックに差し替えます。
 */
public record TemperatureConfig(
        String serverName,
        Set<String> enabledWorlds,
        double defaultTemp,
        double baseMaxLimit,
        double baseMinLimit,
        RecoveryConfig recovery,
        StorageConfig storage,
        ArmorConfig armor,
        PenaltyConfig penalties,
        WarningConfig warning,
        BossBarConfig bossBar,
        int previewDurationSeconds
) {

    /**
     * 自然回復およびオフライン回復に関する設定。
     */
    public record RecoveryConfig(
            int delaySeconds,
            double ratePerSecond
    ) {
        public static final RecoveryConfig DEFAULTS = new RecoveryConfig(10, 20.0);

        static RecoveryConfig fromSection(ConfigurationSection section, Logger logger) {
            if (section == null) {
                return DEFAULTS;
            }
            int delay = section.getInt("delay-seconds", DEFAULTS.delaySeconds);
            if (delay < 0) {
                warn(logger, "recovery.delay-seconds は 0 以上を指定してください。既定値 (" + DEFAULTS.delaySeconds + ") を使用します。");
                delay = DEFAULTS.delaySeconds;
            }
            double rate = section.getDouble("rate-per-second", DEFAULTS.ratePerSecond);
            if (!Double.isFinite(rate) || rate < 0.0) {
                warn(logger, "recovery.rate-per-second が不正なため既定値 (" + DEFAULTS.ratePerSecond + ") を使用します。");
                rate = DEFAULTS.ratePerSecond;
            }
            return new RecoveryConfig(delay, rate);
        }
    }

    /**
     * DB 保存・Join 待機・ロック有効期限に関する設定。
     */
    public record StorageConfig(
            int saveIntervalSeconds,
            long joinLoadMaxWaitMillis,
            long lockTimeoutMillis
    ) {
        public static final StorageConfig DEFAULTS = new StorageConfig(60, 2000L, 180_000L);

        static StorageConfig fromSection(ConfigurationSection section, Logger logger) {
            if (section == null) {
                return DEFAULTS;
            }
            int saveInterval = Math.max(10, section.getInt("save-interval-seconds", DEFAULTS.saveIntervalSeconds));
            long joinMaxWait = Math.max(0L, section.getLong("join-load-max-wait-millis", DEFAULTS.joinLoadMaxWaitMillis));
            long lockTimeoutSec = Math.max(3L, section.getLong("lock-timeout-seconds", DEFAULTS.lockTimeoutMillis / 1000L));
            long minLockTimeoutSec = (long) saveInterval * 3L;
            if (lockTimeoutSec < minLockTimeoutSec) {
                warn(logger, "storage.lock-timeout-seconds (" + lockTimeoutSec + "s) が save-interval-seconds * 3 ("
                        + minLockTimeoutSec + "s) より小さいため、" + minLockTimeoutSec + "s に引き上げます。");
                lockTimeoutSec = minLockTimeoutSec;
            }
            return new StorageConfig(saveInterval, joinMaxWait, lockTimeoutSec * 1000L);
        }
    }

    /**
     * 防具による温度耐性・無効化部位数・ボーナス上限の設定。
     * {@code maxBonus == 0.0} は防具ボーナスの無効化（上限 0℃）を意味します。
     */
    public record ArmorConfig(
            int stage1ImmunityPieces,
            int stage2DamageImmunityPieces,
            double maxBonus
    ) {
        public static final ArmorConfig DEFAULTS = new ArmorConfig(2, 4, 300.0);

        static ArmorConfig fromSection(ConfigurationSection section, Logger logger) {
            if (section == null) {
                return DEFAULTS;
            }
            int stage1Immunity = Math.max(1, section.getInt("stage1-immunity-pieces", DEFAULTS.stage1ImmunityPieces));
            int stage2Immunity = Math.max(1, section.getInt("stage2-damage-immunity-pieces", DEFAULTS.stage2DamageImmunityPieces));
            double maxBonus = nonNegativeOrDefault(
                    section.getDouble("max-bonus", DEFAULTS.maxBonus),
                    DEFAULTS.maxBonus, logger, "armor.max-bonus"
            );
            return new ArmorConfig(stage1Immunity, stage2Immunity, maxBonus);
        }
    }

    /**
     * 第1段階デメリット（鈍足・盲目）の設定。
     */
    public record Stage1PenaltyConfig(
            double offsetFromLethal,
            boolean slownessEnabled,
            int slownessAmplifier,
            boolean blindnessEnabled,
            int blindnessAmplifier,
            int effectDurationTicks
    ) {
        public static final Stage1PenaltyConfig DEFAULTS = new Stage1PenaltyConfig(40.0, true, 1, true, 0, 60);

        static Stage1PenaltyConfig fromSection(ConfigurationSection section, Logger logger) {
            if (section == null) {
                return DEFAULTS;
            }
            double offset = nonNegativeOrDefault(
                    section.getDouble("offset-from-lethal", DEFAULTS.offsetFromLethal),
                    DEFAULTS.offsetFromLethal, logger, "penalties.stage1.offset-from-lethal"
            );
            ConfigurationSection slowness = section.getConfigurationSection("slowness");
            boolean slownessEnabled = slowness == null ? DEFAULTS.slownessEnabled : slowness.getBoolean("enabled", DEFAULTS.slownessEnabled);
            int slownessAmp = slowness == null ? DEFAULTS.slownessAmplifier : Math.max(0, slowness.getInt("amplifier", DEFAULTS.slownessAmplifier));

            ConfigurationSection blindness = section.getConfigurationSection("blindness");
            boolean blindnessEnabled = blindness == null ? DEFAULTS.blindnessEnabled : blindness.getBoolean("enabled", DEFAULTS.blindnessEnabled);
            int blindnessAmp = blindness == null ? DEFAULTS.blindnessAmplifier : Math.max(0, blindness.getInt("amplifier", DEFAULTS.blindnessAmplifier));

            int effectDuration = Math.max(20, section.getInt("effect-duration-ticks", DEFAULTS.effectDurationTicks));
            return new Stage1PenaltyConfig(offset, slownessEnabled, slownessAmp, blindnessEnabled, blindnessAmp, effectDuration);
        }
    }

    /**
     * 第2段階デメリット（継続ダメージ・視界演出）の設定。
     */
    public record Stage2PenaltyConfig(
            double offsetFromLethal,
            boolean damageEnabled,
            double damageAmount,
            int damageIntervalSeconds,
            boolean damageBypassArmor,
            boolean heatFireOverlay,
            boolean coldFreezeOverlay,
            int coldFreezeTicks
    ) {
        public static final Stage2PenaltyConfig DEFAULTS = new Stage2PenaltyConfig(20.0, true, 2.0, 1, true, true, true, 140);

        static Stage2PenaltyConfig fromSection(
                ConfigurationSection section,
                double stage1Offset,
                double recoveryRatePerSecond,
                Logger logger
        ) {
            if (section == null) {
                double offset = Math.min(DEFAULTS.offsetFromLethal, stage1Offset);
                checkStage1BandWidth(stage1Offset, offset, recoveryRatePerSecond, logger);
                return new Stage2PenaltyConfig(
                        offset, DEFAULTS.damageEnabled, DEFAULTS.damageAmount, DEFAULTS.damageIntervalSeconds,
                        DEFAULTS.damageBypassArmor, DEFAULTS.heatFireOverlay, DEFAULTS.coldFreezeOverlay, DEFAULTS.coldFreezeTicks
                );
            }
            double offset = nonNegativeOrDefault(
                    section.getDouble("offset-from-lethal", DEFAULTS.offsetFromLethal),
                    DEFAULTS.offsetFromLethal, logger, "penalties.stage2.offset-from-lethal"
            );
            if (offset > stage1Offset) {
                warn(logger, "penalties.stage2.offset-from-lethal (" + offset + ") は stage1 ("
                        + stage1Offset + ") 以下にしてください。既定値 (20.0) または stage1 以下に補正します。");
                offset = Math.min(DEFAULTS.offsetFromLethal, stage1Offset);
            }
            checkStage1BandWidth(stage1Offset, offset, recoveryRatePerSecond, logger);

            ConfigurationSection damage = section.getConfigurationSection("damage");
            boolean damageEnabled = damage == null ? DEFAULTS.damageEnabled : damage.getBoolean("enabled", DEFAULTS.damageEnabled);
            double damageAmount = damage == null
                    ? DEFAULTS.damageAmount
                    : nonNegativeOrDefault(damage.getDouble("amount", DEFAULTS.damageAmount), DEFAULTS.damageAmount, logger, "penalties.stage2.damage.amount");
            int damageInterval = damage == null ? DEFAULTS.damageIntervalSeconds : Math.max(1, damage.getInt("interval-seconds", DEFAULTS.damageIntervalSeconds));
            boolean bypassArmor = damage == null ? DEFAULTS.damageBypassArmor : damage.getBoolean("bypass-armor", DEFAULTS.damageBypassArmor);

            ConfigurationSection visuals = section.getConfigurationSection("visual-effects");
            boolean heatOverlay = DEFAULTS.heatFireOverlay;
            boolean coldOverlay = DEFAULTS.coldFreezeOverlay;
            int freezeTicks = DEFAULTS.coldFreezeTicks;
            if (visuals != null) {
                heatOverlay = visuals.contains("heat-red-overlay")
                        ? visuals.getBoolean("heat-red-overlay", DEFAULTS.heatFireOverlay)
                        : visuals.getBoolean("heat-fire-overlay", DEFAULTS.heatFireOverlay);
                coldOverlay = visuals.getBoolean("cold-freeze-overlay", DEFAULTS.coldFreezeOverlay);
                freezeTicks = Math.max(0, visuals.getInt("cold-freeze-ticks", DEFAULTS.coldFreezeTicks));
            }
            return new Stage2PenaltyConfig(offset, damageEnabled, damageAmount, damageInterval, bypassArmor, heatOverlay, coldOverlay, freezeTicks);
        }

        private static void checkStage1BandWidth(double stage1Offset, double stage2Offset, double recoveryRatePerSecond, Logger logger) {
            double bandWidth = stage1Offset - stage2Offset;
            if (bandWidth <= 0.0) {
                warn(logger, "penalties.stage1.offset-from-lethal (" + stage1Offset + ") と stage2 ("
                        + stage2Offset + ") の差が 0 以下のため、第1段階 (STAGE1) が到達不能になります。");
            } else if (recoveryRatePerSecond > 0.0 && bandWidth < recoveryRatePerSecond) {
                warn(logger, "stage1 と stage2 の幅 (" + bandWidth + "℃) が recovery.rate-per-second ("
                        + recoveryRatePerSecond + "℃/s) より狭いため、第1段階デメリットが 1 秒で通過して観測できない可能性があります。");
            }
        }
    }

    /**
     * 即死時のカスタム死亡メッセージ設定。
     */
    public record LethalPenaltyConfig(
            String heatDeathMessage,
            String coldDeathMessage
    ) {
        public static final LethalPenaltyConfig DEFAULTS = new LethalPenaltyConfig(
                "<red><bold><player> は灼熱の高温に耐えられず力尽きた... (<temp>℃)",
                "<aqua><bold><player> は極寒の低温に耐えられず凍え死んだ... (<temp>℃)"
        );

        static LethalPenaltyConfig fromSection(ConfigurationSection section) {
            if (section == null) {
                return DEFAULTS;
            }
            return new LethalPenaltyConfig(
                    section.getString("heat-death-message", DEFAULTS.heatDeathMessage),
                    section.getString("cold-death-message", DEFAULTS.coldDeathMessage)
            );
        }
    }

    /**
     * 温度ペナルティ全体（第1段階・第2段階・即死）の設定。
     */
    public record PenaltyConfig(
            Stage1PenaltyConfig stage1,
            Stage2PenaltyConfig stage2,
            LethalPenaltyConfig lethal
    ) {
        public static final PenaltyConfig DEFAULTS = new PenaltyConfig(
                Stage1PenaltyConfig.DEFAULTS,
                Stage2PenaltyConfig.DEFAULTS,
                LethalPenaltyConfig.DEFAULTS
        );

        static PenaltyConfig fromSection(ConfigurationSection section, double recoveryRatePerSecond, Logger logger) {
            if (section == null) {
                return DEFAULTS;
            }
            Stage1PenaltyConfig s1 = Stage1PenaltyConfig.fromSection(section.getConfigurationSection("stage1"), logger);
            Stage2PenaltyConfig s2 = Stage2PenaltyConfig.fromSection(
                    section.getConfigurationSection("stage2"), s1.offsetFromLethal(), recoveryRatePerSecond, logger);
            LethalPenaltyConfig lethal = LethalPenaltyConfig.fromSection(section.getConfigurationSection("lethal"));
            return new PenaltyConfig(s1, s2, lethal);
        }
    }

    /**
     * 高温側または低温側の警告テキスト・サウンド設定。
     */
    public record WarningAlertConfig(
            String title,
            String subtitle,
            String sound,
            float soundVolume,
            float soundPitch
    ) {
        public static final WarningAlertConfig HEAT_DEFAULTS = new WarningAlertConfig(
                "<red><bold>⚠ 高温警告 ⚠",
                "<gold>現在 <temp>℃ <gray>(即死ライン: <max>℃)",
                "minecraft:block.note_block.pling", 1.0f, 0.6f
        );
        public static final WarningAlertConfig COLD_DEFAULTS = new WarningAlertConfig(
                "<aqua><bold>⚠ 低温警告 ⚠",
                "<white>現在 <temp>℃ <gray>(即死ライン: <min>℃)",
                "minecraft:block.note_block.pling", 1.0f, 0.5f
        );

        static WarningAlertConfig fromSection(ConfigurationSection section, WarningAlertConfig defaults) {
            if (section == null) {
                return defaults;
            }
            return new WarningAlertConfig(
                    section.getString("title", defaults.title),
                    section.getString("subtitle", defaults.subtitle),
                    section.getString("sound", defaults.sound),
                    (float) section.getDouble("sound-volume", defaults.soundVolume),
                    (float) section.getDouble("sound-pitch", defaults.soundPitch)
            );
        }
    }

    /**
     * 警告 Title および警告音の設定。
     */
    public record WarningConfig(
            boolean enabled,
            double offsetFromLethal,
            int intervalSeconds,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks,
            WarningAlertConfig heat,
            WarningAlertConfig cold
    ) {
        public static final WarningConfig DEFAULTS = new WarningConfig(
                true, 20.0, 5, 5, 30, 10,
                WarningAlertConfig.HEAT_DEFAULTS,
                WarningAlertConfig.COLD_DEFAULTS
        );

        static WarningConfig fromSection(ConfigurationSection section, double stage2Offset, Logger logger) {
            if (section == null) {
                double offset = Math.min(DEFAULTS.offsetFromLethal, stage2Offset);
                return new WarningConfig(
                        DEFAULTS.enabled, offset, DEFAULTS.intervalSeconds,
                        DEFAULTS.fadeInTicks, DEFAULTS.stayTicks, DEFAULTS.fadeOutTicks,
                        DEFAULTS.heat, DEFAULTS.cold
                );
            }
            boolean enabled = section.getBoolean("enabled", DEFAULTS.enabled);
            double offset = nonNegativeOrDefault(
                    section.getDouble("offset-from-lethal", DEFAULTS.offsetFromLethal),
                    DEFAULTS.offsetFromLethal, logger, "warning.offset-from-lethal"
            );
            if (offset > stage2Offset) {
                warn(logger, "warning.offset-from-lethal (" + offset + ") は stage2 (" + stage2Offset + ") 以下にクランプします。");
                offset = stage2Offset;
            }
            int interval = Math.max(1, section.getInt("interval-seconds", DEFAULTS.intervalSeconds));
            int fadeIn = Math.max(0, section.getInt("fade-in-ticks", DEFAULTS.fadeInTicks));
            int stay = Math.max(1, section.getInt("stay-ticks", DEFAULTS.stayTicks));
            int fadeOut = Math.max(0, section.getInt("fade-out-ticks", DEFAULTS.fadeOutTicks));
            WarningAlertConfig heat = WarningAlertConfig.fromSection(section.getConfigurationSection("heat"), WarningAlertConfig.HEAT_DEFAULTS);
            WarningAlertConfig cold = WarningAlertConfig.fromSection(section.getConfigurationSection("cold"), WarningAlertConfig.COLD_DEFAULTS);
            return new WarningConfig(enabled, offset, interval, fadeIn, stay, fadeOut, heat, cold);
        }
    }

    /**
     * BossBar に表示する各状態ラベルのテキスト設定。
     */
    public record StatusLabels(
            String normal,
            String hotStage1,
            String hotStage2,
            String coldStage1,
            String coldStage2,
            String readOnly
    ) {
        public static final StatusLabels DEFAULTS = new StatusLabels(
                "<green>[安定]",
                "<yellow>[高温注意]",
                "<red><bold>[高温危険]",
                "<aqua>[低温注意]",
                "<blue><bold>[低温危険]",
                "<gray>[同期待機中・読取専用]"
        );

        static StatusLabels fromSection(ConfigurationSection section) {
            if (section == null) {
                return DEFAULTS;
            }
            return new StatusLabels(
                    section.getString("normal", DEFAULTS.normal),
                    section.getString("hot-stage1", DEFAULTS.hotStage1),
                    section.getString("hot-stage2", DEFAULTS.hotStage2),
                    section.getString("cold-stage1", DEFAULTS.coldStage1),
                    section.getString("cold-stage2", DEFAULTS.coldStage2),
                    section.getString("read-only", DEFAULTS.readOnly)
            );
        }
    }

    /**
     * 温度表示用 BossBar の設定。
     */
    public record BossBarConfig(
            boolean enabled,
            boolean hideWhenNormal,
            BossBar.Overlay overlay,
            String titleFormat,
            StatusLabels statusLabels
    ) {
        public static final BossBarConfig DEFAULTS = new BossBarConfig(
                true,
                false,
                BossBar.Overlay.NOTCHED_10,
                "<status> <white>温度: <temp_color><temp>℃ <gray>[<aqua><min>℃ <gray>～ <red><max>℃<gray>]",
                StatusLabels.DEFAULTS
        );

        static BossBarConfig fromSection(ConfigurationSection section) {
            if (section == null) {
                return DEFAULTS;
            }
            boolean enabled = section.getBoolean("enabled", DEFAULTS.enabled);
            boolean hideWhenNormal = section.getBoolean("hide-when-normal", DEFAULTS.hideWhenNormal);
            BossBar.Overlay overlay;
            try {
                overlay = BossBar.Overlay.valueOf(section.getString("overlay", "NOTCHED_10").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                overlay = DEFAULTS.overlay;
            }
            String titleFormat = section.getString("title-format", DEFAULTS.titleFormat);
            StatusLabels labels = StatusLabels.fromSection(section.getConfigurationSection("status-labels"));
            return new BossBarConfig(enabled, hideWhenNormal, overlay, titleFormat, labels);
        }
    }

    public static TemperatureConfig fromSection(ConfigurationSection cfg, Logger logger) {
        if (cfg == null) {
            return defaults();
        }

        String serverName = cfg.getString("server-name", "default");
        if (serverName == null || serverName.isBlank()) {
            serverName = "default";
        } else {
            serverName = serverName.trim();
        }

        Set<String> worlds = new HashSet<>();
        for (String w : cfg.getStringList("enabled-worlds")) {
            if (w != null && !w.isBlank()) {
                worlds.add(w.trim().toLowerCase(Locale.ROOT));
            }
        }

        double defaultTemp = cfg.getDouble("default", 20.0);
        double baseMaxLimit = cfg.getDouble("base-max-limit", 100.0);
        double baseMinLimit = cfg.getDouble("base-min-limit", -80.0);
        if (!Double.isFinite(defaultTemp) || !Double.isFinite(baseMaxLimit) || !Double.isFinite(baseMinLimit)
                || baseMinLimit >= baseMaxLimit || defaultTemp <= baseMinLimit || defaultTemp >= baseMaxLimit) {
            warn(logger, "temperature の基本温度範囲 (default/base-min-limit/base-max-limit) が不正なため既定値 (20 / -80 / 100) を使用します。");
            defaultTemp = 20.0;
            baseMinLimit = -80.0;
            baseMaxLimit = 100.0;
        }

        RecoveryConfig recovery = RecoveryConfig.fromSection(cfg.getConfigurationSection("recovery"), logger);
        StorageConfig storage = StorageConfig.fromSection(cfg.getConfigurationSection("storage"), logger);
        ArmorConfig armor = ArmorConfig.fromSection(cfg.getConfigurationSection("armor"), logger);
        PenaltyConfig penalties = PenaltyConfig.fromSection(cfg.getConfigurationSection("penalties"), recovery.ratePerSecond(), logger);
        WarningConfig warning = WarningConfig.fromSection(cfg.getConfigurationSection("warning"), penalties.stage2().offsetFromLethal(), logger);
        BossBarConfig bossBar = BossBarConfig.fromSection(cfg.getConfigurationSection("bossbar"));

        ConfigurationSection zonesSection = cfg.getConfigurationSection("zones");
        int previewDuration = zonesSection == null ? 10 : Math.max(1, zonesSection.getInt("preview-duration-seconds", 10));

        return new TemperatureConfig(
                serverName,
                Collections.unmodifiableSet(worlds),
                defaultTemp,
                baseMaxLimit,
                baseMinLimit,
                recovery,
                storage,
                armor,
                penalties,
                warning,
                bossBar,
                previewDuration
        );
    }

    public static TemperatureConfig defaults() {
        return new TemperatureConfig(
                "default",
                Set.of(),
                20.0,
                100.0,
                -80.0,
                RecoveryConfig.DEFAULTS,
                StorageConfig.DEFAULTS,
                ArmorConfig.DEFAULTS,
                PenaltyConfig.DEFAULTS,
                WarningConfig.DEFAULTS,
                BossBarConfig.DEFAULTS,
                10
        );
    }

    public boolean isFeatureEnabled() {
        return !enabledWorlds.isEmpty();
    }

    public boolean isEnabledWorld(World world) {
        return world != null && isEnabledWorld(world.getName());
    }

    public boolean isEnabledWorld(String worldName) {
        return worldName != null && enabledWorlds.contains(worldName.toLowerCase(Locale.ROOT));
    }

    private static double nonNegativeOrDefault(double val, double def, Logger logger, String key) {
        if (!Double.isFinite(val) || val < 0.0) {
            warn(logger, key + " は 0 以上の数値である必要があります。既定値 (" + def + ") を使用します。");
            return def;
        }
        return val;
    }

    private static void warn(Logger logger, String message) {
        if (logger != null) {
            logger.warning("[Temperature] " + message);
        }
    }
}
