package ru.freedom.archeology;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Дописывает в config.yml сервера новые настройки из новой версии плагина.
 *
 * Файл НЕ пересохраняется целиком: существующие строки (значения, кавычки, комментарии, порядок)
 * остаются как есть, а недостающие ключи вставляются текстом — вместе со своими комментариями —
 * в конец своей секции (или в конец файла). После вставки результат проверяется: если хоть одно
 * старое значение изменилось бы или YAML сломался — файл не трогаем.
 * Перед изменением делается копия config.yml.bak.
 */
public final class ConfigUpdater {

    private ConfigUpdater() {}

    /** Результат: новый текст файла и добавленные ключи. */
    record Result(String text, List<String> added, List<String> skipped) {}

    /** Возвращает список добавленных ключей (пустой — ничего не менялось). */
    public static List<String> update(JavaPlugin plugin) {
        File file = new File(plugin.getDataFolder(), "config.yml");
        if (!file.exists()) return List.of(); // saveDefaultConfig() создаст полный файл

        String defaults;
        try (InputStream in = plugin.getResource("config.yml")) {
            if (in == null) return List.of();
            defaults = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Не удалось прочитать стандартный config.yml", e);
            return List.of();
        }

        String current;
        try {
            current = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Не удалось прочитать config.yml", e);
            return List.of();
        }

        Result r;
        try {
            r = merge(current, defaults);
        } catch (InvalidConfigurationException e) {
            plugin.getLogger().warning("config.yml содержит ошибку, автообновление пропущено: " + e.getMessage());
            return List.of();
        } catch (IllegalStateException e) {
            plugin.getLogger().warning("Автообновление config.yml пропущено: " + e.getMessage());
            return List.of();
        }
        for (String key : r.skipped()) {
            plugin.getLogger().warning("Новую настройку " + key + " не удалось вставить автоматически — "
                    + "добавьте её вручную (пример в config.yml внутри jar)");
        }
        if (r.added().isEmpty()) return List.of();

        try {
            Files.copy(file.toPath(), new File(plugin.getDataFolder(), "config.yml.bak").toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(file.toPath(), r.text(), StandardCharsets.UTF_8);
            plugin.getLogger().info("config.yml дополнен новыми настройками (" + r.added().size() + "): "
                    + String.join(", ", r.added()) + ". Старые настройки не изменены, копия — config.yml.bak");
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Не удалось сохранить обновлённый config.yml", e);
            return List.of();
        }
        return r.added();
    }

    // ------------------------------------------------------------------ слияние текста

    /**
     * Вставляет в текст current ключи из defaults, которых там нет.
     *
     * @throws InvalidConfigurationException current — битый YAML
     * @throws IllegalStateException         проверка результата не прошла (ничего не менять)
     */
    static Result merge(String current, String defaults) throws InvalidConfigurationException {
        YamlConfiguration cur = new YamlConfiguration();
        cur.loadFromString(current);
        YamlConfiguration def = new YamlConfiguration();
        def.loadFromString(defaults);

        String nl = current.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>(Arrays.asList(current.split("\r?\n", -1)));
        // хвостовую пустую строку от split убираем и вернём при сборке
        boolean trailingNewline = !lines.isEmpty() && lines.get(lines.size() - 1).isEmpty();
        if (trailingNewline) lines.remove(lines.size() - 1);
        List<String> defLines = Arrays.asList(defaults.split("\r?\n", -1));
        List<Key> defKeys = scan(defLines);

        List<String> added = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String key : def.getKeys(true)) {
            if (cur.contains(key, true) || insideAny(added, key) || insideAny(skipped, key)) continue;
            if (hasLeafAncestor(cur, key)) continue; // у админа на этом месте значение, а не секция

            Key dk = find(defKeys, key);
            if (dk == null) {
                skipped.add(key);
                continue;
            }
            List<String> block = block(defLines, dk);
            int parentDot = key.lastIndexOf('.');
            if (parentDot < 0) {
                // ключ верхнего уровня — в конец файла
                while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) lines.remove(lines.size() - 1);
                if (!lines.isEmpty() && !block.get(0).isBlank()) lines.add("");
                lines.addAll(block);
            } else {
                List<Key> keys = scan(lines);
                Key parent = find(keys, key.substring(0, parentDot));
                if (parent == null) {
                    skipped.add(key);
                    continue;
                }
                // отступ как у соседних ключей в файле админа (если секция пустая — как в стандартном)
                int target = childIndent(lines, parent);
                if (target < 0) {
                    Key defParent = find(defKeys, key.substring(0, parentDot));
                    target = parent.indent + (defParent == null ? 2 : Math.max(1, dk.indent - defParent.indent));
                }
                lines.addAll(endOfBlock(lines, parent), reindent(block, target - dk.indent));
            }
            added.add(key);
        }
        if (added.isEmpty()) return new Result(current, added, skipped);

