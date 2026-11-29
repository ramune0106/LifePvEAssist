package net.azisaba.lifepveassist.temperature.model;

/**
 * 温度クランプ・評価・自然回復・オフライン回復を行う純粋計算ロジック。
 */
public final class TemperatureCalculator {

    public static final double MIN_SAFE_TEMP = -1000.0;
    public static final double MAX_SAFE_TEMP = 1000.0;

    private TemperatureCalculator() {
    }

    /**
     * 異常値 (NaN / Infinite) を防ぎ、内部温度を [-1000℃, +1000℃] にクランプします。
     */
    public static double clampTemperature(double value, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.clamp(value, MIN_SAFE_TEMP, MAX_SAFE_TEMP);
    }

    public static TemperatureEvaluation evaluate(
            double temp,
            double defaultTemp,
            double baseMinLimit,
            double baseMaxLimit,
            ArmorTempResistance resistance,
            double stage1Offset,
            double stage2Offset,
            double warningOffset,
            int stage1ImmunityPieces,
            int stage2DamageImmunityPieces
    ) {
        double maxLimit = Math.min(MAX_SAFE_TEMP, resistance.effectiveMaxLimit(baseMaxLimit));
        double minLimit = Math.max(MIN_SAFE_TEMP, resistance.effectiveMinLimit(baseMinLimit));

        double hotStage1Threshold = maxLimit - stage1Offset;
        double hotStage2Threshold = maxLimit - stage2Offset;
        double hotWarningThreshold = maxLimit - warningOffset;

        double coldStage1Threshold = minLimit + stage1Offset;
        double coldStage2Threshold = minLimit + stage2Offset;
        double coldWarningThreshold = minLimit + warningOffset;

        boolean isHotSide = temp > defaultTemp;
        boolean isColdSide = temp < defaultTemp;

        TemperatureSeverity severity = TemperatureSeverity.NORMAL;
        boolean triggerLethal = false;
        boolean applyStage1 = false;
        boolean applyStage2Damage = false;
        boolean applyHeatVisual = false;
        boolean applyColdVisual = false;

        if (isHotSide) {
            if (temp >= maxLimit) {
                severity = TemperatureSeverity.HOT_LETHAL;
                triggerLethal = true;
                applyHeatVisual = true;
            } else if (temp >= hotStage2Threshold) {
                severity = TemperatureSeverity.HOT_STAGE2;
                applyStage1 = resistance.heatPieces() < stage1ImmunityPieces;
                applyStage2Damage = resistance.heatPieces() < stage2DamageImmunityPieces;
                applyHeatVisual = true;
            } else if (temp >= hotStage1Threshold) {
                severity = TemperatureSeverity.HOT_STAGE1;
                applyStage1 = resistance.heatPieces() < stage1ImmunityPieces;
            }
        } else if (isColdSide) {
            if (temp <= minLimit) {
                severity = TemperatureSeverity.COLD_LETHAL;
                triggerLethal = true;
                applyColdVisual = true;
            } else if (temp <= coldStage2Threshold) {
                severity = TemperatureSeverity.COLD_STAGE2;
                applyStage1 = resistance.coldPieces() < stage1ImmunityPieces;
                applyStage2Damage = resistance.coldPieces() < stage2DamageImmunityPieces;
                applyColdVisual = true;
            } else if (temp <= coldStage1Threshold) {
                severity = TemperatureSeverity.COLD_STAGE1;
                applyStage1 = resistance.coldPieces() < stage1ImmunityPieces;
            }
        }

        boolean hotWarn = isHotSide && temp >= hotWarningThreshold && !triggerLethal;
        boolean coldWarn = isColdSide && temp <= coldWarningThreshold && !triggerLethal;
        boolean inWarningZone = hotWarn || coldWarn;

        return new TemperatureEvaluation(
                temp,
                minLimit,
                maxLimit,
                severity,
                applyStage1,
                applyStage2Damage,
                applyHeatVisual,
                applyColdVisual,
                inWarningZone,
                hotWarn,
                triggerLethal
        );
    }

