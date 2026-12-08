package dev.kizuna.meridian.notables.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Event;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Ledger;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Relation;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.Test;

public class NotableGrowthTest {
    private static final PracticeScale SCALE = new PracticeScale(List.of(0L, 300L, 900L, 2_100L, 4_200L));
    private static final NotableGrowth GROWTH = new NotableGrowth(NotableSettings.defaults(), SCALE);
    private static final String THRUST = "test:thrust";
    private static final String LIFT = "test:lift";
    private static final String SWEEP = "test:sweep";
    private static final String PLAYER = "00000000-0000-0000-0000-000000000001";
    private static final String OTHER = "00000000-0000-0000-0000-000000000002";
    private static final int PERF_PEOPLE = 1_000;
    private static final long PERF_DAYS = 365;
    private static final int PERF_ROUNDS = 30;
    private static final long PERF_BUDGET_MICROS = 50_000;

    private static NotableProfile swordsman() {
        // 勤度 30，两式都从四级起，清单里还有一式要学。
        var starting = new LinkedHashMap<String, Integer>();
        starting.put(THRUST, 4);
        starting.put(LIFT, 4);
        return new NotableProfile("swordsman", NotableProfile.KEEN, Temperament.YIELDING, starting, List.of(SWEEP));
    }

    @Test
    public void foundingStartsAtProfileLevelsWithoutBackFill() {
        Notable founded = GROWTH.found(swordsman(), 50);

        assertEquals(50, founded.getFoundedDay());
        assertEquals(50, founded.getSettledDay());
        assertEquals(2_100, founded.getFormsOrThrow(THRUST));
        assertEquals(2_100, founded.getFormsOrThrow(LIFT));
        assertEquals("已有四级的式，建档当天就开始学清单里的下一式", SWEEP, founded.getStudying());
        assertEquals(0, founded.getArmGrowth());
        assertEquals(0, founded.getEventsCount());
    }

    @Test
    public void ordinaryDaysGiveFocusFullAndOthersHalf() {
        Notable settled = GROWTH.settle(GROWTH.found(swordsman(), 0), swordsman(), 5);

        // 并列时主练式取字典序在前的 test:lift：每日 30；另一式每日 15；领悟点和训练成长每日 30。
        assertEquals(2_250, settled.getFormsOrThrow(LIFT));
        assertEquals(2_175, settled.getFormsOrThrow(THRUST));
        assertEquals(150, settled.getInsight());
        assertEquals(150, settled.getArmGrowth());
        assertEquals(150, settled.getLegGrowth());
        assertEquals(5, settled.getSettledDay());
    }

    @Test
    public void defeatRestsThenSpursUntilTheFocusFormMaxesOnDayFortyTwo() {
        NotableProfile profile = swordsman();
        Notable beaten = GROWTH.defeated(GROWTH.found(profile, 0), profile, PLAYER, 0);

        // 第 1、2 日养伤不长。
        assertEquals(2_100, GROWTH.settle(beaten, profile, 2).getFormsOrThrow(LIFT));
        // 第 3 日起知耻，每日 60。
        assertEquals(2_160, GROWTH.settle(beaten, profile, 3).getFormsOrThrow(LIFT));
        // 知耻 30 日到第 32 日：2,100 + 1,800。
        assertEquals(3_900, GROWTH.settle(beaten, profile, 32).getFormsOrThrow(LIFT));
        // 之后常态每日 30，第 41 日还差 30，第 42 日满级。
        assertEquals(4_170, GROWTH.settle(beaten, profile, 41).getFormsOrThrow(LIFT));
        Notable maxed = GROWTH.settle(beaten, profile, 42);
        assertEquals(4_200, maxed.getFormsOrThrow(LIFT));
        Event levelUp = maxed.getEventsList().stream()
                .filter(event -> event.getKind() == Event.Kind.LEVEL_UP && event.getSubject().equals(LIFT))
                .findFirst().orElseThrow();
        assertEquals(42, levelUp.getDay());
        assertEquals(5, levelUp.getValue());
        // 记这名玩家胜一场，服气的人好感 +5，名声先 −1。
        assertEquals(1, beaten.getRelationsOrThrow(PLAYER).getPlayerWins());
        assertEquals(5, beaten.getRelationsOrThrow(PLAYER).getFavor());
        assertEquals(-1, beaten.getRenown());
    }

