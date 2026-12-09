package dev.kizuna.meridian.notables.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class NotableSettingsTest {
    @Test
    public void bundledDefaultsAreTheDocumentedNumbers() {
        NotableSettings settings = NotableSettings.defaults();

        assertEquals(new NotableSettings.Mood(2, 1, 30, 200, 10, 50), settings.mood());
        assertEquals(new NotableSettings.Study(50, 4, 300), settings.study());
        assertEquals(new NotableSettings.Standing(1, 2, -1, 2, 5, 20, 40), settings.standing());
        assertEquals(5_000, settings.growthCap());
        assertEquals(1_250, settings.gradeGrowthStep());
        assertEquals(64, settings.eventsKept());
        assertEquals(16, settings.settlesPerTick());
        assertEquals(200, settings.readBackTicks());
    }

    @Test
    public void firstLoadExportsTheDefaultsAndLaterLoadsKeepEdits() throws IOException {
        Path directory = Files.createTempDirectory("notables-settings");
        Path file = directory.resolve("config").resolve("meridian-notables.toml");

        assertEquals(NotableSettings.defaults(), NotableSettings.load(file));
        assertTrue("首次读取没有导出默认配置", Files.exists(file));
        Files.writeString(file, Files.readString(file).replace("settles_per_tick = 16", "settles_per_tick = 4"));
        assertEquals(4, NotableSettings.load(file).settlesPerTick());
    }

    @Test
    public void unknownMissingOrOutOfRangeKeysAreRejected() throws IOException {
        String defaults = bundled();

        assertThrows(IllegalArgumentException.class, () -> NotableSettings.parse(defaults + "\nspur_rat = 3\n"));
        // 养伤的人不接比试：一段养伤最多 7 日，伤好以后至少留 1 日不再养伤。
        assertEquals(7, NotableSettings.parse(defaults.replace("rest_days = 2", "rest_days = 7")).mood().restDays());
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("rest_days = 2", "rest_days = 8")));
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("rest_gap_days = 1", "rest_gap_days = 0")));
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("study_cost = 300", "")));
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("study_cost = 300", "study_cost = 0")));
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("side_share = 50", "side_share = 101")));
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("spur_rate = 200", "spur_rate = 2.5")));
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("slain_favor = 40", "slain_favor = 101")));
        assertThrows(IllegalArgumentException.class,
                () -> NotableSettings.parse(defaults.replace("disrupt_favor = 20", "disrupt_favor = -1")));
    }

    @Test
    public void anOldConfigMissingNewKeysLoadsAndIsCompletedOnDisk() throws IOException {
        // 加 rest_gap_days 之前（fac4fdc，12-08）导出的文件：照常启动，按默认值补上并写回，运营方改过的值不动。
        Path file = Files.createTempDirectory("notables-upgrade").resolve("meridian-notables.toml");
        String old;
        try (InputStream input = getClass().getResourceAsStream("/config-before-rest-gap/meridian-notables.toml")) {
            old = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertFalse(old.contains("rest_gap_days"));
        Files.writeString(file, old.replace("settles_per_tick = 16", "settles_per_tick = 4"));
        var reported = new ArrayList<List<String>>();

        NotableSettings settings = NotableSettings.load(file, reported::add);

        assertEquals(List.of(List.of("rest_gap_days")), reported);
        assertEquals(1, settings.mood().restGapDays());
        assertEquals(4, settings.settlesPerTick());
        String written = Files.readString(file);
        assertTrue(written.startsWith(old.replace("settles_per_tick = 16", "settles_per_tick = 4")));
        assertTrue(written.contains("\nrest_gap_days = 1\n"));
        assertEquals(settings, NotableSettings.parse(written));
        // 补齐以后再读不再改文件、不再报。
        NotableSettings.load(file, reported::add);
        assertEquals(1, reported.size());
        assertEquals(written, Files.readString(file));
    }

    @Test
    public void backfilledKeysGoAboveTheFirstTable() {
        // 有表的配置：补的顶层键插在第一个表头前，不落进表里；不认识的键和原有注释留着。
        var filled = ConfigBackfill.fill("# 运营方的注释\nkept = 5\nodd = 1\n[section]\ninner = 2\n",
                "# 说明 a\nkept = 1\n# 说明 b\nfresh = 3\n[section]\ninner = 9\n");

        assertEquals(List.of("fresh"), filled.added());
        assertEquals("# 运营方的注释\nkept = 5\nodd = 1\n" + ConfigBackfill.HEADER + "\n# 说明 b\nfresh = 3\n\n"
                + "[section]\ninner = 2\n", filled.text());
        var toml = org.tomlj.Toml.parse(filled.text());
        assertEquals(Long.valueOf(3), toml.getLong("fresh"));
        assertEquals(Long.valueOf(2), toml.getLong("section.inner"));
    }

    @Test
    public void aStudyGateOutsideTheLevelTableFailsAtAssembly() throws IOException {
        // 等级表只有五级，门槛写第六级：装配成长规则时就失败，不等到结算才发现。
        var scale = new PracticeScale(List.of(0L, 300L, 900L, 2_100L, 4_200L));
        NotableSettings beyond = NotableSettings.parse(bundled().replace("study_gate_level = 4",
                "study_gate_level = 6"));

        assertThrows(IllegalArgumentException.class, () -> new NotableGrowth(beyond, scale));
    }

    @Test
    public void profilesRejectBlankKeysAndAbsurdDiligence() {
        assertThrows(IllegalArgumentException.class,
                () -> new NotableProfile(" ", NotableProfile.LAX, Temperament.YIELDING, Map.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new NotableProfile("someone",
                NotableProfile.MAX_DILIGENCE + 1, Temperament.YIELDING, Map.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new NotableProfile("someone", -1, Temperament.YIELDING, Map.of(), List.of()));
    }

    private static String bundled() throws IOException {
        try (InputStream input = NotableSettings.class.getResourceAsStream(NotableSettings.DEFAULT_RESOURCE)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
