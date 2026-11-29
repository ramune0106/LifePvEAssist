package net.azisaba.lifepveassist.temperature.model;

/**
 * プレイヤーの現在温度が属する危険度（深刻度）の段階。
 * BossBar の色・ラベル表示やデメリット適用の判定に使用します。
 */
public enum TemperatureSeverity {
    NORMAL,
    HOT_STAGE1,
    HOT_STAGE2,
    HOT_LETHAL,
    COLD_STAGE1,
    COLD_STAGE2,
    COLD_LETHAL;

    public boolean isHot() {
        return this == HOT_STAGE1 || this == HOT_STAGE2 || this == HOT_LETHAL;
    }
}