    @Test
    public void afterTheFocusFormMaxesTheNextHighestTakesOver() {
        NotableProfile profile = swordsman();
        Notable founded = GROWTH.found(profile, 0);

        // 常态：主练式 70 日满级（2,100 ÷ 30）；另一式那时是 2,100 + 70 × 15 = 3,150，之后改得每日 30。
        Notable day70 = GROWTH.settle(founded, profile, 70);
        assertEquals(4_200, day70.getFormsOrThrow(LIFT));
        assertEquals(3_150, day70.getFormsOrThrow(THRUST));
        Notable day71 = GROWTH.settle(founded, profile, 71);
        assertEquals(3_180, day71.getFormsOrThrow(THRUST));
    }

    @Test
    public void studyCompletesAfterTheInsightCostAndTheNewFormStartsAtZero() {
        NotableProfile profile = swordsman();
        Notable founded = GROWTH.found(profile, 0);

        // 300 领悟点，每日 30：第 9 日还没学成，第 10 日学成。
        Notable day9 = GROWTH.settle(founded, profile, 9);
        assertFalse(day9.containsForms(SWEEP));
        assertEquals(270, day9.getInsight());
        Notable day10 = GROWTH.settle(founded, profile, 10);
        assertEquals(0, day10.getFormsOrThrow(SWEEP));
        assertEquals("", day10.getStudying());
        assertEquals(0, day10.getInsight());
        assertEquals(2, day10.getRenown());
        // 学成以后它是「其余已学的式」，每日 15：第 30 日到 300 升二级。
        Notable day30 = GROWTH.settle(founded, profile, 30);
        assertEquals(300, day30.getFormsOrThrow(SWEEP));
        assertTrue(day30.getEventsList().stream().anyMatch(event -> event.getKind() == Event.Kind.LEVEL_UP
                && event.getSubject().equals(SWEEP) && event.getDay() == 30 && event.getValue() == 2));
    }

    @Test
    public void aNoviceWithNoFormsStudiesFromTheStart() {
        var profile = new NotableProfile("boxer", NotableProfile.STEADY, Temperament.GRUDGING, Map.of(),
                List.of(THRUST, LIFT));
        Notable founded = GROWTH.found(profile, 0);
        assertEquals(THRUST, founded.getStudying());

        // 勤度 20：15 日学成第一式。第二式要等第一式到四级（2,100，每日 20，105 日）才开始学。
        Notable day15 = GROWTH.settle(founded, profile, 15);
        assertEquals(0, day15.getFormsOrThrow(THRUST));
        assertEquals("", day15.getStudying());
        assertEquals("", GROWTH.settle(founded, profile, 119).getStudying());
        assertEquals(LIFT, GROWTH.settle(founded, profile, 120).getStudying());
    }

    @Test
    public void victoryEndsTheSpurAndSlowsGrowthForTenDays() {
        NotableProfile profile = swordsman();
        Notable beaten = GROWTH.defeated(GROWTH.found(profile, 0), profile, PLAYER, 0);
        Notable day10 = GROWTH.settle(beaten, profile, 10);
        Notable won = GROWTH.prevailed(day10, OTHER, 10);

        // 第 3 至 10 日知耻 8 日得 480；胜后得意 10 日每日 15，再往后常态每日 30。
        assertEquals(2_580, day10.getFormsOrThrow(LIFT));
        assertEquals(2_730, GROWTH.settle(won, profile, 20).getFormsOrThrow(LIFT));
        assertEquals(2_760, GROWTH.settle(won, profile, 21).getFormsOrThrow(LIFT));
        assertEquals(1, won.getRelationsOrThrow(OTHER).getPlayerLosses());
        assertEquals(0, won.getRelationsOrThrow(OTHER).getFavor());
        // 败 −1，学成 +2（第 3 至 10 日知耻攒 480 领悟点，第 7 日学成），胜 +2。
        assertEquals(3, won.getRenown());
    }

