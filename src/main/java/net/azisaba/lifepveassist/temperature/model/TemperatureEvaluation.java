package net.azisaba.lifepveassist.temperature.model;

/**
 * プレイヤーの現在温度・防具耐性・設定値から算出された 1 回分の評価結果。
 * 有効即死ライン、深刻度、適用すべきデメリット・視界演出・警告・即死判定を保持します。
 */
public record TemperatureEvaluation(
        double temperature,
        double minLimit,
        double maxLimit,
        TemperatureSeverity severity,
        boolean applySlownessBlindness,
        boolean applyContinuousDamage,
        boolean applyHeatVisual,
        boolean applyColdVisual,
        boolean inWarningZone,
        boolean hotWarning,
        boolean triggerLethal
) {
}
