package net.azisaba.lifepveassist.temperature

import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

class TemperatureCommand(
    private val configProvider: () -> TemperatureConfig,
    private val store: TemperatureStore,
    private val zones: TemperatureZoneManager,
    private val task: TemperatureTask,
    private val effects: TemperatureEffectApplier,
    private val heatKey: NamespacedKey,
    private val coldKey: NamespacedKey,
    private val reloadAction: () -> Unit,
) {
    private val mini = MiniMessage.miniMessage()

    fun execute(sender: CommandSender, args: Array<out String>) {
        if (args.isEmpty()) {
            sendHelp(sender)
            return
        }
        when (args[0].lowercase()) {
            "info" -> handleInfo(sender, args)
            "set" -> handleModify(sender, args, isAdd = false)
            "add" -> handleModify(sender, args, isAdd = true)
            "reset" -> handleReset(sender, args)
            "armor" -> handleArmor(sender, args)
            "zone" -> handleZone(sender, args)
            "bypass" -> handleBypass(sender)
            "reload" -> {
                if (!requireAdmin(sender)) return
                reloadAction()
                msg(sender, "<green>温度設定を再読み込みしました。")
            }
            else -> sendHelp(sender)
        }
    }

    fun tabComplete(sender: CommandSender, args: Array<out String>): List<String> {
        val admin = sender.hasPermission("lifepveassist.temp.admin")
        return when (args.size) {
            1 -> buildList {
                add("info")
                if (sender.hasPermission("lifepveassist.temp.bypass") || admin) add("bypass")
                if (admin) addAll(listOf("set", "add", "reset", "armor", "zone", "reload"))
            }.filterPrefix(args[0])
            2 -> when (args[0].lowercase()) {
                "info", "set", "add", "reset" -> if (admin) onlineNames().filterPrefix(args[1]) else emptyList()
                "armor" -> if (admin) listOf("set", "clear", "inspect").filterPrefix(args[1]) else emptyList()
                "zone" -> if (admin) listOf("create", "delete", "list").filterPrefix(args[1]) else emptyList()
                else -> emptyList()
            }
            3 -> if (admin && args[0].equals("armor", true) && args[1].equals("set", true)) {
                listOf("heat", "cold").filterPrefix(args[2])
            } else emptyList()
            else -> emptyList()
        }
    }

    private fun handleInfo(sender: CommandSender, args: Array<out String>) {
        val target: Player = if (args.size >= 2 && sender.hasPermission("lifepveassist.temp.admin")) {
            Bukkit.getPlayerExact(args[1]) ?: return msg(sender, "<red>プレイヤーが見つかりません: ${args[1]}")
        } else {
            sender as? Player ?: return msg(sender, "<red>コンソールからはプレイヤー名を指定してください。")
        }

        val config = configProvider()
        val temp = store.get(target.uniqueId)?.temperature ?: config.defaultTemp
        val armor = ArmorResistance.fromPlayer(target, heatKey, coldKey, config.armorMaxBonus)
        val result = TemperatureRules.evaluate(
            temp, config.defaultTemp, config.baseMinLimit, config.baseMaxLimit,
            armor, config.stage1Offset, config.stage2Offset,
        )
        msg(sender, "<yellow>=== ${target.name} の温度情報 ===")
        msg(sender, "<gray>現在温度: <white>${TemperatureEffectApplier.formatTemp(result.temp)}℃ <gray>| 状態: <white>${result.stage}")
        msg(sender, "<gray>即死ライン: <aqua>${TemperatureEffectApplier.formatTemp(result.minLimit)}℃ <gray>～ <red>${TemperatureEffectApplier.formatTemp(result.maxLimit)}℃")
        msg(sender, "<gray>防具耐性: <red>耐熱 ${armor.heatPieces}部位(+${TemperatureEffectApplier.formatTemp(armor.heatBonus)}℃) <gray>/ <aqua>耐冷 ${armor.coldPieces}部位(-${TemperatureEffectApplier.formatTemp(armor.coldBonus)}℃)")
    }

    private fun handleModify(sender: CommandSender, args: Array<out String>, isAdd: Boolean) {
        if (!requireAdmin(sender)) return
        if (args.size < 3) return msg(sender, "<red>使用法: /lpa temp ${if (isAdd) "add" else "set"} <プレイヤー> <数値>")
        val target = Bukkit.getPlayerExact(args[1]) ?: return msg(sender, "<red>プレイヤーが見つかりません: ${args[1]}")
        val value = args[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return msg(sender, "<red>有効な数値を指定してください。")

        val config = configProvider()
        val now = System.currentTimeMillis()
        val state = if (isAdd) {
            store.addTemperature(target.uniqueId, value, config.defaultTemp, now)
        } else {
            store.setTemperature(target.uniqueId, value, config.defaultTemp, now)
        }
        task.evaluateNow(target)
        msg(sender, "<green>${target.name} の温度を <white>${TemperatureEffectApplier.formatTemp(state.temperature)}℃ <green>に更新しました。")
    }

    private fun handleReset(sender: CommandSender, args: Array<out String>) {
        if (!requireAdmin(sender)) return
        val target = if (args.size >= 2) Bukkit.getPlayerExact(args[1]) else sender as? Player
        if (target == null) return msg(sender, "<red>対象プレイヤーが見つかりません。")
        val config = configProvider()
        store.setTemperature(target.uniqueId, config.defaultTemp, config.defaultTemp, System.currentTimeMillis())
        task.evaluateNow(target)
        msg(sender, "<green>${target.name} の温度を ${TemperatureEffectApplier.formatTemp(config.defaultTemp)}℃ にリセットしました。")
    }

    private fun handleArmor(sender: CommandSender, args: Array<out String>) {
        if (!requireAdmin(sender)) return
        val player = sender as? Player ?: return msg(sender, "<red>プレイヤーのみ実行できます。")
        val hand = player.inventory.itemInMainHand
        if (hand.type.isAir) return msg(sender, "<red>メインハンドにアイテムを持って実行してください。")

        when (args.getOrNull(1)?.lowercase()) {
            "set" -> {
                val key = when (args.getOrNull(2)?.lowercase()) {
                    "heat" -> heatKey
                    "cold" -> coldKey
                    else -> return msg(sender, "<red>使用法: /lpa temp armor set <heat|cold> <数値>")
                }
                val bonus = args.getOrNull(3)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
                    ?: return msg(sender, "<red>0より大きい数値を指定してください。")
                if (!ArmorResistance.write(hand, key, bonus)) {
                    return msg(sender, "<red>PDC の書き込みに失敗しました。")
                }
                msg(sender, "<green>手持ちアイテムに ${key.key} (+${TemperatureEffectApplier.formatTemp(bonus)}℃) を付与しました。")
            }
            "clear" -> {
                if (!ArmorResistance.clear(hand, heatKey, coldKey)) {
                    return msg(sender, "<red>PDC の削除に失敗しました。")
                }
                msg(sender, "<green>手持ちアイテムの温度耐性 PDC を削除しました。")
            }
            "inspect" -> {
                val r = ArmorResistance.fromItem(hand, heatKey, coldKey)
                msg(sender, "<gray>耐熱: <red>+${TemperatureEffectApplier.formatTemp(r.heatBonus)}℃ <gray>/ 耐冷: <aqua>-${TemperatureEffectApplier.formatTemp(r.coldBonus)}℃")
            }
            else -> msg(sender, "<red>使用法: /lpa temp armor <set|clear|inspect>")
        }
    }

    private fun handleBypass(sender: CommandSender) {
        val player = sender as? Player ?: return msg(sender, "<red>プレイヤーのみ実行できます。")
        if (!sender.hasPermission("lifepveassist.temp.bypass") && !sender.hasPermission("lifepveassist.temp.admin")) {
            return msg(sender, "<red>権限がありません。")
        }
        val state = store.getOrCreate(player.uniqueId, configProvider().defaultTemp, System.currentTimeMillis())
        state.bypass = !state.bypass
        if (state.bypass) effects.clearAllEffects(player) else task.evaluateNow(player)
        msg(sender, if (state.bypass) "<yellow>温度バイパスを ON にしました。" else "<green>温度バイパスを OFF にしました。")
    }

    private fun handleZone(sender: CommandSender, args: Array<out String>) {
        if (!requireAdmin(sender)) return
        when (args.getOrNull(1)?.lowercase()) {
            "create" -> {
                val player = sender as? Player ?: return msg(sender, "<red>プレイヤーのみ実行できます。")
                if (args.size < 11) {
                    return msg(sender, "<red>使用法: /lpa temp zone create <名前> <x1> <y1> <z1> <x2> <y2> <z2> <変化量> <間隔秒>")
                }
                val name = args[2]
                val x1 = args[3].toIntOrNull(); val y1 = args[4].toIntOrNull(); val z1 = args[5].toIntOrNull()
                val x2 = args[6].toIntOrNull(); val y2 = args[7].toIntOrNull(); val z2 = args[8].toIntOrNull()
                val delta = args[9].toDoubleOrNull()?.takeIf { it.isFinite() && it != 0.0 }
                val interval = args[10].toIntOrNull()?.takeIf { it >= 1 }
                if (x1 == null || y1 == null || z1 == null || x2 == null || y2 == null || z2 == null || delta == null || interval == null) {
                    return msg(sender, "<red>座標・変化量(0以外)・間隔秒(1以上)を正しく指定してください。")
                }
                zones.add(TemperatureZone(
                    name, player.world.name,
                    minOf(x1, x2), minOf(y1, y2), minOf(z1, z2),
                    maxOf(x1, x2), maxOf(y1, y2), maxOf(z1, z2),
                    delta, interval,
                ))
                msg(sender, "<green>温度エリア <yellow>$name <green>を作成しました (${interval}秒ごとに ${delta}℃)。")
            }
            "delete" -> {
                val name = args.getOrNull(2) ?: return msg(sender, "<red>使用法: /lpa temp zone delete <名前>")
                if (zones.remove(name)) msg(sender, "<green>温度エリア <yellow>$name <green>を削除しました。")
                else msg(sender, "<red>エリアが見つかりません: $name")
            }
            "list" -> {
                val list = zones.all()
                if (list.isEmpty()) return msg(sender, "<gray>登録されている温度エリアはありません。")
                list.forEach { z ->
                    msg(sender, "<yellow>${z.name} <gray>(${z.worldName} ${z.minX},${z.minY},${z.minZ}～${z.maxX},${z.maxY},${z.maxZ} / ${z.intervalSeconds}秒ごとに ${z.delta}℃)")
                }
            }
            else -> msg(sender, "<red>使用法: /lpa temp zone <create|delete|list>")
        }
    }

    private fun sendHelp(sender: CommandSender) {
        msg(sender, "<yellow>/lpa temp <info|set|add|reset|armor|zone|bypass|reload>")
    }

    private fun requireAdmin(sender: CommandSender): Boolean {
        if (sender.hasPermission("lifepveassist.temp.admin")) return true
        msg(sender, "<red>権限がありません。")
        return false
    }

    private fun msg(sender: CommandSender, text: String) {
        sender.sendMessage(mini.deserialize("<gray>[<gold>Temp<gray>] $text"))
    }

    private fun onlineNames(): List<String> = Bukkit.getOnlinePlayers().map { it.name }

    private fun List<String>.filterPrefix(prefix: String): List<String> =
        filter { it.startsWith(prefix, ignoreCase = true) }
}
