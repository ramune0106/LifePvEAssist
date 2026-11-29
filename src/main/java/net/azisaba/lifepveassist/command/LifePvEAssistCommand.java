package net.azisaba.lifepveassist.command;

import net.azisaba.lifepveassist.gui.CreateInventory;
import net.azisaba.lifepveassist.temperature.TemperatureCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class LifePvEAssistCommand implements CommandExecutor, TabCompleter {

    private final TemperatureCommand temperatureCommand;

    public LifePvEAssistCommand(TemperatureCommand temperatureCommand) {
        this.temperatureCommand = temperatureCommand;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("temp")) {
            temperatureCommand.execute(sender, Arrays.copyOfRange(args, 1, args.length));
            return true;
        }
        if (sender instanceof Player player) {
            if (!player.hasPermission("lifepveassist.command.lifecraft")) {
                player.sendMessage(Component.text("権限がありません。", NamedTextColor.RED));
                return true;
            }
            if (args.length == 0) {
                new CreateInventory().step1(player);
                player.sendMessage(Component.text("LifeCraftメニューを開きました。", NamedTextColor.GREEN));
            }
            return true;
        }
        sender.sendMessage(Component.text("コンソールからは /lpa temp のみ実行できます。", NamedTextColor.RED));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1) {
            return "temp".startsWith(args[0].toLowerCase()) ? List.of("temp") : Collections.emptyList();
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("temp")) {
            return temperatureCommand.tabComplete(sender, Arrays.copyOfRange(args, 1, args.length));
        }
        return Collections.emptyList();
    }
}
