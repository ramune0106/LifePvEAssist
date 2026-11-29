package net.azisaba.lifepveassist.temperature

import io.papermc.paper.persistence.PersistentDataContainerView
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

data class ArmorResistance(
    val heatPieces: Int,
    val heatBonus: Double,
    val coldPieces: Int,
    val coldBonus: Double,
) {
    companion object {
        val NONE = ArmorResistance(0, 0.0, 0, 0.0)

        fun fromPlayer(
            player: Player,
            heatKey: NamespacedKey,
            coldKey: NamespacedKey,
            maxBonus: Double,
        ): ArmorResistance {
            var heatPieces = 0
            var heatBonus = 0.0
            var coldPieces = 0
            var coldBonus = 0.0

            for (item in player.inventory.armorContents) {
                val one = fromItem(item, heatKey, coldKey)
                heatPieces += one.heatPieces
                heatBonus += one.heatBonus
                coldPieces += one.coldPieces
                coldBonus += one.coldBonus
            }

            val cap = maxOf(0.0, maxBonus)
            return ArmorResistance(heatPieces, minOf(heatBonus, cap), coldPieces, minOf(coldBonus, cap))
        }

        fun fromItem(item: ItemStack?, heatKey: NamespacedKey, coldKey: NamespacedKey): ArmorResistance {
            if (item == null || item.type.isAir) return NONE
            val pdc = item.persistentDataContainer
            val heat = readPositiveNumber(pdc, heatKey)
            val cold = readPositiveNumber(pdc, coldKey)
            return ArmorResistance(if (heat > 0.0) 1 else 0, heat, if (cold > 0.0) 1 else 0, cold)
        }

        fun write(item: ItemStack?, key: NamespacedKey, value: Double): Boolean {
            if (item == null || item.type.isAir || !value.isFinite() || value <= 0.0) return false
            return item.editPersistentDataContainer { it.set(key, PersistentDataType.DOUBLE, value) }
        }

        fun clear(item: ItemStack?, heatKey: NamespacedKey, coldKey: NamespacedKey): Boolean {
            if (item == null || item.type.isAir) return false
            return item.editPersistentDataContainer {
                it.remove(heatKey)
                it.remove(coldKey)
            }
        }

        private fun readPositiveNumber(pdc: PersistentDataContainerView, key: NamespacedKey): Double {
            val raw: Double? = when {
                pdc.has(key, PersistentDataType.DOUBLE) -> pdc.get(key, PersistentDataType.DOUBLE)
                pdc.has(key, PersistentDataType.INTEGER) -> pdc.get(key, PersistentDataType.INTEGER)?.toDouble()
                pdc.has(key, PersistentDataType.FLOAT) -> pdc.get(key, PersistentDataType.FLOAT)?.toDouble()
                pdc.has(key, PersistentDataType.LONG) -> pdc.get(key, PersistentDataType.LONG)?.toDouble()
                pdc.has(key, PersistentDataType.STRING) -> pdc.get(key, PersistentDataType.STRING)?.trim()?.toDoubleOrNull()
                else -> null
            }
            return if (raw != null && raw.isFinite() && raw > 0.0) raw else 0.0
        }
    }
}
