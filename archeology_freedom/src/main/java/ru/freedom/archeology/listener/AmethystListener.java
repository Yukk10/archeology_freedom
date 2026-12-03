package ru.freedom.archeology.listener;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import ru.freedom.archeology.ArcheologyPlugin;
import ru.freedom.archeology.amethyst.AmethystService;
import ru.freedom.archeology.hook.WorldGuardHook;

/**
 * Механика аметистов: ломать друзы на аметистовых блоках в зонах — даже в привате WorldGuard.
 *
 * Обход привата, как у region-list-brush: (1) заранее разрешаем внутренние события WorldGuard
 * (нет отмены и сообщения «Hey! Sorry...»); (2) на HIGHEST снимаем отмену, если её всё же поставили.
 */
public final class AmethystListener implements Listener {

    private final ArcheologyPlugin plugin;
    private final AmethystService amethyst;
    private final WorldGuardHook wg;
    private boolean wgEventsHooked;

    public AmethystListener(ArcheologyPlugin plugin, AmethystService amethyst) {
        this.plugin = plugin;
        this.amethyst = amethyst;
        this.wg = new WorldGuardHook(plugin.getLogger());
        hookWorldGuardEvents();
    }

    private boolean bypass() {
        return amethyst.enabled() && amethyst.protectionBypass();
    }

    /** Действие игрока над аметистом, которое разрешено механикой. */
    private boolean isAmethystAction(Event original) {
        if (original instanceof BlockBreakEvent e) return amethyst.isBreakable(e.getPlayer(), e.getBlock());
        if (original instanceof BlockDamageEvent e) return amethyst.isBreakable(e.getPlayer(), e.getBlock());
        if (original instanceof PlayerInteractEvent e) {
            return e.getAction() == Action.LEFT_CLICK_BLOCK && e.getClickedBlock() != null
                    && amethyst.isBreakable(e.getPlayer(), e.getClickedBlock());
        }
        return false;
    }

    // ------------------------------------------------------------------ слой 1: события WorldGuard

    private void hookWorldGuardEvents() {
        if (wgEventsHooked || !WorldGuardHook.present()) return;
        for (Class<? extends Event> type : wg.protectionEvents()) {
            Bukkit.getPluginManager().registerEvent(type, this, EventPriority.LOWEST, (listener, event) -> {
                if (!type.isInstance(event) || !bypass()) return;
                Event original = wg.originalEvent(event);
                if (original != null && isAmethystAction(original)) wg.allow(event);
            }, plugin, false);
            wgEventsHooked = true;
        }
    }

    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equals("WorldGuard")) hookWorldGuardEvents();
    }

    // ------------------------------------------------------------------ слой 2: события Bukkit

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.LEFT_CLICK_BLOCK || e.useInteractedBlock() != Event.Result.DENY) return;
        if (bypass() && isAmethystAction(e)) e.setCancelled(false);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(BlockDamageEvent e) {
        if (e.isCancelled() && bypass() && isAmethystAction(e)) e.setCancelled(false);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBreak(BlockBreakEvent e) {
        if (!amethyst.enabled() || !amethyst.isBreakable(e.getPlayer(), e.getBlock())) return;
        if (e.isCancelled()) {
            if (!amethyst.protectionBypass()) return;
            e.setCancelled(false);
        }
        if (!amethyst.vanillaDrops()) {
            e.setDropItems(false);
            e.setExpToDrop(0);
        }
    }

    /** Поломка состоялась — записываем друзу на восстановление и выдаём лут. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBroken(BlockBreakEvent e) {
        if (amethyst.isBreakable(e.getPlayer(), e.getBlock())) amethyst.onBroken(e.getPlayer(), e.getBlock());
    }

    // ------------------------------------------------------------------ рост аметистов в зоне

    private static boolean isBud(Material m) {
        return m == Material.SMALL_AMETHYST_BUD || m == Material.MEDIUM_AMETHYST_BUD
                || m == Material.LARGE_AMETHYST_BUD || m == Material.AMETHYST_CLUSTER;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        if (amethyst.preventGrowth() && isBud(e.getNewState().getType()) && inZone(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) {
        if (amethyst.preventGrowth() && isBud(e.getNewState().getType()) && inZone(e.getBlock())) e.setCancelled(true);
    }

    private boolean inZone(Block b) {
        return plugin.zones().at(b) != null;
    }

    // ------------------------------------------------------------------ чанки

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        amethyst.onChunkLoad(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
    }
}