    @Test
    public void grudgingNotablesLoseFavorAndFavorIsBounded() {
        var profile = new NotableProfile("clerk", NotableProfile.LAX, Temperament.GRUDGING, Map.of(), List.of());
        Notable state = GROWTH.found(profile, 0);
        for (int bout = 0; bout < 30; bout++) {
            state = GROWTH.defeated(state, profile, PLAYER, 0);
        }

        assertEquals(-100, state.getRelationsOrThrow(PLAYER).getFavor());
        assertEquals(30, state.getRelationsOrThrow(PLAYER).getPlayerWins());
    }

    @Test
    public void moodTurnsOnTheDayOfTheEventAndFollowsTheDeadlines() {
        // 建档当天是常态。第 5 日败：当天起养伤到第 7 日，第 8 至 37 日知耻，第 38 日回常态。
        NotableProfile profile = swordsman();
        Notable founded = GROWTH.found(profile, 5);
        Notable beaten = GROWTH.defeated(founded, profile, PLAYER, 5);

        assertEquals(NotableMood.NORMAL, GROWTH.mood(founded, 5));
        assertEquals(NotableMood.RESTING, GROWTH.mood(beaten, 5));
        assertEquals(NotableMood.RESTING, GROWTH.mood(beaten, 7));
        assertEquals(NotableMood.SPURRED, GROWTH.mood(beaten, 8));
        assertEquals(NotableMood.SPURRED, GROWTH.mood(beaten, 37));
        assertEquals(NotableMood.NORMAL, GROWTH.mood(beaten, 38));

        // 第 20 日（知耻中）胜了另一名玩家：当天起得意到第 30 日，知耻就此了结，第 31 日回常态。
        Notable won = GROWTH.prevailed(GROWTH.settle(beaten, profile, 20), OTHER, 20);
        assertEquals(NotableMood.CONTENT, GROWTH.mood(won, 20));
        assertEquals(NotableMood.CONTENT, GROWTH.mood(won, 30));
        assertEquals(NotableMood.NORMAL, GROWTH.mood(won, 31));
    }

    @Test
    public void aRestHasAnEndHoweverOftenHeIsBroughtDown() {
        // 第 5 日败：养伤到第 7 日。养伤期间（第 6 日）又被打死：照样记仇，截止日不往后延。
        NotableProfile profile = swordsman();
        Notable beaten = GROWTH.defeated(GROWTH.found(profile, 5), profile, PLAYER, 5);
        assertEquals(3, GROWTH.restingLeft(beaten, 5));
        assertEquals(1, GROWTH.restingLeft(beaten, 7));
        assertEquals(0, GROWTH.restingLeft(beaten, 8));
        Notable again = GROWTH.slain(GROWTH.settle(beaten, profile, 6), OTHER, 6);
        assertTrue("养伤期间被打死没有记仇", again.getRelationsOrThrow(OTHER).getGrudge());
        assertEquals("养伤期间再出事把养伤往后延了", 2, GROWTH.restingLeft(again, 6));
        assertEquals(NotableMood.RESTING, GROWTH.mood(again, 7));
        assertEquals(NotableMood.SPURRED, GROWTH.mood(again, 8));

        // 伤好后的头一日（第 8 日）再败：不再养伤，直接知耻，这一天和往后都接得了比试。
        Notable spared = GROWTH.defeated(GROWTH.settle(again, profile, 8), profile, OTHER, 8);
        assertEquals(1, spared.getRelationsOrThrow(OTHER).getPlayerWins());
        assertEquals("伤好后的头一日再败又养上了", 0, GROWTH.restingLeft(spared, 8));
        assertEquals(NotableMood.SPURRED, GROWTH.mood(spared, 8));
        assertEquals(NotableMood.SPURRED, GROWTH.mood(spared, 38));
        assertEquals(NotableMood.NORMAL, GROWTH.mood(spared, 39));

        // 过了这一日（第 9 日）再败：重新养伤，到第 11 日。
        Notable rested = GROWTH.defeated(GROWTH.settle(spared, profile, 9), profile, PLAYER, 9);
        assertEquals(3, GROWTH.restingLeft(rested, 9));
        assertEquals(NotableMood.RESTING, GROWTH.mood(rested, 11));
        assertEquals(NotableMood.SPURRED, GROWTH.mood(rested, 12));
    }

