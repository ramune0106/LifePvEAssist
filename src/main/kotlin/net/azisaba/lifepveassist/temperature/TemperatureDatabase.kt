package net.azisaba.lifepveassist.temperature

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.bukkit.configuration.ConfigurationSection
import java.sql.SQLException
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger

class TemperatureDatabase(private val logger: Logger) {

    data class PlayerRecord(val temperature: Double, val updatedAt: Long)

    @Volatile
    private var dataSource: HikariDataSource? = null

    val isConnected: Boolean get() = dataSource?.let { !it.isClosed } == true

    fun connect(section: ConfigurationSection?): Boolean {
        close()
        if (section == null) {
            logger.warning("[Temperature] config.yml に database セクションが見つからないため温度機能を停止します。")
            return false
        }

        val scheme = section.getString("scheme", "jdbc:mariadb")?.trim().orEmpty().ifEmpty { "jdbc:mariadb" }
        val host = section.getString("hostname", "localhost")?.trim().orEmpty().ifEmpty { "localhost" }
        val port = section.getInt("port", 3306)
        val dbName = section.getString("name", "lifepveassist")?.trim().orEmpty().ifEmpty { "lifepveassist" }
        val username = section.getString("username", "") ?: ""
        val password = section.getString("password", "") ?: ""

        val hikari = HikariConfig().apply {
            jdbcUrl = "$scheme://$host:$port/$dbName"
            this.username = username
            this.password = password
            if (scheme.startsWith("jdbc:mariadb")) {
                driverClassName = org.mariadb.jdbc.Driver::class.java.name
            }
            poolName = "LifePvEAssist-Temp-Pool"
            maximumPoolSize = 5
            minimumIdle = 1
            connectionTimeout = 5000L
            section.getConfigurationSection("properties")?.let { props ->
                for (key in props.getKeys(false)) {
                    val value = props.get(key) ?: continue
                    addDataSourceProperty(key, value.toString())
                }
            }
        }

        return try {
            val ds = HikariDataSource(hikari)
            dataSource = ds
            initTables(ds)
            true
        } catch (e: Exception) {
            logger.log(Level.SEVERE, "[Temperature] データベース接続に失敗したため温度機能を安全に停止します。", e)
            close()
            false
        }
    }

    fun close() {
        val ds = dataSource
        dataSource = null
        if (ds != null && !ds.isClosed) {
            ds.close()
        }
    }

