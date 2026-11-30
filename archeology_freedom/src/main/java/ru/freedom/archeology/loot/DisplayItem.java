package ru.freedom.archeology.loot;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.Locale;
import java.util.logging.Logger;

/**
 * Что видно в подозрительном блоке вместо настоящего лута (секции item-loot / mob-loot).
 *
 * display-item:
 *   none  — показывать настоящий предмет (только item-loot)
 *   auto  — яйцо призыва ванильного моба, иначе fallback-item (только mob-loot)
 *   block — сам блок: подозрительный песок в песке, подозрительный гравий в гравии
 *   любой предмет в формате лута — BONE, itemsadder-ns:item, mythicmobs-item
 * fallback-item: block или предмет — если display-item не найден (ItemsAdder ещё не загрузился и т.п.)
 */
public final class DisplayItem {

    public enum Mode { NONE, AUTO, BLOCK, ITEM }

    /** Предмет или «block». */
    private record Spec(boolean block, ItemResolver.Ref ref) {
        static final Spec BLOCK = new Spec(true, null);
    }

    private final Mode mode;
    private final Spec display;
    private final Spec fallback;

    private DisplayItem(Mode mode, Spec display, Spec fallback) {
        this.mode = mode;
        this.display = display;
        this.fallback = fallback;
    }

    public Mode mode() {
        return mode;
    }

    public static DisplayItem parse(String displayValue, String fallbackValue, String section,
                                    Mode defaultMode, Logger log) {
        Spec fb = spec(fallbackValue, section + ".fallback-item", log);
        if (fb == null) fb = Spec.BLOCK;

        String d = displayValue == null ? "" : displayValue.trim();
        String lower = d.toLowerCase(Locale.ROOT);
        if (d.isEmpty()) return new DisplayItem(defaultMode, null, fb);
        switch (lower) {
            case "none", "real", "off", "false" -> {
                return new DisplayItem(Mode.NONE, null, fb);
            }
            case "auto" -> {
                return new DisplayItem(Mode.AUTO, null, fb);
            }
            case "block" -> {
                return new DisplayItem(Mode.BLOCK, Spec.BLOCK, fb);
            }
            default -> {
                Spec s = spec(d, section + ".display-item", log);
                return new DisplayItem(Mode.ITEM, s == null ? fb : s, fb);
            }
        }
    }

    /** Ванильные предметы проверяем сразу; ItemsAdder/MythicMobs — при первом использовании (грузятся позже). */
    private static Spec spec(String value, String path, Logger log) {
        if (value == null || value.isBlank()) return null;
        if (value.trim().equalsIgnoreCase("block")) return Spec.BLOCK;
        ItemResolver.Ref ref = ItemResolver.parseRef(value);
        if (ref == null) return null;
        if (ref.source() == ItemResolver.Source.VANILLA) {
            Material m = Material.matchMaterial(ref.id());
            if (m == null || !m.isItem() || m.isAir()) {
                log.warning(path + ": неизвестный предмет " + value + ", будет показан сам блок");
                return null;
            }
        }
        return ref == null ? null : new Spec(false, ref);
    }

    public static ItemStack blockItem(boolean gravel) {
        return new ItemStack(gravel ? Material.SUSPICIOUS_GRAVEL : Material.SUSPICIOUS_SAND);
    }

    private static ItemStack resolve(Spec spec, ItemResolver resolver, boolean gravel) {
        if (spec == null) return null;
        return spec.block() ? blockItem(gravel) : resolver.resolve(spec.ref());
    }

    /**
     * Предмет для показа (режимы BLOCK/ITEM, а также AUTO, когда своего вида нет).
     * Никогда не null: в крайнем случае — сам блок.
     */
    public ItemStack create(ItemResolver resolver, boolean gravel) {
        ItemStack item = mode == Mode.BLOCK || mode == Mode.ITEM ? resolve(display, resolver, gravel) : null;
        if (item == null) item = resolve(fallback, resolver, gravel);
        if (item == null) item = blockItem(gravel);
        item.setAmount(1);
        return item;
    }
}
