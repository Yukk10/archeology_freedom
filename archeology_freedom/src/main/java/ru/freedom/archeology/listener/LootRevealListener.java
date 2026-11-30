package ru.freedom.archeology.listener;

import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.inventory.ItemStack;
import ru.freedom.archeology.loot.HiddenLoot;
import ru.freedom.archeology.loot.MobLoot;

import java.util.Iterator;

/**
 * Кисточка выбила предмет из подозрительного блока:
 * метка моба — вместо предмета появляется моб; спрятанный предмет (item-loot) — выпадает настоящий.
 */
public final class LootRevealListener implements Listener {

    private final MobLoot mobs;
    private final HiddenLoot hidden;

    public LootRevealListener(MobLoot mobs, HiddenLoot hidden) {
        this.mobs = mobs;
        this.hidden = hidden;
    }

    /** Paper вызывает это событие, когда кисточка докапывает подозрительный блок. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBrushDrop(BlockDropItemEvent event) {
        Iterator<Item> it = event.getItems().iterator();
        while (it.hasNext()) {
            Item item = it.next();
            if (!reveal(item)) it.remove();
        }
    }

    /** Запасной путь: метка/обёртка всё же появилась в мире как предмет. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemSpawn(ItemSpawnEvent event) {
        if (!reveal(event.getEntity())) event.setCancelled(true);
    }

    /** false — предмет надо убрать (вместо него заспавнен моб). */
    private boolean reveal(Item item) {
        ItemStack stack = item.getItemStack();
        if (mobs.spawnFrom(stack, item.getLocation())) return false;
        ItemStack real = hidden.unwrap(stack);
        if (real != null) {
            if (real.getType().isAir()) return false;
            item.setItemStack(real);
        }
        return true;
    }
}
