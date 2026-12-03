package ru.freedom.archeology.amethyst;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import ru.freedom.archeology.ArcheologyPlugin;
import ru.freedom.archeology.loot.LootTable;
import ru.freedom.archeology.zone.Keys;
import ru.freedom.archeology.zone.Zone;
import ru.freedom.archeology.zone.ZoneManager;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Аметисты в зонах археологии: друзы/бутоны, растущие на аметистовом блоке (amethyst_block / budding_amethyst),
 * можно ломать даже в привате. При поломке — лут из amethyst.loots (предмет / моб / взрыв / пусто),
 * а по своему таймеру (amethyst.reload_time) сломанные аметисты вырастают обратно.
 */
public final class AmethystService {

    /** Все стадии роста — на их место можно вернуть сломанную друзу. */
    private static final Set<Material> BUDS = EnumSet.of(Material.SMALL_AMETHYST_BUD, Material.MEDIUM_AMETHYST_BUD,
            Material.LARGE_AMETHYST_BUD, Material.AMETHYST_CLUSTER);

    private final ArcheologyPlugin plugin;
    private final ZoneManager zones;
    private final LootTable loot;

    // ---- настройки (amethyst.*)
    private boolean enabled;
    private int reloadTime;
    private Set<Material> blocks = EnumSet.noneOf(Material.class);
    private Set<Material> bases = EnumSet.noneOf(Material.class);
    private boolean protectionBypass;
    private boolean vanillaDrops;
    private boolean preventGrowth;
    private Effect emptyEffect = Effect.NONE, itemEffect = Effect.NONE, mobEffect = Effect.NONE,
            explosionEffect = Effect.NONE, restoreEffect = Effect.NONE;
    private double explosionDamage;
    private boolean explosionIgnoreArmor;
    private double explosionKnockback;
    private double explosionRadius;

    private BukkitTask timerTask;
    private volatile long nextRestoreAt;
    /** Кэш для PlaceholderAPI (он может спрашивать не из главного потока). */
    private volatile int brokenCached;

    public AmethystService(ArcheologyPlugin plugin, ZoneManager zones, LootTable loot) {
        this.plugin = plugin;
        this.zones = zones;
        this.loot = loot;
    }

    // ------------------------------------------------------------------ конфиг

    /** Читает секцию amethyst. Возвращает true, если изменился reload_time. */
    public boolean configure(FileConfiguration c, Logger log) {
        int oldReload = reloadTime;
        enabled = c.getBoolean("amethyst.enabled", true);
        reloadTime = Math.max(5, c.getInt("amethyst.reload_time", 600));
        blocks = materials(c.getStringList("amethyst.blocks"), log, "amethyst.blocks",
                Material.AMETHYST_CLUSTER, Material.LARGE_AMETHYST_BUD);
        bases = materials(c.getStringList("amethyst.base-blocks"), log, "amethyst.base-blocks",
                Material.AMETHYST_BLOCK, Material.BUDDING_AMETHYST);
        protectionBypass = c.getBoolean("amethyst.worldguard-bypass", true);
        vanillaDrops = c.getBoolean("amethyst.vanilla-drops", false);
        preventGrowth = c.getBoolean("amethyst.prevent-growth", true);

        emptyEffect = Effect.parse(c.getConfigurationSection("amethyst.effects.empty"), "amethyst.effects.empty", log);
        itemEffect = Effect.parse(c.getConfigurationSection("amethyst.effects.item"), "amethyst.effects.item", log);
        ConfigurationSection mobSection = c.getConfigurationSection("amethyst.effects.mob");
        mobEffect = mobSection == null ? itemEffect : Effect.parse(mobSection, "amethyst.effects.mob", log);
        restoreEffect = Effect.parse(c.getConfigurationSection("amethyst.effects.restore"), "amethyst.effects.restore", log);

        explosionEffect = Effect.parse(c.getConfigurationSection("amethyst.explosion"), "amethyst.explosion", log);
        explosionDamage = Math.max(0, c.getDouble("amethyst.explosion.damage", 10.0));
        explosionIgnoreArmor = c.getBoolean("amethyst.explosion.ignore-armor", false);
        explosionKnockback = Math.max(0, c.getDouble("amethyst.explosion.knockback", 0.8));
        explosionRadius = Math.max(0, c.getDouble("amethyst.explosion.radius", 0));

        loot.load(c.getList("amethyst.loots"), log);
        return oldReload != 0 && oldReload != reloadTime;
    }

