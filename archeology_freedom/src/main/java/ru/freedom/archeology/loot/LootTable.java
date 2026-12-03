package ru.freedom.archeology.loot;

import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * Список лута из config.yml (loots или amethyst.loots). За один раз выпадает одна запись:
 * если сумма шансов <= 100 — каждая выпадает со своим шансом, остальное — пусто;
 * если > 100 — шансы работают как веса.
 */
public final class LootTable {

    public enum Kind { ITEM, MOB, EXPLOSION }

    /** Записи amethyst.loots, которые вместо предмета вызывают взрыв аметиста. */
    public static final String EXPLOSION_ID = "amethyst_explosion";

    /** {@code kind == MOB} — спавнится моб, {@code EXPLOSION} — взрыв аметиста. */
    public record Entry(Kind kind, ItemResolver.Source source, MobLoot.Source mob, String id,
                        double chance, int minAmount, int maxAmount) {

        public int rollAmount() {
            return minAmount == maxAmount ? minAmount
                    : ThreadLocalRandom.current().nextInt(minAmount, maxAmount + 1);
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final ItemResolver resolver;
    private final MobLoot mobs;
    private final HiddenLoot hidden;
    private final String path;
    private final boolean allowExplosion;
    private double total;

    public LootTable(ItemResolver resolver, MobLoot mobs, HiddenLoot hidden, String path, boolean allowExplosion) {
        this.resolver = resolver;
        this.mobs = mobs;
        this.hidden = hidden;
        this.path = path;
        this.allowExplosion = allowExplosion;
    }

    public HiddenLoot hidden() {
        return hidden;
    }

    public MobLoot mobs() {
        return mobs;
    }

    public ItemResolver resolver() {
        return resolver;
    }

    public void load(List<?> raw, Logger log) {
        entries.clear();
        total = 0;
        if (raw == null) return;
        for (Object o : raw) {
            if (o instanceof Map<?, ?> map) { // если написали "- diamond: 50"
                for (Map.Entry<?, ?> e : map.entrySet()) parse(e.getKey() + ":" + e.getValue(), log);
            } else if (o != null) {
                parse(o.toString(), log);
            }
        }
    }

    private void parse(String line, Logger log) {
        String s = line.trim();
        int colon = s.lastIndexOf(':');
        if (colon <= 0 || colon == s.length() - 1) {
            log.warning(path + ": неверная строка лута (нужно предмет:шанс): " + line);
            return;
        }
        double chance;
        try {
            chance = Double.parseDouble(s.substring(colon + 1).trim().replace(',', '.').replace("%", ""));
        } catch (NumberFormatException e) {
            log.warning(path + ": неверный шанс в строке лута: " + line);
            return;
        }
        if (chance <= 0) return;

        String item = s.substring(0, colon).trim();
        int min = 1, max = 1;
        int star = item.lastIndexOf('*');
        if (star > 0) {
            String amount = item.substring(star + 1);
            item = item.substring(0, star);
            try {
                int dash = amount.indexOf('-');
                if (dash > 0) {
                    min = Integer.parseInt(amount.substring(0, dash).trim());
                    max = Integer.parseInt(amount.substring(dash + 1).trim());
                } else {
                    min = max = Integer.parseInt(amount.trim());
                }
            } catch (NumberFormatException e) {
                log.warning(path + ": неверное количество в строке лута: " + line);
                return;
            }
            min = Math.max(1, min);
            max = Math.max(min, max);
        }

        String lower = item.toLowerCase(Locale.ROOT);
        if (lower.equals(EXPLOSION_ID)) {
            if (!allowExplosion) {
                log.warning(path + ": " + EXPLOSION_ID + " работает только в amethyst.loots — строка пропущена: " + line);
                return;
            }
            add(new Entry(Kind.EXPLOSION, null, null, EXPLOSION_ID, chance, 1, 1));
            return;
        }
        if (lower.startsWith("mob:")) {
            MobLoot.Parsed mob = mobs.parse(item.substring(4).trim(), line);
            if (mob == null) return;
            add(new Entry(Kind.MOB, null, mob.source(), mob.id(), chance, min, max));
            return;
        }
        ItemResolver.Ref ref = ItemResolver.parseRef(item);
        if (ref == null) {
            log.warning(path + ": пустой id предмета в строке лута: " + line);
            return;
        }
        add(new Entry(Kind.ITEM, ref.source(), null, ref.id(), chance, min, max));
    }

    private void add(Entry e) {
        entries.add(e);
        total += e.chance();
    }

    public int size() {
        return entries.size();
    }

    /** Случайная запись или null — ничего не выпало. */
    public Entry pick() {
        if (entries.isEmpty()) return null;
        double r = ThreadLocalRandom.current().nextDouble() * Math.max(100.0, total);
        for (Entry e : entries) {
            r -= e.chance();
            if (r < 0) return e;
        }
        return null;
    }

    /** Готовый предмет для записи ITEM (с количеством) или null, если предмет не найден. */
    public ItemStack createItem(Entry e) {
        ItemStack item = resolver.resolve(e.source(), e.id());
        if (item == null) return null;
        if (e.maxAmount() > 1) { // количество указано через *N — иначе оставляем как у предмета
            item.setAmount(Math.min(e.rollAmount(), item.getMaxStackSize()));
        }
        return item;
    }

    /** Для подозрительного блока: случайный предмет (или предмет-метка моба) либо null (пустой блок). */
    public ItemStack roll(boolean gravel) {
        Entry e = pick();
        if (e == null) return null;
        return switch (e.kind()) {
            case MOB -> mobs.marker(e.mob(), e.id(), e.rollAmount(), gravel);
            case ITEM -> {
                ItemStack item = createItem(e);
                yield item == null ? null : hidden.wrap(item, gravel);
            }
            case EXPLOSION -> null;
        };
    }
}
