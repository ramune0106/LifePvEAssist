package net.azisaba.lifepveassist.temperature.model;

/**
 * プレイヤーの装備防具（4部位）から算出される温度耐性の集計結果。
 * 耐熱（高温側）と耐冷（低温側）は独立して集計されます。
 */
public record ArmorTempResistance(
        int heatPieces,
        double heatLimitBonus,
        int coldPieces,
        double coldLimitBonus
) {
    public static final ArmorTempResistance NONE = new ArmorTempResistance(0, 0.0, 0, 0.0);

    /**
     * 耐性ボーナスに上限 ({@code maxBonus}) を適用します。
     * 0 以下の有限値を指定した場合は 0 に制限（防具ボーナス無効）します。
     */
    public ArmorTempResistance capped(double maxBonus) {
        if (!Double.isFinite(maxBonus)) {
            return this;
        }
        double cap = Math.max(0.0, maxBonus);
        return new ArmorTempResistance(
                heatPieces,
                Math.min(heatLimitBonus, cap),
                coldPieces,
                Math.min(coldLimitBonus, cap)
        );
    }

    public double effectiveMaxLimit(double baseMaxLimit) {
        return baseMaxLimit + heatLimitBonus;
    }

    public double effectiveMinLimit(double baseMinLimit) {
        return baseMinLimit - coldLimitBonus;
    }
}