    private static Set<Material> materials(List<String> names, Logger log, String path, Material... defaults) {
        Set<Material> out = EnumSet.noneOf(Material.class);
        for (String n : names) {
            Material m = Material.matchMaterial(n.trim());
            if (m == null || !m.isBlock()) log.warning(path + ": неизвестный блок " + n);
            else out.add(m);
        }
        if (names.isEmpty()) out.addAll(List.of(defaults));
        return out;
    }

    public boolean enabled() { return enabled; }
    public boolean protectionBypass() { return protectionBypass; }
    public boolean vanillaDrops() { return vanillaDrops; }
    public boolean preventGrowth() { return enabled && preventGrowth; }
    public int lootSize() { return loot.size(); }

    // ------------------------------------------------------------------ таймер

    public void start() {
        resetTimer();
        timerTask = Bukkit.getScheduler().runTaskTimer(plugin, this::secondTick, 20L, 20L);
        resumePending();
    }

    public void stop() {
        if (timerTask != null) timerTask.cancel();
    }

    public void resetTimer() {
        nextRestoreAt = System.currentTimeMillis() + reloadTime * 1000L;
    }

    /** Секунд до восстановления аметистов (потокобезопасно — читается из PlaceholderAPI). */
    public long secondsLeft() {
        long ms = nextRestoreAt - System.currentTimeMillis();
        return ms <= 0 ? 0 : (ms + 999) / 1000;
    }

    private void secondTick() {
        if (System.currentTimeMillis() >= nextRestoreAt) {
            resetTimer();
            restoreAll();
        }
        recount();
    }

    private void recount() {
        int n = 0;
        for (Zone zone : zones.all()) n += zone.brokenAmethystCount();
        brokenCached = n;
    }

    // ------------------------------------------------------------------ какие аметисты можно ломать

    /** Блок — друза/бутон из списка, стоит на аметистовом блоке и находится в зоне археологии. */
    public Zone eligibleZone(Block block) {
        if (!enabled || !blocks.contains(block.getType())) return null;
        if (!(block.getBlockData() instanceof Directional d)) return null;
        if (!bases.contains(block.getRelative(d.getFacing().getOppositeFace()).getType())) return null;
        return zones.at(block);
    }

    /** Может ли игрок сломать этот аметист по механике (с лутом и в обход привата). */
    public boolean isBreakable(Player player, Block block) {
        if (!enabled || player == null) return false;
        if (player.getGameMode() == GameMode.CREATIVE && player.hasPermission("archeology.bypass")) {
            return false; // админ в креативе просто ломает/редактирует зону
        }
        if (plugin.wand().isWand(player.getInventory().getItemInMainHand())) return false;
        if (!player.hasPermission("archeology.amethyst.break")) return false;
        return eligibleZone(block) != null;
    }

    // ------------------------------------------------------------------ поломка

    /** Вызывается из BlockBreakEvent (MONITOR) — блок ещё стоит на месте. */
    public void onBroken(Player player, Block block) {
        Zone zone = eligibleZone(block);
        if (zone == null) return;
        zone.addBrokenAmethyst(block.getX(), block.getY(), block.getZ(), block.getBlockData().getAsString());
        zones.markDirty();
        brokenCached++;
        Location center = block.getLocation().add(0.5, 0.5, 0.5);
        // На следующий тик: блок уже сломан, моб не застрянет в друзе.
        Bukkit.getScheduler().runTask(plugin, () -> reward(player, center));
    }

    private void reward(Player player, Location at) {
        LootTable.Entry e = loot.pick();
        if (e == null) {
            nothing(player, at);
            return;
        }
        switch (e.kind()) {
            case ITEM -> {
                ItemStack item = loot.createItem(e);
                if (item == null) {
                    nothing(player, at);
                    return;
                }
                at.getWorld().dropItemNaturally(at, item);
                itemEffect.play(at);
                actionBar(player, "amethyst-item");
            }
            case MOB -> {
                if (!loot.mobs().spawn(e.mob(), e.id(), e.rollAmount(), at.clone().add(0, -0.5, 0))) {
                    nothing(player, at);
                    return;
                }
                mobEffect.play(at);
                actionBar(player, "amethyst-mob");
            }
            case EXPLOSION -> explode(player, at);
        }
    }

    private void nothing(Player player, Location at) {
        emptyEffect.play(at);
        actionBar(player, "amethyst-empty");
    }

