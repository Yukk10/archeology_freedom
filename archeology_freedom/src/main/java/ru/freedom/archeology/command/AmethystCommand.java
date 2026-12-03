package ru.freedom.archeology.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ru.freedom.archeology.ArcheologyPlugin;
import ru.freedom.archeology.Settings;
import ru.freedom.archeology.amethyst.AmethystService;
import ru.freedom.archeology.hook.ArcheologyExpansion;
import ru.freedom.archeology.zone.Zone;

import java.util.Locale;
import java.util.function.Predicate;

/**
 * /amethystarcheology (/amarch) — механика аметистов в зонах археологии.
 *   timer   — сколько осталось до восстановления аметистов
 *   refresh — восстановить все сломанные аметисты сейчас
 *   list    — сколько аметистов сломано в каждой зоне
 *   check   — подходит ли аметист, на который смотрит игрок
 *   reload  — перезагрузить конфиг
 */
public final class AmethystCommand {

    private static final String[] PERMS = {
            "archeology.amethyst.timer", "archeology.amethyst.refresh", "archeology.amethyst.list",
            "archeology.amethyst.check", "archeology.reload"
    };

    private final ArcheologyPlugin plugin;

    public AmethystCommand(ArcheologyPlugin plugin) {
        this.plugin = plugin;
    }

    private static Predicate<CommandSourceStack> perm(String permission) {
        return src -> src.getSender().hasPermission(permission);
    }

    private static boolean hasAny(CommandSender sender) {
        for (String p : PERMS) if (sender.hasPermission(p)) return true;
        return false;
    }

    public LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal("amethystarcheology")
                .requires(src -> hasAny(src.getSender()))
                .executes(this::help)
                .then(Commands.literal("timer")
                        .requires(perm("archeology.amethyst.timer"))
                        .executes(this::timer))
                .then(Commands.literal("refresh")
                        .requires(perm("archeology.amethyst.refresh"))
                        .executes(this::refresh))
                .then(Commands.literal("list")
                        .requires(perm("archeology.amethyst.list"))
                        .executes(this::list))
                .then(Commands.literal("check")
                        .requires(perm("archeology.amethyst.check"))
                        .executes(this::check))
                .then(Commands.literal("reload")
                        .requires(perm("archeology.reload"))
                        .executes(this::reload))
                .build();
    }

    private Settings s() {
        return plugin.settings();
    }

    private AmethystService a() {
        return plugin.amethyst();
    }

    private int help(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        MiniMessage mm = MiniMessage.miniMessage();
        sender.sendMessage(mm.deserialize("<light_purple><bold>Аметисты</bold> <gray>— команды:"));
        line(sender, mm, "archeology.amethyst.timer", "/amethystarcheology timer", "когда аметисты восстановятся");
        line(sender, mm, "archeology.amethyst.refresh", "/amethystarcheology refresh", "восстановить все аметисты сейчас");
        line(sender, mm, "archeology.amethyst.list", "/amethystarcheology list", "сломанные аметисты по зонам");
        line(sender, mm, "archeology.amethyst.check", "/amethystarcheology check", "проверить аметист под прицелом");
        line(sender, mm, "archeology.reload", "/amethystarcheology reload", "перезагрузить конфиг");
        return Command.SINGLE_SUCCESS;
    }

    private static void line(CommandSender sender, MiniMessage mm, String perm, String cmd, String desc) {
        if (!sender.hasPermission(perm)) return;
        sender.sendMessage(mm.deserialize("<yellow><cmd></yellow> <dark_gray>— <gray><desc>",
                Placeholder.unparsed("cmd", cmd), Placeholder.unparsed("desc", desc)));
    }

    private int timer(CommandContext<CommandSourceStack> ctx) {
        long left = a().secondsLeft();
        s().send(ctx.getSource().getSender(), "amethyst-timer",
                Placeholder.unparsed("time", s().formatDuration(left)),
                Placeholder.unparsed("short", ArcheologyExpansion.formatShort(left)),
                Placeholder.unparsed("broken", String.valueOf(a().brokenCount())));
        return Command.SINGLE_SUCCESS;
    }

    private int refresh(CommandContext<CommandSourceStack> ctx) {
        int restored = a().restoreAll();
        a().resetTimer();
        s().send(ctx.getSource().getSender(), "amethyst-refreshed",
                Placeholder.unparsed("count", String.valueOf(restored)));
        return Command.SINGLE_SUCCESS;
    }

    private int list(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        var all = plugin.zones().all();
        if (all.isEmpty()) {
            s().send(sender, "list-empty");
            return Command.SINGLE_SUCCESS;
        }
        s().send(sender, "amethyst-list-header",
                Placeholder.unparsed("time", s().formatDuration(a().secondsLeft())));
        for (Zone z : all) {
            sender.sendMessage(MiniMessage.miniMessage().deserialize(
                    s().raw("amethyst-list-entry"),
                    Placeholder.unparsed("name", z.name()),
                    Placeholder.unparsed("broken", String.valueOf(z.brokenAmethystCount()))));
        }
        return Command.SINGLE_SUCCESS;
    }

    private int check(CommandContext<CommandSourceStack> ctx) {
        if (!(ctx.getSource().getSender() instanceof Player player)) {
            s().send(ctx.getSource().getSender(), "player-only");
            return 0;
        }
        Block block = player.getTargetBlockExact(6);
        if (block == null) {
            s().send(player, "amethyst-check-none");
            return 0;
        }
        String type = block.getType().name().toLowerCase(Locale.ROOT);
        Zone zone = a().eligibleZone(block);
        if (zone != null) {
            s().send(player, "amethyst-check-ok",
                    Placeholder.unparsed("block", type), Placeholder.unparsed("name", zone.name()));
        } else {
            s().send(player, "amethyst-check-no", Placeholder.unparsed("block", type));
        }
        return Command.SINGLE_SUCCESS;
    }

    private int reload(CommandContext<CommandSourceStack> ctx) {
        plugin.reloadAll();
        s().send(ctx.getSource().getSender(), "amethyst-reloaded",
                Placeholder.unparsed("loot", String.valueOf(a().lootSize())),
                Placeholder.unparsed("time", s().formatDuration(a().secondsLeft())));
        return Command.SINGLE_SUCCESS;
    }
}
