package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Event;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Relation;
import dev.kizuna.meridian.notables.server.NotableMood;
import dev.kizuna.meridian.notables.server.NotableProfile;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;

/**
 * 内容附属上报的事怎么进账本：败了先养伤再知耻、成长跟着变快；每名玩家各记各的账，打死他的人记成结仇；
 * 近况只取最近若干日；没登记过的人物键一律不记。
 *
 * <p>世界日是整个服务器共用的，会拨日子的用例各占一个批次环境；断言都从用例开始那一刻的读数起算。</p>
 */
public final class NotableEventsGameTest {
    private static final int TIMEOUT = 100;
    private static final String MOOD = "meridian_notables_test:events_mood";
    private static final String ACCOUNTS = "meridian_notables_test:events_accounts";
    private static final String RECENT = "meridian_notables_test:events_recent";
    private static final UUID FIRST = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID SECOND = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID STRANGER = UUID.fromString("00000000-0000-0000-0000-0000000000a3");
    private static final String NOBODY = "meridian_notables_test:nobody";

    @GameTest(maxTicks = TIMEOUT, environment = MOOD)
    public void aReportedDefeatRestsThenSpursAndTheFormRisesOnDayFortyTwo(GameTestHelper context) {
        // 勤度 30、劈四级（2,100）起。败的当天进养伤；第 3 日转知耻；知耻期末（第 32 日）劈到 3,900；
        // 第 41 日 4,170 还是四级，第 42 日 4,200 升五级。没败的话 42 日只到 3,360。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("humbled", 4);
        Notables.register(profile);
        String key = profile.key();
        context.assertTrue(Notables.mood(server, key).orElseThrow() == NotableMood.NORMAL, "建档当天不是常态");
        context.assertTrue(Notables.grade(server, key).orElseThrow() == 0, "建档当天成长等级不是 0");
        context.assertTrue(Notables.defeated(server, key, FIRST), "败没有记上");
        context.assertTrue(Notables.mood(server, key).orElseThrow() == NotableMood.RESTING, "败的当天没有进养伤");
        Relation relation = Notables.relation(server, key, FIRST).orElseThrow();
        context.assertTrue(relation.getPlayerWins() == 1 && relation.getFavor() == 5,
                "胜场或好感不对：" + relation.getPlayerWins() + "，" + relation.getFavor());
        NotableLedger ledger = NotableLedger.get(server);
        ledger.advance(2);
        context.assertTrue(Notables.mood(server, key).orElseThrow() == NotableMood.RESTING, "第 2 日不在养伤");
        context.assertTrue(cleave(server, key) == 2_100, "养伤的两日长了经验：" + cleave(server, key));
        ledger.advance(1);
        context.assertTrue(Notables.mood(server, key).orElseThrow() == NotableMood.SPURRED, "第 3 日没有转知耻");
        ledger.advance(29);
        context.assertTrue(cleave(server, key) == 3_900, "知耻期末劈应当 3,900，实际 " + cleave(server, key));
        ledger.advance(1);
        context.assertTrue(Notables.mood(server, key).orElseThrow() == NotableMood.NORMAL, "第 33 日没有回常态");
        ledger.advance(8);
        context.assertTrue(cleave(server, key) == 4_170, "第 41 日劈应当 4,170，实际 " + cleave(server, key));
        ledger.advance(1);
        context.assertTrue(cleave(server, key) == 4_200, "第 42 日劈应当 4,200，实际 " + cleave(server, key));
        List<Event> today = Notables.recent(server, key, 1);
        context.assertTrue(today.stream().anyMatch(event -> event.getKind() == Event.Kind.LEVEL_UP
                && event.getSubject().equals(NotableTestProfiles.CLEAVE) && event.getValue() == 5),
                "第 42 日没有记升五级：" + today);
        context.succeed();
    }

    private static long cleave(MinecraftServer server, String key) {
        return Notables.view(server, key).orElseThrow().getFormsOrThrow(NotableTestProfiles.CLEAVE);
    }

    @GameTest(maxTicks = TIMEOUT, environment = ACCOUNTS)
    public void eachPlayerKeepsTheirOwnAccountAndASlayerIsRemembered(GameTestHelper context) {
        // 甲结交两回（10、5），乙搅了场又把他打死。两人的账各记各的；乙结仇，以后结交涨回好感仇也还在。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("accounts", 3);
        Notables.register(profile);
        String key = profile.key();
        context.assertTrue(Notables.befriended(server, key, FIRST, 10) && Notables.befriended(server, key, FIRST, 5),
                "结交没有记上");
        context.assertTrue(Notables.disrupted(server, key, SECOND) && Notables.slain(server, key, SECOND),
                "搅场或打死没有记上");
        Relation first = Notables.relation(server, key, FIRST).orElseThrow();
        Relation second = Notables.relation(server, key, SECOND).orElseThrow();
        context.assertTrue(first.getFavor() == 15 && !first.getGrudge(), "甲的账不对：" + first);
        context.assertTrue(second.getFavor() == -60 && second.getGrudge(), "乙的账不对：" + second);
        context.assertTrue(second.getPlayerWins() == 0, "打死被记成了胜场");
        context.assertTrue(Notables.relation(server, key, STRANGER).orElseThrow().equals(Relation.getDefaultInstance()),
                "没打过交道的人不是全零的一条");
        context.assertTrue(Notables.mood(server, key).orElseThrow() == NotableMood.RESTING, "被打死的当天没有进养伤");
        context.assertTrue(Notables.befriended(server, key, SECOND, 100), "结交没有记上");
        Relation mended = Notables.relation(server, key, SECOND).orElseThrow();
        context.assertTrue(mended.getFavor() == 40 && mended.getGrudge(), "好感涨回来以后仇没了：" + mended);
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = RECENT)
    public void recentCoversOnlyTheGivenDaysAndUnknownKeysRecordNothing(GameTestHelper context) {
        // 今天被搅场，过 5 日再结交：近 3 日只有结交，近 10 日两件都在、旧的在前。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("recent", 1);
        Notables.register(profile);
        String key = profile.key();
        Notables.disrupted(server, key, FIRST);
        NotableLedger.get(server).advance(5);
        Notables.befriended(server, key, FIRST, 8);
        List<Event.Kind> near = Notables.recent(server, key, 3).stream().map(Event::getKind).toList();
        List<Event.Kind> far = Notables.recent(server, key, 10).stream().map(Event::getKind).toList();
        context.assertTrue(near.equals(List.of(Event.Kind.BEFRIENDED)), "近 3 日的事不对：" + near);
        context.assertTrue(far.equals(List.of(Event.Kind.DISRUPTED, Event.Kind.BEFRIENDED)), "近 10 日的事不对：" + far);
        // 没登记过的人物键：五种事都不记，查询都是空。
        context.assertTrue(!Notables.defeated(server, NOBODY, FIRST) && !Notables.prevailed(server, NOBODY, FIRST)
                && !Notables.disrupted(server, NOBODY, FIRST) && !Notables.slain(server, NOBODY, FIRST)
                && !Notables.befriended(server, NOBODY, FIRST, 5), "没登记过的人物键记上了事");
        context.assertTrue(Notables.mood(server, NOBODY).isEmpty() && Notables.relation(server, NOBODY, FIRST).isEmpty()
                && Notables.grade(server, NOBODY).isEmpty() && Notables.recent(server, NOBODY, 30).isEmpty(),
                "没登记过的人物键查出了东西");
        context.assertTrue(NotableLedger.get(server).recorded(NOBODY).isEmpty(), "没登记过的人物键进了账本");
        context.succeed();
    }
}
