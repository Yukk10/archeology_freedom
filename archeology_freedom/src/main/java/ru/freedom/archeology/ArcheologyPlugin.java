package ru.freedom.archeology;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import ru.freedom.archeology.amethyst.AmethystService;
import ru.freedom.archeology.command.AmethystCommand;
import ru.freedom.archeology.command.ArcheologyCommand;
import ru.freedom.archeology.listener.AmethystListener;
import ru.freedom.archeology.listener.DeathLossListener;
import ru.freedom.archeology.hook.ArcheologyExpansion;
import ru.freedom.archeology.listener.WandListener;
import ru.freedom.archeology.listener.ZoneListener;
import ru.freedom.archeology.loot.ItemResolver;
import ru.freedom.archeology.loot.LootTable;
import ru.freedom.archeology.loot.MobLoot;
import ru.freedom.archeology.loot.DisplayItem;
import ru.freedom.archeology.loot.HiddenLoot;
import ru.freedom.archeology.listener.LootRevealListener;
import ru.freedom.archeology.listener.BrushRegionListener;
import ru.freedom.archeology.regen.RegenService;
import ru.freedom.archeology.zone.ZoneManager;

import java.util.List;

public final class ArcheologyPlugin extends JavaPlugin {

    private Settings settings;
    private ZoneManager zones;
    private LootTable loot;
    private RegenService regen;
    private AmethystService amethyst;
    private DeathLossListener deathLoss;
    private WandListener wand;
    /** Хранится как Object: класс PlaceholderAPI загружается, только если PAPI установлен. */
    private Object expansion;

    @Override
    public void onEnable() {
        ConfigUpdater.update(this); // дописать новые настройки, не трогая старые
        saveDefaultConfig();
        reloadConfig();
        settings = new Settings(getConfig());
        ItemResolver resolver = new ItemResolver(getLogger());
        MobLoot mobs = new MobLoot(this, resolver);
        loot = new LootTable(resolver, mobs, new HiddenLoot(this, resolver), "loots", false);

        zones = new ZoneManager(this);
        zones.load();
        amethyst = new AmethystService(this, zones,
                new LootTable(resolver, mobs, loot.hidden(), "amethyst.loots", true));
        deathLoss = new DeathLossListener(this, resolver);
        loadLoot();

        regen = new RegenService(this, zones);
        wand = new WandListener(this);

        Bukkit.getPluginManager().registerEvents(wand, this);
        Bukkit.getPluginManager().registerEvents(new ZoneListener(this), this);
        Bukkit.getPluginManager().registerEvents(new LootRevealListener(loot.mobs(), loot.hidden()), this);
        Bukkit.getPluginManager().registerEvents(new BrushRegionListener(this), this);
        Bukkit.getPluginManager().registerEvents(new AmethystListener(this, amethyst), this);
        Bukkit.getPluginManager().registerEvents(deathLoss, this);

        ArcheologyCommand command = new ArcheologyCommand(this);
        AmethystCommand amethystCommand = new AmethystCommand(this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            event.registrar().register(command.build(), "Зоны археологии", List.of("arch"));
            event.registrar().register(amethystCommand.build(), "Аметисты в зонах археологии", List.of("amarch"));
        });

        regen.start();
        amethyst.start();

        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            expansion = ArcheologyExpansion.hook(this);
            getLogger().info("PlaceholderAPI: %archeology_timer%, %archeology_amethyst_timer% зарегистрированы.");
        }
        getLogger().info("Загружено зон: " + zones.all().size() + ", лута: " + loot.size()
                + ", лута аметистов: " + amethyst.lootSize());
    }

    @Override
    public void onDisable() {
        if (expansion != null) {
            try {
                ArcheologyExpansion.unhook(expansion);
            } catch (Throwable ignored) {
            }
        }
        if (regen != null) regen.stop();
        if (amethyst != null) amethyst.stop();
        if (zones != null) zones.save(false); // синхронно — сервер выключается
    }

    /** /archeology reload */
    public void reloadAll() {
        int oldReload = settings.reloadTime;
        ConfigUpdater.update(this);
        reloadConfig();
        settings = new Settings(getConfig());
        if (loadLoot()) amethyst.resetTimer();
        if (settings.reloadTime != oldReload) regen.resetTimer();
    }

    /** Возвращает true, если изменилось время восстановления аметистов. */
    private boolean loadLoot() {
        loot.resolver().clear();
        loot.mobs().configure(DisplayItem.parse(getConfig().getString("mob-loot.display-item", "auto"),
                getConfig().getString("mob-loot.fallback-item", "block"), "mob-loot", DisplayItem.Mode.AUTO, getLogger()));
        loot.hidden().configure(DisplayItem.parse(getConfig().getString("item-loot.display-item", "none"),
                getConfig().getString("item-loot.fallback-item", "block"), "item-loot", DisplayItem.Mode.NONE, getLogger()));
        loot.load(getConfig().getList("loots"), getLogger());
        deathLoss.configure(getConfig(), getLogger());
        return amethyst.configure(getConfig(), getLogger());
    }

    public Settings settings() { return settings; }
    public ZoneManager zones() { return zones; }
    public LootTable loot() { return loot; }
    public RegenService regen() { return regen; }
    public AmethystService amethyst() { return amethyst; }
    public WandListener wand() { return wand; }
}
