package dev.kizuna.meridian.notables.server;

import java.util.ArrayList;
import java.util.List;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

/**
 * 旧版导出的配置缺新版加的键时，按包内默认值补上：只补顶层缺的键（连同默认文件里紧挨着它的注释），
 * 运营方写过的值、不认识的键和原有注释一概不动。补上的键插在第一个表头之前，免得落进某个表里。
 */
final class ConfigBackfill {
    static final String HEADER = "# 以下键是升级时按默认值补上的，可以照常修改。";

    /** 补完以后的文本，和补了哪些键（没补就是原文和空表）。 */
    record Filled(String text, List<String> added) { }

    private ConfigBackfill() {
    }

    static Filled fill(String current, String defaults) {
        // 现有文件本身解析不了就原样返回，交给正常解析去报格式错。
        TomlParseResult have = Toml.parse(current);
        if (have.hasErrors()) {
            return new Filled(current, List.of());
        }
        var block = new StringBuilder();
        var added = new ArrayList<String>();
        var comments = new ArrayList<String>();
        for (String line : defaults.split("\n", -1)) {
            String trimmed = line.strip();
            if (trimmed.startsWith("[")) {
                break;
            }
            if (trimmed.isEmpty()) {
                comments.clear();
                continue;
            }
            if (trimmed.startsWith("#")) {
                comments.add(line);
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (equals <= 0) {
                comments.clear();
                continue;
            }
            String key = trimmed.substring(0, equals).strip();
            if (!have.contains(key)) {
                comments.forEach(comment -> block.append(comment).append('\n'));
                block.append(line).append('\n');
                added.add(key);
            }
            comments.clear();
        }
        if (added.isEmpty()) {
            return new Filled(current, List.of());
        }
        return new Filled(insert(current, "\n" + HEADER + "\n" + block), List.copyOf(added));
    }

    private static String insert(String current, String block) {
        // 有表头就插在第一个表头前，没有就接在文件末尾；原文末尾缺换行时先补一个。
        int offset = 0;
        for (String line : current.split("\n", -1)) {
            if (line.strip().startsWith("[")) {
                return current.substring(0, offset) + block.substring(1) + "\n" + current.substring(offset);
            }
            offset += line.length() + 1;
        }
        String base = current.isEmpty() || current.endsWith("\n") ? current : current + "\n";
        return base + block;
    }
}
