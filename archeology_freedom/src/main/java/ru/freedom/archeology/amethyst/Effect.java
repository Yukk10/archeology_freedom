package ru.freedom.archeology.amethyst;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * Частицы и звуки из конфига.
 *
 * particles: "ИМЯ:количество:разброс:скорость[:#RRGGBB]" — например "SMOKE:20:0.3:0.02",
 *            "DUST:40:0.4:0:#B88CFF". Цвет нужен только частицам с цветом (DUST, ENTITY_EFFECT...).
 * sounds:    "ИМЯ:громкость:тон" — например "BLOCK_AMETHYST_BLOCK_HIT:1:0.6"
 *            или ключ звука (в т.ч. из ресурспака): "minecraft:block.amethyst_block.chime:1:1.2".
 */
public final class Effect {

    private record ParticleSpec(Particle particle, int count, double spread, double speed, Object data) {}

    private record SoundSpec(Sound sound, String key, float volume, float pitch) {}

    public static final Effect NONE = new Effect(List.of(), List.of());

    private static final Color AMETHYST = Color.fromRGB(0xB88CFF);

    private final List<ParticleSpec> particles;
    private final List<SoundSpec> sounds;

    private Effect(List<ParticleSpec> particles, List<SoundSpec> sounds) {
        this.particles = particles;
        this.sounds = sounds;
    }

    public static Effect parse(ConfigurationSection section, String path, Logger log) {
        if (section == null) return NONE;
        List<ParticleSpec> particles = new ArrayList<>();
        for (String line : section.getStringList("particles")) {
            ParticleSpec p = particle(line, path, log);
            if (p != null) particles.add(p);
        }
        List<SoundSpec> sounds = new ArrayList<>();
        for (String line : section.getStringList("sounds")) {
            SoundSpec s = sound(line, path, log);
            if (s != null) sounds.add(s);
        }
        return new Effect(List.copyOf(particles), List.copyOf(sounds));
    }

    public void play(Location at) {
        World world = at.getWorld();
        if (world == null) return;
        for (ParticleSpec p : particles) {
            try {
                world.spawnParticle(p.particle(), at, p.count(), p.spread(), p.spread(), p.spread(), p.speed(), p.data());
            } catch (Throwable ignored) {
                // неподходящие данные частицы — молча пропускаем, предупреждение было при загрузке
            }
        }
        for (SoundSpec s : sounds) {
            if (s.sound() != null) world.playSound(at, s.sound(), SoundCategory.BLOCKS, s.volume(), s.pitch());
            else world.playSound(at, s.key(), SoundCategory.BLOCKS, s.volume(), s.pitch());
        }
    }

    // ------------------------------------------------------------------ разбор

    private static ParticleSpec particle(String line, String path, Logger log) {
        String[] p = line.trim().split(":");
        Particle particle;
        try {
            particle = Particle.valueOf(p[0].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            log.warning(path + ": неизвестная частица " + p[0] + " (список: https://jd.papermc.io/paper/1.21.10/org/bukkit/Particle.html)");
            return null;
        }
        try {
            int count = p.length > 1 ? Integer.parseInt(p[1].trim()) : 10;
            double spread = p.length > 2 ? Double.parseDouble(p[2].trim().replace(',', '.')) : 0.3;
            double speed = p.length > 3 ? Double.parseDouble(p[3].trim().replace(',', '.')) : 0.0;
            Color color = p.length > 4 ? color(p[4].trim()) : AMETHYST;
            Object data = data(particle, color);
            if (data == UNSUPPORTED) {
                log.warning(path + ": частица " + particle + " требует особых данных и не поддерживается");
                return null;
            }
            return new ParticleSpec(particle, Math.max(0, count), spread, speed, data);
        } catch (IllegalArgumentException e) {
            log.warning(path + ": неверная строка частицы (нужно ИМЯ:количество:разброс:скорость): " + line);
            return null;
        }
    }

    private static final Object UNSUPPORTED = new Object();

    private static Object data(Particle particle, Color color) {
        Class<?> t = particle.getDataType();
        if (t == Void.class) return null;
        if (t == Particle.DustOptions.class) return new Particle.DustOptions(color, 1.3f);
        if (t == Particle.DustTransition.class) return new Particle.DustTransition(color, Color.WHITE, 1.3f);
        if (t == Color.class) return color;
        if (t == BlockData.class) return Material.AMETHYST_CLUSTER.createBlockData();
        if (t == ItemStack.class) return new ItemStack(Material.AMETHYST_SHARD);
        if (t == Float.class) return 0f;
        if (t == Integer.class) return 0;
        return UNSUPPORTED;
    }

    private static Color color(String s) {
        String hex = s.startsWith("#") ? s.substring(1) : s;
        return Color.fromRGB(Integer.parseInt(hex, 16) & 0xFFFFFF);
    }

    private static SoundSpec sound(String line, String path, Logger log) {
        String[] p = line.trim().split(":");
        // С конца отрезаем до двух чисел (громкость, тон) — имя звука может содержать ':'.
        int end = p.length;
        float[] nums = {1f, 1f};
        int found = 0;
        while (end > 1 && found < 2 && isNumber(p[end - 1])) {
            end--;
            found++;
        }
        for (int i = 0; i < found; i++) nums[i] = Float.parseFloat(p[end + i].trim().replace(',', '.'));
        String name = String.join(":", java.util.Arrays.copyOfRange(p, 0, end)).trim();
        if (name.isEmpty()) {
            log.warning(path + ": пустое имя звука: " + line);
            return null;
        }
        if (name.indexOf('.') < 0 && name.indexOf(':') < 0) {
            Sound sound = soundConstant(name);
            if (sound == null) {
                log.warning(path + ": неизвестный звук " + name + " (можно указать ключ: minecraft:block.amethyst_block.hit)");
                return null;
            }
            return new SoundSpec(sound, null, nums[0], nums[1]);
        }
        return new SoundSpec(null, name.toLowerCase(Locale.ROOT), nums[0], nums[1]);
    }

    private static boolean isNumber(String s) {
        try {
            Float.parseFloat(s.trim().replace(',', '.'));
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Sound в новых версиях — не enum, поэтому берём константу по имени через рефлексию. */
    private static Sound soundConstant(String name) {
        try {
            Object o = Sound.class.getField(name.toUpperCase(Locale.ROOT)).get(null);
            return o instanceof Sound s ? s : null;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }
}
