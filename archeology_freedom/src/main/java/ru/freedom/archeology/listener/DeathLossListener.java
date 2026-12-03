package ru.freedom.archeology.listener;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Location;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import ru.freedom.archeology.ArcheologyPlugin;
import ru.freedom.archeology.hook.WorldGuardHook;
import ru.freedom.archeology.loot.ItemResolver;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * death-loss: игрок умер в указанном регионе WorldGuard (или зоне археологии) —
 * часть указанных предметов (например, нафармленных кристаллов) пропадает.
 *
 * Работает и с keepInventory (предметы убираются из инвентаря), и без него (убираются из дропа).
 */
public final class DeathLossListener implements Listener {

    /** Строка из death-loss.items: предмет + сколько процентов теряется (от min до max). */
    private record Rule(ItemResolver.Ref ref, double minPercent, double maxPercent, String raw) {

        /** Процент для этой смерти: фиксированный или случайный из диапазона. */
        double rollPercent() {
            return minPercent == maxPercent ? minPercent
                    : ThreadLocalRandom.current().nextDouble(minPercent, Math.nextUp(maxPercent));
        }
    }

    private final ArcheologyPlugin plugin;
    private final ItemResolver resolver;
    private final WorldGuardHook wg;

    private boolean enabled;
    private Set<String> regions = Set.of();
    private Set<String> zones = Set.of();
    private List<Rule> rules = List.of();
    private boolean warnedNoWorldGuard;

    public DeathLossListener(ArcheologyPlugin plugin, ItemResolver resolver) {
        this.plugin = plugin;
        this.resolver = resolver;
        this.wg = new WorldGuardHook(plugin.getLogger());
    }

    public void configure(FileConfiguration c, Logger log) {
        enabled = c.getBoolean("death-loss.enabled", false);
        regions = lowerSet(c.getStringList("death-loss.regions"));
        zones = lowerSet(c.getStringList("death-loss.zones"));
        List<Rule> list = new ArrayList<>();
        for (String line : c.getStringList("death-loss.items")) {
            Rule r = parse(line, log);
            if (r != null) list.add(r);
        }
        rules = List.copyOf(list);
        warnedNoWorldGuard = false;
    }

    private static Set<String> lowerSet(List<String> raw) {
        return raw.stream().map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** "itemsadder-basic:amethyst_gem:50" или диапазон "itemsadder-basic:amethyst_gem:20-30". */
    private static Rule parse(String line, Logger log) {
        String s = line.trim();
        int colon = s.lastIndexOf(':');
        if (colon <= 0 || colon == s.length() - 1) {
            log.warning("death-loss.items: неверная строка (нужно предмет:процент или предмет:мин-макс): " + line);
            return null;
        }
        String value = s.substring(colon + 1).trim().replace("%", "").replace(',', '.');
        double min, max;
        try {
            int dash = value.indexOf('-', 1);
            if (dash > 0) {
                min = Double.parseDouble(value.substring(0, dash).trim());
                max = Double.parseDouble(value.substring(dash + 1).trim());
            } else {
                min = max = Double.parseDouble(value);
            }
        } catch (NumberFormatException e) {
            log.warning("death-loss.items: неверный процент: " + line);
            return null;
        }
        if (min > max) {
            double t = min;
            min = max;
            max = t;
        }
        min = Math.max(0, Math.min(100, min));
        max = Math.max(0, Math.min(100, max));
        ItemResolver.Ref ref = ItemResolver.parseRef(s.substring(0, colon));
        if (ref == null || max <= 0) return null;
        return new Rule(ref, min, max, line);
    }

    // ------------------------------------------------------------------ смерть

    /**
     * HIGH: keepInventory уже выставлен другими плагинами, а плагины могил (обычно HIGHEST/MONITOR)
     * заберут дроп уже без потерянных предметов.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!enabled || rules.isEmpty()) return;
        Player player = event.getPlayer();
        if (player.hasPermission("archeology.deathloss.bypass")) return;
        if (!inLossArea(player.getLocation())) return;

        // keepInventory — предметы остаются в инвентаре; иначе — они в списке дропа
        List<ItemStack> stacks = new ArrayList<>();
        ItemStack[] contents = null;
        if (event.getKeepInventory()) {
            contents = player.getInventory().getContents();
            for (ItemStack it : contents) if (it != null) stacks.add(it);
        } else {
            stacks.addAll(event.getDrops());
        }

        List<Component> lost = new ArrayList<>();
        for (Rule rule : rules) {
            List<ItemStack> matching = new ArrayList<>();
            int total = 0;
            for (ItemStack it : stacks) {
                if (it.getAmount() > 0 && resolver.matches(it, rule.ref())) {
                    matching.add(it);
                    total += it.getAmount();
                }
            }
            int toLose = amountToLose(total, rule.rollPercent());
            if (toLose <= 0) continue;
            Component name = matching.getFirst().effectiveName();
            int left = toLose;
            for (int i = matching.size() - 1; i >= 0 && left > 0; i--) {
                ItemStack it = matching.get(i);
                int take = Math.min(left, it.getAmount());
                it.setAmount(it.getAmount() - take); // amount 0 = пустой слот
                left -= take;
            }
            lost.add(Component.text(toLose + " × ").append(name));
        }
        if (lost.isEmpty()) return;

        if (contents != null) {
            for (int i = 0; i < contents.length; i++) {
                if (contents[i] != null && contents[i].getAmount() <= 0) contents[i] = null;
            }
            player.getInventory().setContents(contents);
        } else {
            event.getDrops().removeIf(it -> it == null || it.getAmount() <= 0 || it.getType().isAir());
        }
        plugin.settings().send(player, "death-loss",
                Placeholder.component("lost", Component.join(JoinConfiguration.commas(true), lost)));
    }

    /** total * percent / 100; дробная часть — шансом (50% от 1 кристалла = потерять его с шансом 50%). */
    private static int amountToLose(int total, double percent) {
        if (total <= 0) return 0;
        double exact = total * percent / 100.0;
        int whole = (int) Math.floor(exact);
        if (ThreadLocalRandom.current().nextDouble() < exact - whole) whole++;
        return Math.min(total, whole);
    }

    private boolean inLossArea(Location loc) {
        if (!zones.isEmpty()) {
            var zone = plugin.zones().at(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
            if (zone != null && zones.contains(zone.name().toLowerCase(Locale.ROOT))) return true;
        }
        if (regions.isEmpty()) return false;
        if (!WorldGuardHook.present()) {
            if (!warnedNoWorldGuard) {
                warnedNoWorldGuard = true;
                plugin.getLogger().warning("death-loss.regions указаны, но WorldGuard не установлен");
            }
            return false;
        }
        return wg.inAnyRegion(loc, regions);
    }
}
