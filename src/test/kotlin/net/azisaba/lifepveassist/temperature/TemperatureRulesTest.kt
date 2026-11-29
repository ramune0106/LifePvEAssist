package net.azisaba.lifepveassist.temperature

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TemperatureRulesTest {

    @Test
    fun `clamp handles finite bounds and non-finite fallback`() {
        assertEquals(35.0, TemperatureRules.clamp(35.0, 20.0))
        assertEquals(TemperatureRules.MAX_TEMP, TemperatureRules.clamp(9999.0, 20.0))
        assertEquals(TemperatureRules.MIN_TEMP, TemperatureRules.clamp(-9999.0, 20.0))
        assertEquals(20.0, TemperatureRules.clamp(Double.NaN, 20.0))
        assertEquals(20.0, TemperatureRules.clamp(Double.POSITIVE_INFINITY, 20.0))
    }

    @Test
    fun `recoverOneSecond moves toward defaultTemp without overshooting`() {
        assertEquals(28.0, TemperatureRules.recoverOneSecond(30.0, 20.0, 2.0))
        assertEquals(20.0, TemperatureRules.recoverOneSecond(21.0, 20.0, 5.0))
        assertEquals(12.0, TemperatureRules.recoverOneSecond(10.0, 20.0, 2.0))
        assertEquals(20.0, TemperatureRules.recoverOneSecond(19.0, 20.0, 5.0))
        assertEquals(50.0, TemperatureRules.recoverOneSecond(50.0, 20.0, 0.0))
    }

    @Test
    fun `recoverOffline keeps temperature when relogged within delay`() {
        // 10秒遅延に対して 5秒・10秒で再ログインした場合は温度が維持される（リログ逃げ対策）
        assertEquals(85.0, TemperatureRules.recoverOffline(85.0, 20.0, elapsedSeconds = 5, delaySeconds = 10, ratePerSecond = 2.0))
        assertEquals(85.0, TemperatureRules.recoverOffline(85.0, 20.0, elapsedSeconds = 10, delaySeconds = 10, ratePerSecond = 2.0))
        assertEquals(-40.0, TemperatureRules.recoverOffline(-40.0, 20.0, elapsedSeconds = 3, delaySeconds = 10, ratePerSecond = 2.0))
    }

    @Test
    fun `recoverOffline recovers proportionally after delay and stops at defaultTemp`() {
        // 12秒経過（遅延10秒超過分 = 2秒 × 2.0℃/s = 4℃回復）
        assertEquals(81.0, TemperatureRules.recoverOffline(85.0, 20.0, elapsedSeconds = 12, delaySeconds = 10, ratePerSecond = 2.0))
        // 60秒経過すれば通常温度(20℃)で止まる
        assertEquals(20.0, TemperatureRules.recoverOffline(85.0, 20.0, elapsedSeconds = 60, delaySeconds = 10, ratePerSecond = 2.0))
        // 低温側も通常温度(20℃)へ向かって回復する
        assertEquals(-36.0, TemperatureRules.recoverOffline(-40.0, 20.0, elapsedSeconds = 12, delaySeconds = 10, ratePerSecond = 2.0))
        assertEquals(20.0, TemperatureRules.recoverOffline(-40.0, 20.0, elapsedSeconds = 60, delaySeconds = 10, ratePerSecond = 2.0))
    }

    @Test
    fun `evaluate determines hot and cold stages correctly`() {
        fun eval(temp: Double, armor: ArmorResistance = ArmorResistance.NONE) =
            TemperatureRules.evaluate(
                temp = temp,
                defaultTemp = 20.0,
                baseMin = -50.0,
                baseMax = 100.0,
                armor = armor,
                stage1Offset = 30.0,
                stage2Offset = 15.0,
            )

        assertEquals(TemperatureRules.Stage.NORMAL, eval(20.0).stage)
        assertEquals(TemperatureRules.Stage.HOT_STAGE1, eval(70.0).stage)
        assertEquals(TemperatureRules.Stage.HOT_STAGE2, eval(85.0).stage)
        assertEquals(TemperatureRules.Stage.HOT_LETHAL, eval(100.0).stage)
        assertEquals(TemperatureRules.Stage.COLD_STAGE1, eval(-20.0).stage)
        assertEquals(TemperatureRules.Stage.COLD_STAGE2, eval(-35.0).stage)
        assertEquals(TemperatureRules.Stage.COLD_LETHAL, eval(-50.0).stage)
    }

    @Test
    fun `evaluate applies armor limit bonus and 2-piece and 4-piece set effects`() {
        val twoPieces = ArmorResistance(heatPieces = 2, heatBonus = 20.0, coldPieces = 0, coldBonus = 0.0)
        val res2 = TemperatureRules.evaluate(
            temp = 105.0, // maxLimit = 120, stage2 = 105..119
            defaultTemp = 20.0,
            baseMin = -50.0,
            baseMax = 100.0,
            armor = twoPieces,
            stage1Offset = 30.0,
            stage2Offset = 15.0,
        )
        assertEquals(120.0, res2.maxLimit)
        assertEquals(TemperatureRules.Stage.HOT_STAGE2, res2.stage)
        assertFalse(res2.applyStage1Debuff) // 2部位でデバフ無効
        assertTrue(res2.applyStage2Damage)  // 4部位未満なのでダメージあり
        assertTrue(res2.applyVisual)

        val fourPieces = ArmorResistance(heatPieces = 4, heatBonus = 40.0, coldPieces = 0, coldBonus = 0.0)
        val res4 = TemperatureRules.evaluate(
            temp = 125.0, // maxLimit = 140, stage2 = 125..139
            defaultTemp = 20.0,
            baseMin = -50.0,
            baseMax = 100.0,
            armor = fourPieces,
            stage1Offset = 30.0,
            stage2Offset = 15.0,
        )
        assertEquals(140.0, res4.maxLimit)
        assertEquals(TemperatureRules.Stage.HOT_STAGE2, res4.stage)
        assertFalse(res4.applyStage1Debuff) // 2部位以上なのでデバフ無効
        assertFalse(res4.applyStage2Damage) // 4部位でダメージも無効
        assertTrue(res4.applyVisual)
    }
}
