package net.azisaba.lifepveassist.temperature

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.plugin.Plugin

data class TemperatureZone(
    val name: String,
    val worldName: String,
    val minX: Int, val minY: Int, val minZ: Int,
    val maxX: Int, val maxY: Int, val maxZ: Int,
    val delta: Double,
    val intervalSeconds: Int,
) {
    // プレイヤーの座標がこの箱の中に入っているか判定
    fun contains(loc: Location): Boolean {
        if (!loc.world.name.equals(worldName, ignoreCase = true)) return false
        val x = loc.blockX
        val y = loc.blockY
        val z = loc.blockZ
        return x in minX..maxX && y in minY..maxY && z in minZ..maxZ
    }
}

class TemperatureZoneManager(
    private val plugin: Plugin,
    private val database: TemperatureDatabase,
) {
    // 名前（小文字）→ ゾーン の名簿（メインスレッド専用）
    private val zones = LinkedHashMap<String, TemperatureZone>()

    fun load() {
        zones.clear()
        for (zone in database.loadZones()) {
            zones[zone.name.lowercase()] = zone
        }
    }

    fun add(zone: TemperatureZone) {
        zones[zone.name.lowercase()] = zone
        Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
            database.saveZone(zone)
        })
    }

    fun remove(name: String): Boolean {
        val removed = zones.remove(name.lowercase()) != null
        if (removed) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
                database.deleteZone(name)
            })
        }
        return removed
    }

    fun clear() {
        zones.clear()
    }

    fun all(): Collection<TemperatureZone> = zones.values

    // 指定座標を含むゾーンのうち、変化量の絶対値が最大の 1 件を返す
    fun findAt(loc: Location): TemperatureZone? =
        zones.values.filter { it.delta != 0.0 && it.contains(loc) }.maxByOrNull { kotlin.math.abs(it.delta) }
}
