package ru.freedom.archeology.loot;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * item-loot: настоящий предмет прячется внутри предмета-«обёртки» (PDC), который и виден
 * при раскопке. Когда кисточка его выбивает — выпадает настоящий предмет.
 */
public final class HiddenLoot {

    private final NamespacedKey key;
    private final ItemResolver resolver;
    private DisplayItem display = null;

    public HiddenLoot(Plugin plugin, ItemResolver resolver) {
        this.key = new NamespacedKey(plugin, "loot_hidden");
        this.resolver = resolver;
    }

    public void configure(DisplayItem display) {
        this.display = display;
    }

    /** Прячет предмет, если в item-loot включено скрытие; иначе возвращает его как есть. */
    public ItemStack wrap(ItemStack real, boolean gravel) {
        if (real == null || display == null || display.mode() == DisplayItem.Mode.NONE) return real;
        ItemStack shown = display.create(resolver, gravel);
        ItemMeta meta = shown.getItemMeta();
        meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE_ARRAY, real.serializeAsBytes());
        shown.setItemMeta(meta);
        return shown;
    }

    /** Настоящий предмет из обёртки, или null — если это не обёртка. */
    public ItemStack unwrap(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        byte[] data = item.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.BYTE_ARRAY);
        if (data == null) return null;
        try {
            return ItemStack.deserializeBytes(data);
        } catch (Throwable t) {
            return null;
        }
    }
}
