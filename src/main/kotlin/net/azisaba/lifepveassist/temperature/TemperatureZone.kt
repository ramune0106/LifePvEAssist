package net.azisaba.lifepveassist.temperature

import org.bukkit.Location
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File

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

class TemperatureZoneManager(private val file: File) {

    // 名前（小文字）→ ゾーン の名簿
    private val zones = LinkedHashMap<String, TemperatureZone>()

    fun load() {
        zones.clear()
        if (!file.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(file)
        val sec = yaml.getConfigurationSection("zones") ?: return
        for (key in sec.getKeys(false)) {
            val z = sec.getConfigurationSection(key) ?: continue
            val world = z.getString("world") ?: continue
            val x1 = z.getInt("min-x"); val x2 = z.getInt("max-x")
            val y1 = z.getInt("min-y"); val y2 = z.getInt("max-y")
            val z1 = z.getInt("min-z"); val z2 = z.getInt("max-z")
            val delta = z.getDouble("delta", 0.0)
            val interval = z.getInt("interval-seconds", 1).coerceAtLeast(1)
            zones[key.lowercase()] = TemperatureZone(
                key, world,
                minOf(x1, x2), minOf(y1, y2), minOf(z1, z2),
                maxOf(x1, x2), maxOf(y1, y2), maxOf(z1, z2),
                delta, interval,
            )
        }
    }

    fun save() {
        val yaml = YamlConfiguration()
        for (zone in zones.values) {
            val path = "zones.${zone.name}"
            yaml.set("$path.world", zone.worldName)
            yaml.set("$path.min-x", zone.minX); yaml.set("$path.max-x", zone.maxX)
            yaml.set("$path.min-y", zone.minY); yaml.set("$path.max-y", zone.maxY)
            yaml.set("$path.min-z", zone.minZ); yaml.set("$path.max-z", zone.maxZ)
            yaml.set("$path.delta", zone.delta)
            yaml.set("$path.interval-seconds", zone.intervalSeconds)
        }
        yaml.save(file)
    }

    fun add(zone: TemperatureZone) {
        zones[zone.name.lowercase()] = zone
        save()
    }

    fun remove(name: String): Boolean {
        val removed = zones.remove(name.lowercase()) != null
        if (removed) save()
        return removed
    }

    fun all(): Collection<TemperatureZone> = zones.values

    // 指定座標を含むゾーンのうち、変化量の絶対値が最大の 1 件を返す
    fun findAt(loc: Location): TemperatureZone? =
        zones.values.filter { it.delta != 0.0 && it.contains(loc) }.maxByOrNull { kotlin.math.abs(it.delta) }
}