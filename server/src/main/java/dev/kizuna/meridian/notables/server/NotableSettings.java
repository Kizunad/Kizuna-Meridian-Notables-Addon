package dev.kizuna.meridian.notables.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

/**
 * meridian-notables.toml：心境的长短与快慢、学新式的门槛、训练成长的上限、成长等级怎么折、名声与好感的增减（含搅场、打死）、
 * 每 tick 结算几人、
 * 在场的人物隔多少 tick 把身体上练出来的经验读回账本。
 */
public record NotableSettings(Mood mood, Study study, Standing standing, int growthCap, int gradeGrowthStep,
                              int eventsKept, int settlesPerTick, int readBackTicks) {
    public static final String DEFAULT_RESOURCE = "/meridian-notables.toml";
    public static final int PERCENT = 100;
    private static final int MAX_DAYS = 10_000;
    /** 一段养伤最长几日：养伤的人不接比试，拖太久会把靠他推进的事卡住。 */
    public static final int REST_LIMIT = 7;
    private static final int MAX_RATE = 1_000;
    private static final int MAX_LEVEL = 64;
    private static final int MAX_POINTS = 1_000_000;
    private static final int MAX_BASIS_POINTS = 10_000;
    private static final int MAX_FAVOR = 100;
    private static final int MAX_EVENTS = 1_024;
    private static final int MAX_TICKS = 72_000;
    private static final Set<String> KEYS = Set.of("rest_days", "rest_gap_days", "spur_days", "spur_rate",
            "content_days", "content_rate", "side_share", "study_gate_level", "study_cost", "growth_cap", "grade_growth_step",
            "level_renown",
            "learned_renown", "defeat_renown", "victory_renown", "defeat_favor", "disrupt_favor", "slain_favor",
            "events_kept", "settles_per_tick", "read_back_ticks");

    /** 养伤、知耻、得意各几日，知耻与得意期间按常态的百分之几成长；伤好以后几日内再出事不再养伤。 */
    public record Mood(int restDays, int restGapDays, int spurDays, int spurRate, int contentDays, int contentRate) { }

    /** 其余已学式得主练式的百分之几；最高的式到第几级才学新式；学成要多少领悟点。 */
    public record Study(int sideShare, int gateLevel, int cost) { }

    /** 名声与好感的增减：搅场、打死各扣这名玩家多少好感（写正数）。 */
    public record Standing(int levelRenown, int learnedRenown, int defeatRenown, int victoryRenown, int defeatFavor,
                           int disruptFavor, int slainFavor) { }

    public static NotableSettings load(Path path) {
        return load(path, added -> { });
    }

    /**
     * 首次启动导出可编辑默认值；以后读取已有配置，不重写运营方的调整。旧版导出的文件缺新加的键时，
     * 按默认值补上并写回文件，补了哪些键交给 {@code filled}（调用方记一行日志）。
     */
    public static NotableSettings load(Path path, Consumer<List<String>> filled) {
        try {
            if (!Files.exists(path)) {
                Files.createDirectories(path.toAbsolutePath().getParent());
                Files.writeString(path, defaultText());
            }
            var backfill = ConfigBackfill.fill(Files.readString(path), defaultText());
            // 先解析补齐后的配置，合法才写回：有不认识的键或非法值时文件保持原样，照旧拒绝启动。
            NotableSettings settings = parse(backfill.text());
            if (!backfill.added().isEmpty()) {
                Files.writeString(path, backfill.text());
                filled.accept(backfill.added());
            }
            return settings;
        } catch (IOException failure) {
            throw new IllegalStateException("读不了江湖人物配置：" + path, failure);
        }
    }

    public static NotableSettings defaults() {
        // 单测和没有配置目录的调用方直接读包内默认值。
        return parse(defaultText());
    }

    private static String defaultText() {
        try (InputStream input = NotableSettings.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("缺少默认配置 " + DEFAULT_RESOURCE);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("读不了默认配置 " + DEFAULT_RESOURCE, failure);
        }
    }

    public static NotableSettings parse(String text) {
        // 每个键都要写（load 先按默认值补齐旧文件缺的键）；不认识的键拒绝，免得写错键名还以为生效了。
        TomlParseResult config = Toml.parse(text);
        if (config.hasErrors()) {
            throw new IllegalArgumentException("江湖人物配置格式不对：" + config.errors());
        }
        for (String key : config.keySet()) {
            if (!KEYS.contains(key)) {
                throw new IllegalArgumentException("江湖人物配置里有不认识的键：" + key);
            }
        }
        var mood = new Mood(whole(config, "rest_days", 0, REST_LIMIT), whole(config, "rest_gap_days", 1, MAX_DAYS),
                whole(config, "spur_days", 0, MAX_DAYS),
                whole(config, "spur_rate", 0, MAX_RATE), whole(config, "content_days", 0, MAX_DAYS),
                whole(config, "content_rate", 0, MAX_RATE));
        var study = new Study(whole(config, "side_share", 0, PERCENT), whole(config, "study_gate_level", 1, MAX_LEVEL),
                whole(config, "study_cost", 1, MAX_POINTS));
        var standing = new Standing(whole(config, "level_renown", -MAX_POINTS, MAX_POINTS),
                whole(config, "learned_renown", -MAX_POINTS, MAX_POINTS),
                whole(config, "defeat_renown", -MAX_POINTS, MAX_POINTS),
                whole(config, "victory_renown", -MAX_POINTS, MAX_POINTS),
                whole(config, "defeat_favor", 0, MAX_FAVOR), whole(config, "disrupt_favor", 0, MAX_FAVOR),
                whole(config, "slain_favor", 0, MAX_FAVOR));
        return new NotableSettings(mood, study, standing, whole(config, "growth_cap", 0, MAX_BASIS_POINTS),
                whole(config, "grade_growth_step", 1, MAX_BASIS_POINTS), whole(config, "events_kept", 1, MAX_EVENTS), whole(config, "settles_per_tick", 1, MAX_POINTS),
                whole(config, "read_back_ticks", 1, MAX_TICKS));
    }

    private static int whole(TomlParseResult config, String key, int minimum, int maximum) {
        // 整数且在范围内；缺键、写成小数或字符串都拒绝。
        if (!config.isLong(key)) {
            throw new IllegalArgumentException("江湖人物配置 " + key + " 要写整数：" + config.get(key));
        }
        long value = config.getLong(key);
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException(
                    "江湖人物配置 " + key + " 要在 " + minimum + " 到 " + maximum + " 之间：" + value);
        }
        return (int) value;
    }
}