    private void explode(Player breaker, Location at) {
        explosionEffect.play(at);
        actionBar(breaker, "amethyst-explosion");
        List<Player> victims = new ArrayList<>();
        if (breaker.isOnline() && breaker.getWorld().equals(at.getWorld())) victims.add(breaker);
        if (explosionRadius > 0) {
            for (Player p : at.getWorld().getNearbyPlayers(at, explosionRadius)) {
                if (!victims.contains(p)) victims.add(p);
            }
        }
        for (Player p : victims) {
            if (p.isDead()) continue;
            if (explosionDamage > 0) {
                DamageSource source = DamageSource.builder(explosionIgnoreArmor ? DamageType.MAGIC : DamageType.EXPLOSION)
                        .withDamageLocation(at).build();
                p.damage(explosionDamage, source);
            }
            if (explosionKnockback > 0 && !p.isDead()) {
                Vector v = p.getLocation().toVector().subtract(at.toVector());
                if (v.lengthSquared() < 1.0E-4) v = new Vector(0, 1, 0);
                v.normalize().multiply(explosionKnockback);
                v.setY(Math.max(v.getY(), 0.35 * Math.min(1.0, explosionKnockback / 0.8)));
                p.setVelocity(p.getVelocity().add(v));
            }
        }
    }

    private void actionBar(Player player, String key) {
        if (player.isOnline()) plugin.settings().actionBar(player, key);
    }

    // ------------------------------------------------------------------ восстановление

    /** Таймер / команда: вернуть все сломанные аметисты. Выгруженные чанки — при их загрузке. */
    public int restoreAll() {
        int restored = 0;
        for (Zone zone : zones.all()) {
            World world = Bukkit.getWorld(zone.world());
            for (long ck : new ArrayList<>(zone.brokenAmethysts().keySet())) {
                if (world != null && world.isChunkLoaded(Keys.chunkX(ck), Keys.chunkZ(ck))) {
                    restored += restoreChunk(zone, world, ck);
                } else if (zone.pendingAmethyst().add(ck)) {
                    zones.markDirty();
                }
            }
        }
        recount();
        return restored;
    }

    /** Вернуть аметисты зоны в загруженных чанках (перед удалением зоны). */
    public void restoreLoaded(Zone zone) {
        World world = Bukkit.getWorld(zone.world());
        if (world == null) return;
        for (long ck : new ArrayList<>(zone.brokenAmethysts().keySet())) {
            if (world.isChunkLoaded(Keys.chunkX(ck), Keys.chunkZ(ck))) restoreChunk(zone, world, ck);
        }
    }

    private int restoreChunk(Zone zone, World world, long ck) {
        zone.pendingAmethyst().remove(ck);
        Map<Long, String> broken = zone.brokenAmethysts().remove(ck);
        zones.markDirty();
        if (broken == null) return 0;
        int restored = 0;
        for (Map.Entry<Long, String> e : broken.entrySet()) {
            long k = e.getKey();
            Block block = world.getBlockAt(Keys.blockX(k), Keys.blockY(k), Keys.blockZ(k));
            if (restore(block, e.getValue())) restored++;
        }
        return restored;
    }

    private boolean restore(Block block, String raw) {
        BlockData data;
        try {
            data = Bukkit.createBlockData(raw);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        Material here = block.getType();
        boolean water = here == Material.WATER;
        if (!here.isAir() && !water && !BUDS.contains(here)) return false; // место заняли — не трогаем
        if (data instanceof Directional d
                && !bases.contains(block.getRelative(d.getFacing().getOppositeFace()).getType())) {
            return false; // аметистовый блок под друзой убрали
        }
        if (data instanceof Waterlogged w) w.setWaterlogged(water);
        block.setBlockData(data, false);
        restoreEffect.play(block.getLocation().add(0.5, 0.5, 0.5));
        return true;
    }

    /** Из ChunkLoadEvent: догоняем пропущенное восстановление. */
    public void onChunkLoad(String worldName, int cx, int cz) {
        List<Zone> list = zones.inChunk(worldName, cx, cz);
        if (list.isEmpty()) return;
        long ck = Keys.chunk(cx, cz);
        World world = null;
        for (Zone zone : list) {
            if (!zone.pendingAmethyst().contains(ck)) continue;
            if (world == null) world = Bukkit.getWorld(worldName);
            if (world == null) return;
            restoreChunk(zone, world, ck);
        }
    }

    private void resumePending() {
        for (Zone zone : zones.all()) {
            World world = Bukkit.getWorld(zone.world());
            if (world == null) continue;
            for (long ck : new ArrayList<>(zone.pendingAmethyst())) {
                if (world.isChunkLoaded(Keys.chunkX(ck), Keys.chunkZ(ck))) restoreChunk(zone, world, ck);
            }
        }
    }

    /** Сколько сломанных аметистов ждут восстановления (обновляется раз в секунду). */
    public int brokenCount() {
        return brokenCached;
    }
}
