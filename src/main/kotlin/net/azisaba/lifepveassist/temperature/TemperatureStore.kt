package net.azisaba.lifepveassist.temperature

import java.util.UUID

class TemperatureStore {

    enum class DeathCause { HEAT, COLD }

    class PlayerState(
        var temperature: Double,
        var lastChangedMillis: Long,
        var lastWarningMillis: Long = 0L,
        var lastQuitMillis: Long? = null,
        var currentZoneName: String? = null,
        var zoneStaySeconds: Int = 0,
        var bypass: Boolean = false,
        var pendingDeathCause: DeathCause? = null,
    )

    private val states = HashMap<UUID, PlayerState>()

    fun getOrCreate(uuid: UUID, defaultTemp: Double, nowMillis: Long): PlayerState =
        states.getOrPut(uuid) { PlayerState(defaultTemp, nowMillis) }

    fun get(uuid: UUID): PlayerState? = states[uuid]

    fun remove(uuid: UUID): PlayerState? = states.remove(uuid)

    fun setTemperature(uuid: UUID, value: Double, defaultTemp: Double, nowMillis: Long): PlayerState {
        val state = getOrCreate(uuid, defaultTemp, nowMillis)
        state.temperature = TemperatureRules.clamp(value, defaultTemp)
        state.lastChangedMillis = nowMillis
        return state
    }

    fun addTemperature(uuid: UUID, delta: Double, defaultTemp: Double, nowMillis: Long): PlayerState {
        val state = getOrCreate(uuid, defaultTemp, nowMillis)
        state.temperature = TemperatureRules.clamp(state.temperature + delta, defaultTemp)
        state.lastChangedMillis = nowMillis
        return state
    }

    fun snapshot(nowMillis: Long): List<Triple<UUID, Double, Long>> =
        states.map { (uuid, state) -> Triple(uuid, state.temperature, nowMillis) }

    fun clear() {
        states.clear()
    }
}