    /**
     * 1秒分の自然回復を適用します（デフォルト温度を超えて逆方向へ進まない）。
     */
    public static double stepRecovery(double currentTemp, double defaultTemp, double ratePerSecond) {
        if (ratePerSecond <= 0.0) {
            return currentTemp;
        }
        if (Math.abs(currentTemp - defaultTemp) < 1e-9) {
            return defaultTemp;
        }
        if (currentTemp > defaultTemp) {
            return Math.max(defaultTemp, currentTemp - ratePerSecond);
        }
        return Math.min(defaultTemp, currentTemp + ratePerSecond);
    }

    /**
     * オフライン中の経過秒数に応じた自然回復を適用します。
     */
    public static double applyOfflineRecovery(
            double savedTemp,
            double defaultTemp,
            long elapsedSeconds,
            int delaySeconds,
            double ratePerSecond
    ) {
        double clamped = clampTemperature(savedTemp, defaultTemp);
        if (elapsedSeconds <= delaySeconds || ratePerSecond <= 0.0 || Math.abs(clamped - defaultTemp) < 1e-9) {
            return clamped;
        }
        long recoverySeconds = elapsedSeconds - delaySeconds;
        double totalDelta = recoverySeconds * ratePerSecond;
        if (!Double.isFinite(totalDelta)) {
            return defaultTemp;
        }
        if (clamped > defaultTemp) {
            return Math.max(defaultTemp, clamped - totalDelta);
        }
        return Math.min(defaultTemp, clamped + totalDelta);
    }

    /**
     * Join 時の DB 読み込み結果（温度・ロック取得成否）を {@link PlayerTemperatureState} へ反映します。
     * ロックを取得できなかった場合は読み取り専用モード ({@code loaded=false, readOnly=true}) にして {@code false} を返します。
     *
     * @return ロックを取得して通常管理を開始できた場合は {@code true}、読み取り専用モードの場合は {@code false}
     */
    public static boolean applyLoadedPlayerState(
            PlayerTemperatureState state,
            double dbTemperature,
            long previousUpdatedAtMillis,
            boolean existed,
            boolean lockAcquired,
            double defaultTemp,
            int recoveryDelaySeconds,
            double recoveryRatePerSecond,
            long loadedAtMillis
    ) {
        if (!lockAcquired) {
            state.setTemperature(dbTemperature);
            state.setLoaded(false);
            state.setReadOnly(true);
            state.setDirty(false);
            return false;
        }
        double effectiveTemp = computeEffectiveTemperature(
                dbTemperature, previousUpdatedAtMillis, existed,
                defaultTemp, recoveryDelaySeconds, recoveryRatePerSecond, loadedAtMillis
        );
        boolean recoveredOffline = existed && Math.abs(effectiveTemp - dbTemperature) > 1e-6;
        state.setTemperature(effectiveTemp);
        state.setLastExternalChangeMillis(loadedAtMillis);
        state.setDirty(recoveredOffline);
        state.setReadOnly(false);
        state.setLoaded(true);
        return true;
    }

    /**
     * DB から読み込んだ行と経過時間から、オフライン回復適用後の実効温度を算出します。
     */
    public static double computeEffectiveTemperature(
            double dbTemperature,
            long previousUpdatedAtMillis,
            boolean existed,
            double defaultTemp,
            int recoveryDelaySeconds,
            double recoveryRatePerSecond,
            long loadedAtMillis
    ) {
        if (!existed) {
            return defaultTemp;
        }
        long elapsedSec = Math.max(0L, (loadedAtMillis - previousUpdatedAtMillis) / 1000L);
        return applyOfflineRecovery(
                dbTemperature,
                defaultTemp,
                elapsedSec,
                recoveryDelaySeconds,
                recoveryRatePerSecond
        );
    }

    /**
     * 現在温度と上下の即死ラインから BossBar の進捗率 [0.0, 1.0] を算出します。
     */
    public static double computeBossBarProgress(double currentTemp, double minLimit, double maxLimit) {
        double span = maxLimit - minLimit;
        if (span <= 0.0) {
            return 0.5;
        }
        double ratio = (currentTemp - minLimit) / span;
        return Math.clamp(ratio, 0.0, 1.0);
    }
}
