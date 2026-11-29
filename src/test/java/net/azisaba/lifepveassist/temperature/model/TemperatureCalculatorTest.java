package net.azisaba.lifepveassist.temperature.model;

import net.azisaba.lifepveassist.temperature.zone.TemperatureZone;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TemperatureCalculatorTest {

    private TemperatureEvaluation eval(double temp, ArmorTempResistance res) {
        return TemperatureCalculator.evaluate(
                temp, 20.0, -80.0, 100.0, res,
                40.0, 20.0, 20.0, 2, 4
        );
    }

    @Test
    void testClampingAndInvalidNumbers() {
        assertEquals(1000.0, TemperatureCalculator.clampTemperature(9999.0, 20.0));
        assertEquals(-1000.0, TemperatureCalculator.clampTemperature(-9999.0, 20.0));
        assertEquals(20.0, TemperatureCalculator.clampTemperature(Double.NaN, 20.0));
        assertEquals(20.0, TemperatureCalculator.clampTemperature(Double.POSITIVE_INFINITY, 20.0));
        assertEquals(45.5, TemperatureCalculator.clampTemperature(45.5, 20.0));
    }

    @Test
    void testOfflineRecovery() {
        // 10秒以内は回復しない
        assertEquals(90.0, TemperatureCalculator.applyOfflineRecovery(90.0, 20.0, 10, 10, 20.0));
        // 12秒経過 -> 2秒分 (40℃) 回復 -> 50℃
        assertEquals(50.0, TemperatureCalculator.applyOfflineRecovery(90.0, 20.0, 12, 10, 20.0));
        // 長時間経過 -> 20℃で停止
        assertEquals(20.0, TemperatureCalculator.applyOfflineRecovery(90.0, 20.0, 3600, 10, 20.0));
        // 低温側 (-60℃) で12秒経過 -> +40℃ -> -20℃
        assertEquals(-20.0, TemperatureCalculator.applyOfflineRecovery(-60.0, 20.0, 12, 10, 20.0));
        assertEquals(20.0, TemperatureCalculator.applyOfflineRecovery(-60.0, 20.0, 100, 10, 20.0));
    }

    @Test
    void testArmorThresholdsAndFullSetVisualRetention() {
        ArmorTempResistance fullHeat = new ArmorTempResistance(4, 200.0, 0, 0.0);
        TemperatureEvaluation hot2 = eval(280.0, fullHeat);
        assertEquals(300.0, hot2.maxLimit());
        assertFalse(hot2.applySlownessBlindness());
        assertFalse(hot2.applyContinuousDamage());
        assertTrue(hot2.applyHeatVisual());
        assertTrue(hot2.inWarningZone());
        assertFalse(hot2.triggerLethal());

        assertTrue(eval(300.0, fullHeat).triggerLethal());

        // 複合防具2部位 (耐熱2 + 耐冷2)
        ArmorTempResistance hybrid = new ArmorTempResistance(2, 100.0, 2, 100.0);
        TemperatureEvaluation hotH = eval(180.0, hybrid);
        assertFalse(hotH.applySlownessBlindness());
        assertTrue(hotH.applyContinuousDamage());
        TemperatureEvaluation coldH = eval(-160.0, hybrid);
        assertFalse(coldH.applySlownessBlindness());
        assertTrue(coldH.applyContinuousDamage());
        assertTrue(coldH.applyColdVisual());
    }

    @Test
    void testZoneIntersectionAndServerIsolation() {
        TemperatureZone z1 = new TemperatureZone("srv1", "hot_a", "world", 0, 0, 0, 10, 10, 10, 5.0, 10);
        TemperatureZone zOverlap = new TemperatureZone("srv1", "hot_b", "world", 10, 5, 5, 20, 15, 15, 10.0, 10);
        TemperatureZone zDisjoint = new TemperatureZone("srv1", "hot_c", "world", 11, 0, 0, 20, 10, 10, 5.0, 10);
        TemperatureZone zOtherServer = new TemperatureZone("srv2", "hot_a", "world", 0, 0, 0, 10, 10, 10, 5.0, 10);

        assertTrue(z1.intersects(zOverlap));
        assertFalse(z1.intersects(zDisjoint));
        assertFalse(z1.intersects(zOtherServer));
    }

    @Test
    void testStepRecoveryRateZeroDoesNotSnapToDefault() {
        assertEquals(90.0, TemperatureCalculator.stepRecovery(90.0, 20.0, 0.0));
        assertEquals(-60.0, TemperatureCalculator.stepRecovery(-60.0, 20.0, 0.0));
        assertEquals(90.0, TemperatureCalculator.stepRecovery(90.0, 20.0, -5.0));
        assertEquals(70.0, TemperatureCalculator.stepRecovery(90.0, 20.0, 20.0));
        assertEquals(20.0, TemperatureCalculator.stepRecovery(25.0, 20.0, 20.0));
    }

    @Test
    void testArmorBonusCappedAndSafeTempBound() {
        ArmorTempResistance huge = new ArmorTempResistance(4, 5000.0, 4, 5000.0);
        ArmorTempResistance capped = huge.capped(300.0);
        assertEquals(300.0, capped.heatLimitBonus());
        assertEquals(300.0, capped.coldLimitBonus());

        // 0 以下の有限値はボーナス無効（0 にキャップ）、非有限値のみそのまま
        ArmorTempResistance zeroCapped = huge.capped(0.0);
        assertEquals(0.0, zeroCapped.heatLimitBonus());
        assertEquals(0.0, zeroCapped.coldLimitBonus());

        ArmorTempResistance negCapped = huge.capped(-1.0);
        assertEquals(0.0, negCapped.heatLimitBonus());
        assertEquals(0.0, negCapped.coldLimitBonus());

        ArmorTempResistance nanUncapped = huge.capped(Double.NaN);
        assertEquals(5000.0, nanUncapped.heatLimitBonus());
        assertEquals(5000.0, nanUncapped.coldLimitBonus());

        // 未キャップの極端な値でも MAX_SAFE_TEMP / MIN_SAFE_TEMP を超えない
        TemperatureEvaluation evalHuge = eval(1000.0, huge);
        assertEquals(TemperatureCalculator.MAX_SAFE_TEMP, evalHuge.maxLimit());
        assertEquals(TemperatureCalculator.MIN_SAFE_TEMP, evalHuge.minLimit());
        assertTrue(evalHuge.triggerLethal());

        // BossBar 縮退ケース
        assertEquals(0.5, TemperatureCalculator.computeBossBarProgress(20.0, 50.0, 50.0));
        assertEquals(0.5, TemperatureCalculator.computeBossBarProgress(20.0, 100.0, -100.0));
    }

    @Test
    void testApplyLoadedRowReadOnlyWhenLockNotAcquired() {
        long now = 1_000_000L;
        PlayerTemperatureState state = new PlayerTemperatureState(UUID.randomUUID(), 20.0, now);

        // lockAcquired == false -> loaded=false, readOnly=true, dirty=false になること
        assertFalse(TemperatureCalculator.applyLoadedPlayerState(
                state, 42.0, now - 5_000L, true, false, 20.0, 10, 20.0, now));
        assertFalse(state.isLoaded());
        assertTrue(state.isReadOnly());
        assertFalse(state.isDirty());
        assertEquals(42.0, state.getTemperature());

        // lockAcquired == true -> loaded=true, readOnly=false, オフライン回復が適用されること
        assertTrue(TemperatureCalculator.applyLoadedPlayerState(
                state, 90.0, now - 12_000L, true, true, 20.0, 10, 20.0, now));
        assertTrue(state.isLoaded());
        assertFalse(state.isReadOnly());
        assertTrue(state.isDirty());
        assertEquals(50.0, state.getTemperature());
    }
}