    @Test
    public void healingEndsTheRestAtOnceAndLeavesNoGap() {
        // 第 5 日败、当天治好：当天就不在养伤，知耻照旧；当天再败照常养（不留「伤刚好不再养」的那几日）。
        NotableProfile profile = swordsman();
        Notable beaten = GROWTH.defeated(GROWTH.found(profile, 5), profile, PLAYER, 5);
        Notable healed = GROWTH.healed(beaten, 5);
        assertEquals(0, GROWTH.restingLeft(healed, 5));
        assertEquals(NotableMood.SPURRED, GROWTH.mood(healed, 5));
        assertEquals(beaten.getRelationsMap(), healed.getRelationsMap());
        assertEquals(beaten.getEventsList(), healed.getEventsList());
        assertEquals(3, GROWTH.restingLeft(GROWTH.defeated(healed, profile, OTHER, 5), 5));
        // 没在养伤的人治一下，什么都不变。
        Notable founded = GROWTH.found(profile, 5);
        assertEquals(founded, GROWTH.healed(founded, 5));
    }

    @Test
    public void theGapAfterARestIsConfigured() {
        // 伤好以后 3 日内不再养伤：第 0 日败，养到第 2 日；第 3、4、5 日再出事都不养，第 6 日才又养。
        var wide = new NotableGrowth(NotableSettings.parse(defaultsText().replace("rest_gap_days = 1",
                "rest_gap_days = 3")), SCALE);
        NotableProfile profile = swordsman();
        Notable state = wide.defeated(wide.found(profile, 0), profile, PLAYER, 0);
        for (long day = 3; day <= 5; day++) {
            state = wide.slain(wide.settle(state, profile, day), PLAYER, day);
            assertEquals("第 " + day + " 日还在不养伤的几日里", 0, wide.restingLeft(state, day));
        }
        state = wide.slain(wide.settle(state, profile, 6), PLAYER, 6);
        assertEquals(3, wide.restingLeft(state, 6));
    }

    @Test
    public void beingSlainMarksAGrudgeAndRestsThenSpursLikeADefeat() {
        NotableProfile profile = swordsman();
        Notable founded = GROWTH.found(profile, 0);
        Notable slain = GROWTH.slain(founded, PLAYER, 0);
        Relation relation = slain.getRelationsOrThrow(PLAYER);

        assertTrue("打死他的玩家没有记成结仇", relation.getGrudge());
        assertEquals(-40, relation.getFavor());
        assertEquals("打死不算一场比试，不记胜场", 0, relation.getPlayerWins());
        assertEquals("打死不动名声", 0, slain.getRenown());
        assertEquals(Event.Kind.SLAIN, slain.getEvents(0).getKind());
        assertEquals(PLAYER, slain.getEvents(0).getSubject());
        // 心境和败给玩家一样：主练式知耻期末（第 32 日）到 3,900，第 42 日升到五级。
        assertEquals(GROWTH.settle(GROWTH.defeated(founded, profile, PLAYER, 0), profile, 42).getFormsMap(),
                GROWTH.settle(slain, profile, 42).getFormsMap());
        assertEquals(3_900, GROWTH.settle(slain, profile, 32).getFormsOrThrow(LIFT));
        assertEquals(4_200, GROWTH.settle(slain, profile, 42).getFormsOrThrow(LIFT));

        // 以后结交，好感涨回来，仇还在。
        Notable mended = GROWTH.befriended(GROWTH.befriended(slain, PLAYER, 100, 1), PLAYER, 100, 1);
        assertEquals(100, mended.getRelationsOrThrow(PLAYER).getFavor());
        assertTrue("结交把结过的仇撤掉了", mended.getRelationsOrThrow(PLAYER).getGrudge());
    }