        String text = String.join(nl, lines) + (trailingNewline ? nl : "");
        verify(cur, def, text, added);
        return new Result(text, added, skipped);
    }

    /** Все старые значения на месте, новые ключи читаются. Иначе — исключение. */
    private static void verify(YamlConfiguration before, YamlConfiguration def, String text, List<String> added) {
        YamlConfiguration after = new YamlConfiguration();
        try {
            after.loadFromString(text);
        } catch (InvalidConfigurationException e) {
            throw new IllegalStateException("после вставки YAML не читается: " + e.getMessage());
        }
        for (String key : before.getKeys(true)) {
            if (before.isConfigurationSection(key)) continue;
            if (!Objects.equals(before.get(key), after.get(key))) {
                throw new IllegalStateException("после вставки изменилось бы значение " + key);
            }
        }
        for (String key : added) {
            if (!after.contains(key, true)) throw new IllegalStateException("не удалось вставить " + key);
            if (!def.isConfigurationSection(key) && !Objects.equals(def.get(key), after.get(key))) {
                throw new IllegalStateException("ключ " + key + " вставился с другим значением");
            }
        }
    }

    // ------------------------------------------------------------------ разбор строк YAML

    /** Строка «ключ:» в файле: полный путь, отступ и номер строки. */
    private record Key(String path, int indent, int line) {}

    private static final Pattern KEY = Pattern.compile("^( *)(\"[^\"]+\"|'[^']+'|[^\\s#'\"\\-][^:#]*?)\\s*:(\\s.*)?$");

    private static List<Key> scan(List<String> lines) {
        List<Key> out = new ArrayList<>();
        List<Key> stack = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (isBlankOrComment(line)) continue;
            int indent = indent(line);
            while (!stack.isEmpty() && stack.get(stack.size() - 1).indent >= indent) stack.remove(stack.size() - 1);
            Matcher m = KEY.matcher(line);
            if (!m.matches()) continue; // элемент списка, продолжение строки и т.п.
            String name = m.group(2).trim();
            if ((name.startsWith("\"") && name.endsWith("\"")) || (name.startsWith("'") && name.endsWith("'"))) {
                name = name.substring(1, name.length() - 1);
            }
            String path = stack.isEmpty() ? name : stack.get(stack.size() - 1).path + "." + name;
            Key k = new Key(path, indent, i);
            out.add(k);
            stack.add(k);
        }
        return out;
    }

    private static Key find(List<Key> keys, String path) {
        for (Key k : keys) if (k.path.equals(path)) return k;
        return null;
    }

    /** Строки ключа вместе с комментариями над ним (из стандартного конфига). */
    private static List<String> block(List<String> lines, Key k) {
        int start = k.line;
        while (start > 0 && isComment(lines.get(start - 1)) && indent(lines.get(start - 1)) == k.indent) start--;
        // пустая строка перед комментарием-заголовком — для читаемости
        if (start < k.line && start > 0 && lines.get(start - 1).isBlank()) start--;
        int end = endOfBlock(lines, k);
        return new ArrayList<>(lines.subList(start, end));
    }

    /** Индекс строки сразу после последней строки содержимого ключа. */
    private static int endOfBlock(List<String> lines, Key k) {
        int j = k.line + 1;
        while (j < lines.size()) {
            String l = lines.get(j);
            if (!isBlankOrComment(l) && indent(l) <= k.indent && !isListItemOf(l, k)) break;
            j++;
        }
        // хвостовые пустые строки и комментарии уровня ключа относятся к следующему ключу
        while (j > k.line + 1) {
            String l = lines.get(j - 1);
            if (l.isBlank() || (isComment(l) && indent(l) <= k.indent)) j--;
            else break;
        }
        return j;
    }

    /** Список может идти на том же отступе, что и ключ («key:\n- a»). */
    private static boolean isListItemOf(String line, Key k) {
        return indent(line) == k.indent && line.trim().startsWith("-");
    }

    /** Отступ дочерних ключей секции в файле, или -1, если детей-ключей нет. */
    private static int childIndent(List<String> lines, Key parent) {
        for (int i = parent.line + 1; i < lines.size(); i++) {
            String l = lines.get(i);
            if (isBlankOrComment(l)) continue;
            int ind = indent(l);
            return ind > parent.indent && !l.trim().startsWith("-") ? ind : -1;
        }
        return -1;
    }

    private static List<String> reindent(List<String> block, int delta) {
        if (delta == 0) return block;
        List<String> out = new ArrayList<>(block.size());
        String pad = " ".repeat(Math.max(0, delta));
        for (String l : block) {
            if (l.isBlank()) out.add(l);
            else if (delta > 0) out.add(pad + l);
            else out.add(l.substring(Math.min(-delta, indent(l))));
        }
        return out;
    }

    private static int indent(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') i++;
        return i;
    }

    private static boolean isComment(String line) {
        return line.trim().startsWith("#");
    }

    private static boolean isBlankOrComment(String line) {
        return line.isBlank() || isComment(line);
    }

    // ------------------------------------------------------------------ ключи

    /** Какой-то из родителей ключа существует, но это не секция (например, строка). */
    private static boolean hasLeafAncestor(ConfigurationSection cfg, String key) {
        int dot = key.indexOf('.');
        while (dot > 0) {
            String parent = key.substring(0, dot);
            if (cfg.contains(parent, true) && !cfg.isConfigurationSection(parent)) return true;
            dot = key.indexOf('.', dot + 1);
        }
        return false;
    }

    private static boolean insideAny(List<String> keys, String key) {
        for (String a : keys) if (key.startsWith(a + ".")) return true;
        return false;
    }
}