    private fun initTables(ds: HikariDataSource) {
        ds.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS `$PLAYERS_TABLE` (
                        `uuid` CHAR(36) NOT NULL PRIMARY KEY,
                        `temperature` DOUBLE NOT NULL,
                        `updated_at` BIGINT NOT NULL
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                    """.trimIndent()
                )
                st.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS `$ZONES_TABLE` (
                        `name` VARCHAR(64) NOT NULL PRIMARY KEY,
                        `world` VARCHAR(64) NOT NULL,
                        `min_x` INT NOT NULL,
                        `min_y` INT NOT NULL,
                        `min_z` INT NOT NULL,
                        `max_x` INT NOT NULL,
                        `max_y` INT NOT NULL,
                        `max_z` INT NOT NULL,
                        `delta` DOUBLE NOT NULL,
                        `interval_seconds` INT NOT NULL
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                    """.trimIndent()
                )
            }
        }
    }

    fun loadPlayer(uuid: UUID): PlayerRecord? {
        val ds = dataSource ?: return null
        val sql = "SELECT `temperature`, `updated_at` FROM `$PLAYERS_TABLE` WHERE `uuid` = ?"
        return try {
            ds.connection.use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    ps.setString(1, uuid.toString())
                    ps.executeQuery().use { rs ->
                        if (rs.next()) PlayerRecord(rs.getDouble("temperature"), rs.getLong("updated_at")) else null
                    }
                }
            }
        } catch (e: SQLException) {
            logger.log(Level.WARNING, "[Temperature] プレイヤー温度の読み込みに失敗しました ($uuid)", e)
            null
        }
    }

    fun savePlayer(uuid: UUID, temperature: Double, updatedAt: Long) {
        savePlayersBatch(listOf(Triple(uuid, temperature, updatedAt)))
    }

    fun savePlayersBatch(entries: List<Triple<UUID, Double, Long>>) {
        if (entries.isEmpty()) return
        val ds = dataSource ?: return
        val sql = """
            INSERT INTO `$PLAYERS_TABLE` (`uuid`, `temperature`, `updated_at`)
            VALUES (?, ?, ?)
            ON DUPLICATE KEY UPDATE `temperature` = VALUES(`temperature`), `updated_at` = VALUES(`updated_at`)
        """.trimIndent()
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    for ((uuid, temp, updatedAt) in entries) {
                        ps.setString(1, uuid.toString())
                        ps.setDouble(2, temp)
                        ps.setLong(3, updatedAt)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
            }
        } catch (e: SQLException) {
            logger.log(Level.WARNING, "[Temperature] プレイヤー温度の保存に失敗しました (${entries.size}件)", e)
        }
    }

    fun loadZones(): List<TemperatureZone> {
        val ds = dataSource ?: return emptyList()
        val sql = "SELECT `name`, `world`, `min_x`, `min_y`, `min_z`, `max_x`, `max_y`, `max_z`, `delta`, `interval_seconds` FROM `$ZONES_TABLE`"
        val result = ArrayList<TemperatureZone>()
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    ps.executeQuery().use { rs ->
                        while (rs.next()) {
                            result.add(
                                TemperatureZone(
                                    name = rs.getString("name"),
                                    worldName = rs.getString("world"),
                                    minX = rs.getInt("min_x"),
                                    minY = rs.getInt("min_y"),
                                    minZ = rs.getInt("min_z"),
                                    maxX = rs.getInt("max_x"),
                                    maxY = rs.getInt("max_y"),
                                    maxZ = rs.getInt("max_z"),
                                    delta = rs.getDouble("delta"),
                                    intervalSeconds = rs.getInt("interval_seconds").coerceAtLeast(1),
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            logger.log(Level.WARNING, "[Temperature] 温度ゾーンの読み込みに失敗しました", e)
        }
        return result
    }

    fun saveZone(zone: TemperatureZone) {
        val ds = dataSource ?: return
        val sql = """
            INSERT INTO `$ZONES_TABLE`
            (`name`, `world`, `min_x`, `min_y`, `min_z`, `max_x`, `max_y`, `max_z`, `delta`, `interval_seconds`)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                `world` = VALUES(`world`),
                `min_x` = VALUES(`min_x`), `min_y` = VALUES(`min_y`), `min_z` = VALUES(`min_z`),
                `max_x` = VALUES(`max_x`), `max_y` = VALUES(`max_y`), `max_z` = VALUES(`max_z`),
                `delta` = VALUES(`delta`), `interval_seconds` = VALUES(`interval_seconds`)
        """.trimIndent()
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    ps.setString(1, zone.name.lowercase())
                    ps.setString(2, zone.worldName)
                    ps.setInt(3, zone.minX); ps.setInt(4, zone.minY); ps.setInt(5, zone.minZ)
                    ps.setInt(6, zone.maxX); ps.setInt(7, zone.maxY); ps.setInt(8, zone.maxZ)
                    ps.setDouble(9, zone.delta)
                    ps.setInt(10, zone.intervalSeconds)
                    ps.executeUpdate()
                }
            }
        } catch (e: SQLException) {
            logger.log(Level.WARNING, "[Temperature] 温度ゾーンの保存に失敗しました (${zone.name})", e)
        }
    }

    fun deleteZone(name: String) {
        val ds = dataSource ?: return
        val sql = "DELETE FROM `$ZONES_TABLE` WHERE `name` = ?"
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    ps.setString(1, name.lowercase())
                    ps.executeUpdate()
                }
            }
        } catch (e: SQLException) {
            logger.log(Level.WARNING, "[Temperature] 温度ゾーンの削除に失敗しました ($name)", e)
        }
    }

    companion object {
        const val PLAYERS_TABLE = "lifepveassist_temperature_players"
        const val ZONES_TABLE = "lifepveassist_temperature_zones"
    }
}