    @Test
    public void disruptionOnlyLowersThatPlayersFavor() {
        NotableProfile profile = swordsman();
        Notable founded = GROWTH.found(profile, 0);
        Notable disrupted = GROWTH.disrupted(founded, PLAYER, 0);

        assertEquals(-20, disrupted.getRelationsOrThrow(PLAYER).getFavor());
        assertFalse(disrupted.getRelationsOrThrow(PLAYER).getGrudge());
        assertEquals(NotableMood.NORMAL, GROWTH.mood(disrupted, 0));
        assertEquals(0, disrupted.getRenown());
        assertEquals(Event.Kind.DISRUPTED, disrupted.getEvents(0).getKind());
        assertEquals("搅场不改成长", GROWTH.settle(founded, profile, 30).getFormsMap(),
                GROWTH.settle(disrupted, profile, 30).getFormsMap());
        // 搅六回就到底了。
        Notable state = disrupted;
        for (int time = 0; time < 5; time++) {
            state = GROWTH.disrupted(state, PLAYER, 0);
        }
        assertEquals(-100, state.getRelationsOrThrow(PLAYER).getFavor());
    }

    @Test
    public void befriendingAddsTheGivenFavorAndEachPlayerKeepsTheirOwnAccount() {
        NotableProfile profile = swordsman();
        Notable state = GROWTH.found(profile, 0);
        state = GROWTH.befriended(state, PLAYER, 10, 3);
        state = GROWTH.befriended(state, PLAYER, 5, 3);
        state = GROWTH.disrupted(state, OTHER, 3);
        state = GROWTH.defeated(state, profile, OTHER, 3);

        assertEquals(15, state.getRelationsOrThrow(PLAYER).getFavor());
        assertEquals(0, state.getRelationsOrThrow(PLAYER).getPlayerWins());
        // 另一名玩家：搅场 −20，胜了服气的人 +5。
        assertEquals(-15, state.getRelationsOrThrow(OTHER).getFavor());
        assertEquals(1, state.getRelationsOrThrow(OTHER).getPlayerWins());
        Event befriended = state.getEvents(0);
        assertEquals(Event.Kind.BEFRIENDED, befriended.getKind());
        assertEquals(10, befriended.getValue());
        assertEquals(3, befriended.getDay());
        Notable founded = GROWTH.found(profile, 0);
        assertThrows(IllegalArgumentException.class, () -> GROWTH.befriended(founded, PLAYER, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> GROWTH.befriended(founded, PLAYER, 101, 0));
    }

    @Test
    public void gradeCountsLevelsGainedSinceTheProfileAndLimbGrowthSteps() {
        // 勤度 30、两式四级起、待学一式。建档当天成长等级是 0。
        NotableProfile profile = swordsman();
        Notable founded = GROWTH.found(profile, 0);
        assertEquals(0, GROWTH.grade(founded, profile));

        // 第 10 日：领悟点攒到 300，学成第三式（一级，算 1）；训练成长 300 万分点，不到一步。
        Notable day10 = GROWTH.settle(founded, profile, 10);
        assertTrue(day10.containsForms(SWEEP));
        assertEquals(300, day10.getArmGrowth());
        assertEquals(1, GROWTH.grade(day10, profile));

        // 第 42 日：训练成长 1,260 过了第一步（+1）；后学的式得半份，32 日 480 经验到二级（+1）。
        Notable day42 = GROWTH.settle(founded, profile, 42);
        assertEquals(1_260, day42.getArmGrowth());
        assertEquals(480, day42.getFormsOrThrow(SWEEP));
        assertEquals(3, GROWTH.grade(day42, profile));

        // 第 70 日：主练式 2,100 + 70 × 30 = 4,200 升五级（+1）；训练成长 2,100 还是一步；后学的式 900 到三级（+1）。
        Notable day70 = GROWTH.settle(founded, profile, 70);
        assertEquals(4_200, day70.getFormsOrThrow(LIFT));
        assertEquals(900, day70.getFormsOrThrow(SWEEP));
        assertEquals(5, GROWTH.grade(day70, profile));

        // 只增不减：往后每一日都不比前一日低。
        int previous = 0;
        for (long day = 0; day <= 400; day++) {
            int grade = GROWTH.grade(GROWTH.settle(founded, profile, day), profile);
            assertTrue("第 " + day + " 日成长等级降了", grade >= previous);
            previous = grade;
        }
    }

    @Test
    public void moodsConfiguredToZeroDaysAreSkipped() {
        // 养伤 0 日：败的当天直接知耻；知耻也 0 日：当天就是常态。
        String text = defaultsText();
        NotableProfile profile = swordsman();
        var noRest = new NotableGrowth(NotableSettings.parse(text.replace("rest_days = 2", "rest_days = 0")), SCALE);
        Notable beaten = noRest.defeated(noRest.found(profile, 4), profile, PLAYER, 4);
        assertEquals(NotableMood.SPURRED, noRest.mood(beaten, 4));
        assertEquals(NotableMood.SPURRED, noRest.mood(beaten, 34));
        assertEquals(NotableMood.NORMAL, noRest.mood(beaten, 35));
        var neither = new NotableGrowth(NotableSettings.parse(text.replace("rest_days = 2", "rest_days = 0")
                .replace("spur_days = 30", "spur_days = 0")), SCALE);
        assertEquals(NotableMood.NORMAL, neither.mood(neither.defeated(neither.found(profile, 4), profile, PLAYER, 4), 4));
    }

    private static String defaultsText() {
        try (var input = NotableSettings.class.getResourceAsStream(NotableSettings.DEFAULT_RESOURCE)) {
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    public void growthAndFormsStopAtTheirCaps() {
        NotableProfile profile = swordsman();
        Notable old = GROWTH.settle(GROWTH.found(profile, 0), profile, 5_000);

        assertEquals(4_200, old.getFormsOrThrow(LIFT));
        assertEquals(4_200, old.getFormsOrThrow(THRUST));
        assertEquals(4_200, old.getFormsOrThrow(SWEEP));
        assertEquals(5_000, old.getArmGrowth());
        assertEquals(5_000, old.getLegGrowth());
        assertSame("已经结到的日子再结一次原样返回", old, GROWTH.settle(old, profile, 5_000));
    }

    @Test
    public void practiceReadBackFromTheBodyOnlyRaisesKnownForms() {
        // 身体上直刺练到 4,300（过了满级门槛）、回撩比账本低、还多一式账本里没有的：只有直刺升，封在 4,200。
        NotableProfile profile = swordsman();
        Notable founded = GROWTH.found(profile, 0);
        Notable practiced = GROWTH.practiced(founded, Map.of(THRUST, 4_300L, LIFT, 900L, "test:other", 4_200L), 7);

        assertEquals(4_200, practiced.getFormsOrThrow(THRUST));
        assertEquals(2_100, practiced.getFormsOrThrow(LIFT));
        assertFalse("账本里没有的式不该读进来", practiced.containsForms("test:other"));
        assertEquals("四级到五级升了一级，名望加一", 1, practiced.getRenown());
        Event risen = practiced.getEvents(practiced.getEventsCount() - 1);
        assertEquals(Event.Kind.LEVEL_UP, risen.getKind());
        assertEquals(THRUST, risen.getSubject());
        assertEquals(5, risen.getValue());
        assertEquals(7, risen.getDay());
        assertEquals(Map.of(LIFT, 4, THRUST, 5), GROWTH.levels(practiced));
        assertSame("身体没有更高的式时原样返回", practiced, GROWTH.practiced(practiced, Map.of(THRUST, 4_200L), 8));
    }

    @Test
    public void practiceWithinTheSameLevelRaisesExperienceWithoutAnEvent() {
        Notable founded = GROWTH.found(swordsman(), 0);
        Notable practiced = GROWTH.practiced(founded, Map.of(LIFT, 2_500L), 3);

        assertEquals(2_500, practiced.getFormsOrThrow(LIFT));
        assertEquals(founded.getEventsCount(), practiced.getEventsCount());
        assertEquals(0, practiced.getRenown());
    }

    @Test
    public void ledgerReadBackKeepsTheSameObjectWhenNothingRose() {
        NotableProfile profile = swordsman();
        Ledger ledger = NotableLedgers.settle(NotableLedgers.empty(), GROWTH, profile, 0);

        assertSame(ledger, NotableLedgers.practiced(ledger, GROWTH, profile.key(), Map.of(THRUST, 100L), 0));
        assertSame("账本里没有这位人物", ledger, NotableLedgers.practiced(ledger, GROWTH, "nobody", Map.of(), 0));
        Ledger raised = NotableLedgers.practiced(ledger, GROWTH, profile.key(), Map.of(THRUST, 3_000L), 0);
        assertEquals(3_000, raised.getNotablesOrThrow(profile.key()).getFormsOrThrow(THRUST));
    }

    @Test
    public void startingLevelsOffTheScaleAreRefusedByName() {
        // 等级表是一到五级：零级和六级的起点都拒绝，报错里有人物键和式；合规的档案放行。
        GROWTH.check(swordsman());
        for (int level : new int[] {0, 6}) {
            var profile = new NotableProfile("stranger", NotableProfile.STEADY, Temperament.YIELDING,
                    Map.of(THRUST, level), List.of());
            try {
                GROWTH.check(profile);
                fail("起点等级 " + level + " 没有被拒绝");
            } catch (IllegalArgumentException refused) {
                assertTrue(refused.getMessage(), refused.getMessage().contains("stranger"));
                assertTrue(refused.getMessage(), refused.getMessage().contains(THRUST));
            }
        }
    }

    @Test
    public void eventsKeepOnlyTheNewest() {
        var profile = new NotableProfile("clerk", NotableProfile.LAX, Temperament.YIELDING, Map.of(), List.of());
        Notable state = GROWTH.found(profile, 0);
        for (int day = 1; day <= 100; day++) {
            state = GROWTH.prevailed(state, PLAYER, day);
        }

        assertEquals(64, state.getEventsCount());
        assertEquals(37, state.getEvents(0).getDay());
        assertEquals(100, state.getEvents(63).getDay());
    }

    @Test
    public void oneLongSettlementEqualsSettlingDayByDay() {
        // 随机的档案和胜负日程（种子写死）：一次跳到底、逐日结、不规则地分几次结，三种走法的账本逐字节相同。
        Random random = new Random(20261203);
        for (int round = 0; round < 200; round++) {
            NotableProfile profile = randomProfile(random, "n" + round);
            List<long[]> bouts = randomBouts(random);
            long horizon = 400;
            byte[] leap = NotableLedgers.encode(play(profile, bouts, horizon, horizon));
            byte[] daily = NotableLedgers.encode(play(profile, bouts, horizon, 1));
            byte[] uneven = NotableLedgers.encode(play(profile, bouts, horizon, 7));
            assertArrayEquals("第 " + round + " 组：一次跳到底和逐日结不一样", daily, leap);
            assertArrayEquals("第 " + round + " 组：七日一结和逐日结不一样", daily, uneven);
        }
    }

    private static NotableProfile randomProfile(Random random, String key) {
        List<String> pool = List.of("f:a", "f:b", "f:c", "f:d", "f:e", "f:f");
        var starting = new LinkedHashMap<String, Integer>();
        int known = random.nextInt(4);
        for (int index = 0; index < known; index++) {
            starting.put(pool.get(index), 1 + random.nextInt(5));
        }
        List<String> syllabus = pool.subList(known, known + random.nextInt(3));
        int diligence = 1 + random.nextInt(45);
        Temperament temperament = Temperament.values()[random.nextInt(2)];
        return new NotableProfile(key, diligence, temperament, starting, syllabus);
    }

    private static List<long[]> randomBouts(Random random) {
        // 每项：哪一日、是不是败给玩家。按日子升序。
        var bouts = new ArrayList<long[]>();
        long day = 0;
        int count = random.nextInt(6);
        for (int index = 0; index < count; index++) {
            day += 1 + random.nextInt(60);
            bouts.add(new long[] {day, random.nextInt(2)});
        }
        return bouts;
    }

    private static Ledger play(NotableProfile profile, List<long[]> bouts, long horizon, long stride) {
        // 每隔 stride 日结一次；有胜负的那一日先结到当天再记胜负。
        Ledger ledger = NotableLedgers.settle(NotableLedgers.empty(), GROWTH, profile, 0);
        for (long day = 1; day <= horizon; day++) {
            long today = day;
            boolean bout = bouts.stream().anyMatch(entry -> entry[0] == today);
            if (!bout && day % stride != 0 && day != horizon) {
                continue;
            }
            ledger = NotableLedgers.settle(ledger, GROWTH, profile, day);
            for (long[] entry : bouts) {
                if (entry[0] == day) {
                    ledger = fought(ledger, profile, entry[1] == 1, day);
                }
            }
        }
        return ledger;
    }

    private static Ledger fought(Ledger ledger, NotableProfile profile, boolean beaten, long day) {
        Notable before = ledger.getNotablesOrThrow(profile.key());
        if (beaten) {
            return ledger.toBuilder().putNotables(profile.key(), GROWTH.defeated(before, profile, PLAYER, day)).build();
        }
        return ledger.toBuilder().putNotables(profile.key(), GROWTH.prevailed(before, PLAYER, day)).build();
    }

    @Test
    public void replayingTheSameScheduleGivesIdenticalBytes() {
        NotableProfile profile = swordsman();
        List<long[]> bouts = List.of(new long[] {3, 1}, new long[] {40, 0}, new long[] {41, 1});

        byte[] first = NotableLedgers.encode(play(profile, bouts, 365, 1));
        byte[] second = NotableLedgers.encode(play(profile, bouts, 365, 1));

        assertArrayEquals(first, second);
        assertEquals(NotableLedgers.decode(first), play(profile, bouts, 365, 1));
    }

    @Test
    public void unknownNotablesSurviveARoundTripUntouched() {
        NotableProfile profile = swordsman();
        Ledger ledger = NotableLedgers.settle(NotableLedgers.empty(), GROWTH, profile, 0);
        Notable stranger = Notable.newBuilder().setFoundedDay(7).setRenown(9).build();
        Ledger withStranger = ledger.toBuilder().putNotables("unloaded_addon:someone", stranger).build();

        Ledger later = NotableLedgers.settle(withStranger, GROWTH, profile, 100);
        Ledger read = NotableLedgers.decode(NotableLedgers.encode(later));

        assertEquals(stranger, read.getNotablesOrThrow("unloaded_addon:someone"));
        assertSame("结到同一天不改账本对象", later, NotableLedgers.settle(later, GROWTH, profile, 100));
    }

    @Test
    public void aThousandNotablesSettleAYearWithinBudget() {
        // 实测关：1,000 人各从建档跳 365 日，中间各败一次。量本线程的 CPU 时间，取预热以后最快的一轮：
        // 量的是结算本身，不是即时编译，也不是同机别的进程抢走的时间。
        var profiles = new ArrayList<NotableProfile>();
        Random random = new Random(7);
        for (int index = 0; index < PERF_PEOPLE; index++) {
            profiles.add(randomProfile(random, "p" + index));
        }
        ThreadMXBean clock = ManagementFactory.getThreadMXBean();
        long best = Long.MAX_VALUE;
        for (int round = 0; round < PERF_ROUNDS; round++) {
            var beaten = new ArrayList<Notable>();
            for (NotableProfile profile : profiles) {
                beaten.add(GROWTH.defeated(GROWTH.found(profile, 0), profile, PLAYER, 0));
            }
            long started = clock.getCurrentThreadCpuTime();
            for (int index = 0; index < PERF_PEOPLE; index++) {
                GROWTH.settle(beaten.get(index), profiles.get(index), PERF_DAYS);
            }
            best = Math.min(best, clock.getCurrentThreadCpuTime() - started);
        }
        long micros = best / 1_000;
        System.out.println("NOTABLES_PERF people=" + PERF_PEOPLE + " days=" + PERF_DAYS + " cpu_micros=" + micros);
        assertTrue("1,000 人跳 365 日用了 " + micros + " 微秒 CPU，超过 50 毫秒的预算", micros < PERF_BUDGET_MICROS);
    }
}
