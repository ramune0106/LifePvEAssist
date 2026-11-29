package net.azisaba.lifepveassist.temperature

object TemperatureRules {

    const val MIN_TEMP = -1000.0
    const val MAX_TEMP = 1000.0

    enum class Stage {
        NORMAL,
        HOT_STAGE1, HOT_STAGE2, HOT_LETHAL,
        COLD_STAGE1, COLD_STAGE2, COLD_LETHAL;

        val isLethal: Boolean get() = this == HOT_LETHAL || this == COLD_LETHAL
        val isHot: Boolean get() = this == HOT_STAGE1 || this == HOT_STAGE2 || this == HOT_LETHAL
    }

    data class Result(
        val temp: Double,
        val minLimit: Double,
        val maxLimit: Double,
        val stage: Stage,
        val applyStage1Debuff: Boolean,
        val applyStage2Damage: Boolean,
        val applyVisual: Boolean,
    )

    fun clamp(value: Double, fallback: Double): Double =
        if (!value.isFinite()) fallback else value.coerceIn(MIN_TEMP, MAX_TEMP)

    fun recoverOneSecond(current: Double, defaultTemp: Double, rate: Double): Double = when {
        rate <= 0.0 -> current
        current > defaultTemp -> maxOf(defaultTemp, current - rate)
        current < defaultTemp -> minOf(defaultTemp, current + rate)
        else -> defaultTemp
    }
    fun recoverOffline(
        current: Double,
        defaultTemp: Double,
        elapsedSeconds: Long,
        delaySeconds: Int,
        ratePerSecond: Double,
    ): Double {
        if(elapsedSeconds <= delaySeconds || ratePerSecond <= 0.0) return current
        val recoverSeconds = elapsedSeconds - delaySeconds
        val totalDelta = recoverSeconds * ratePerSecond
        return recoverOneSecond(current, defaultTemp, totalDelta)
    }

    fun evaluate(
        temp: Double,
        defaultTemp: Double,
        baseMin: Double,
        baseMax: Double,
        armor: ArmorResistance,
        stage1Offset: Double,
        stage2Offset: Double,
    ): Result {
        val maxLimit = minOf(MAX_TEMP, baseMax + armor.heatBonus)
        val minLimit = maxOf(MIN_TEMP, baseMin - armor.coldBonus)

        val stage = when {
            temp > defaultTemp && temp >= maxLimit -> Stage.HOT_LETHAL
            temp > defaultTemp && temp >= maxLimit - stage2Offset -> Stage.HOT_STAGE2
            temp > defaultTemp && temp >= maxLimit - stage1Offset -> Stage.HOT_STAGE1
            temp < defaultTemp && temp <= minLimit -> Stage.COLD_LETHAL
            temp < defaultTemp && temp <= minLimit + stage2Offset -> Stage.COLD_STAGE2
            temp < defaultTemp && temp <= minLimit + stage1Offset -> Stage.COLD_STAGE1
            else -> Stage.NORMAL
        }

        val pieces = if (stage.isHot) armor.heatPieces else armor.coldPieces
        val debuff = stage in setOf(Stage.HOT_STAGE1, Stage.HOT_STAGE2, Stage.COLD_STAGE1, Stage.COLD_STAGE2) && pieces < 2
        val damage = stage in setOf(Stage.HOT_STAGE2, Stage.COLD_STAGE2) && pieces < 4
        val visual = stage in setOf(Stage.HOT_STAGE2, Stage.HOT_LETHAL, Stage.COLD_STAGE2, Stage.COLD_LETHAL)

        return Result(temp, minLimit, maxLimit, stage, debuff, damage, visual)
    }
}
