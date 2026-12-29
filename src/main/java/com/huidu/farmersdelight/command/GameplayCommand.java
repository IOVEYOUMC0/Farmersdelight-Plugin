package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.gui.RecipeAccess;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

import static com.huidu.farmersdelight.command.CommandSupport.*;

final class GameplayCommand extends SubCommand {
    private final FarmersDelightPlugin plugin;

    GameplayCommand(FarmersDelightPlugin plugin, String name, BooleanSupplier available) {
        super(name, List.of(), "farmersdelight.command." + name, "command.help_" + name, available);
        this.plugin = plugin;
    }

    @Override
    boolean hasAccess(CommandSender sender) {
        return !name().equals("track") || sender instanceof Player player && RecipeAccess.permitted(player);
    }

    @Override
    void execute(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, message(sender, "command.player_only"));
            return;
        }
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        switch (name()) {
            case "info" -> {
                var hand = player.getInventory().getItemInMainHand();
                if (rest.length != 0) send(player, message(player, "command.help_info_usage"));
                else if (hand.isEmpty() || !plugin.foodInformation().informationEnabled()) plugin.inspection().inspect(player);
                else plugin.foodInformation().info(player, hand.clone());
            }
            case "collection" -> plugin.foodInformation().collection(player, rest);
            case "effects" -> plugin.foodInformation().effects(player, rest);
            case "track" -> plugin.recipePlanning().command(player, rest);
            default -> throw new IllegalStateException(name());
        }
    }

    @Override
    List<String> tabComplete(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return List.of();
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        return switch (name()) {
            case "collection" -> plugin.foodInformation().collectionTab(player, rest);
            case "effects" -> plugin.foodInformation().effectsTab(player, rest);
            case "track" -> {
                String[] link = new String[args.length + 1];
                link[1] = "track";
                System.arraycopy(rest, 0, link, 2, rest.length);
                if (rest.length == 2 && "amount".equals(rest[0])) yield plugin.recipeLinks().amounts(rest[1]);
                var options = new ArrayList<>(plugin.recipeLinks().complete(player, "track", link));
                if (rest.length == 1) options.addAll(prefixFilter(normalize(rest[0]), List.of("amount", "clear", "show")));
                yield options;
            }
            default -> List.of();
        };
    }
}
