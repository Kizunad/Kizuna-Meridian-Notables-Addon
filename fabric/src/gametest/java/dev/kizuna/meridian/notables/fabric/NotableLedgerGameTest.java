package dev.kizuna.meridian.notables.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Ledger;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.server.NotableLedgers;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;

/**
 * 世界账本整条链：换日以后自己结算、每 tick 结算有上限、世界过了许多日才登记的人不补算、存档编解码、
 * 读不出来的账本原样封存不被空账本覆盖、调试指令。
 *
 * <p>账本和世界日是整个服务器共用的，会拨日子的用例各占一个批次环境，依次跑，互不打扰；
 * 断言都从用例开始那一刻的读数起算，不假定别的用例拨过几日。</p>
 */
public final class NotableLedgerGameTest {
    private static final int TIMEOUT = 200;
    private static final int WAIT_TICKS = 100;
    private static final String ROLLOVER = "meridian_notables_test:rollover";
    private static final String CROWD = "meridian_notables_test:crowd";
    private static final String LATECOMER = "meridian_notables_test:latecomer";
    private static final String COMMANDS = "meridian_notables_test:commands";
    private static final String DEBUG = "meridian debug notables ";
    private static final int PER_TICK = 16;
    private static final int ROLLOVER_DAYS = 10;
    private static final int LATE_DAYS = 50;
    private static final int COMMAND_DAYS = 3;

    @GameTest(maxTicks = TIMEOUT, environment = ROLLOVER)
    public void dayRolloverSettlesWithoutAnyoneAsking(GameTestHelper context) {
        // 行路人勤度 20、只有一式：拨 10 日以后不去查他，等每 tick 的结算自己把他结到今天，经验多 200。
        MinecraftServer server = context.getLevel().getServer();
        NotableLedger ledger = NotableLedger.get(server);
        Notable before = Notables.view(server, NotableTestProfiles.WALKER).orElseThrow();
        long target = Notables.today(server) + ROLLOVER_DAYS;
        ledger.advance(ROLLOVER_DAYS);
        await(context, () -> settledDay(ledger, NotableTestProfiles.WALKER) == target, "换日以后没有自己结算", () -> {
            Notable after = ledger.recorded(NotableTestProfiles.WALKER).orElseThrow();
            long gained = after.getFormsOrThrow(NotableTestProfiles.PALM)
                    - before.getFormsOrThrow(NotableTestProfiles.PALM);
            context.assertTrue(gained == 200, "10 日该得 200 经验，实得 " + gained);
            context.assertTrue(after.getArmGrowth() - before.getArmGrowth() == 200, "训练成长没有跟着涨");
            context.assertTrue(after.getFoundedDay() == before.getFoundedDay(), "建档日变了");
            context.succeed();
        });
    }

    @GameTest(maxTicks = TIMEOUT, environment = CROWD)
    public void settlingIsCappedPerTick(GameTestHelper context) {
        // 拨 1 日：拨的那一刻一位都不结；之后每个 tick 新结的不超过 16 位，直到登记在册的全部结完。
        MinecraftServer server = context.getLevel().getServer();
        NotableLedger ledger = NotableLedger.get(server);
        int total = Notables.keys().size();
        context.assertTrue(total > NotableTestProfiles.CROWD, "测试人群没有登记上：" + total);
        ledger.advance(1);
        long today = Notables.today(server);
        context.assertTrue(settledCount(ledger, today) == 0, "拨日子的那一刻就结算了");
        context.runAfterDelay(1, () -> watchCrowd(context, ledger, today, 0, 1));
    }

    private static void watchCrowd(GameTestHelper context, NotableLedger ledger, long today, int previous,
                                   int ticks) {
        int settled = settledCount(ledger, today);
        int fresh = settled - previous;
        context.assertTrue(fresh > 0 && fresh <= PER_TICK, "第 " + ticks + " 个 tick 结了 " + fresh + " 位");
        int total = Notables.keys().size();
        if (settled < total) {
            context.runAfterDelay(1, () -> watchCrowd(context, ledger, today, settled, ticks + 1));
            return;
        }
        int fewest = Math.ceilDiv(total, PER_TICK);
        context.assertTrue(ticks == fewest, total + " 位应当正好用 " + fewest + " 个 tick，实际 " + ticks);
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = LATECOMER)
    public void aNotableFirstSeenLateIsFoundedThatDayWithoutBackFill(GameTestHelper context) {
        // 世界先过 50 日再登记这位人物：建档日就是今天，式停在档案的三级门槛 900，一日都不补算；往后照常长。
        MinecraftServer server = context.getLevel().getServer();
        NotableLedger ledger = NotableLedger.get(server);
        ledger.advance(LATE_DAYS);
        long today = Notables.today(server);
        context.assertTrue(today >= LATE_DAYS, "世界日没有拨过去：" + today);
        Notables.register(NotableTestProfiles.latecomer());
        context.assertTrue(ledger.recorded(NotableTestProfiles.LATECOMER).isEmpty(), "还没人查就建了档");
        Notable founded = Notables.view(server, NotableTestProfiles.LATECOMER).orElseThrow();
        context.assertTrue(founded.getFoundedDay() == today && founded.getSettledDay() == today,
                "建档日不是今天：" + founded.getFoundedDay());
        context.assertTrue(founded.getFormsOrThrow(NotableTestProfiles.BLADE) == 900,
                "建档时补算了以前的日子：" + founded.getFormsOrThrow(NotableTestProfiles.BLADE));
        context.assertTrue(founded.getArmGrowth() == 0 && founded.getEventsCount() == 0, "建档时已有成长或事件");
        ledger.advance(1);
        await(context, () -> settledDay(ledger, NotableTestProfiles.LATECOMER) == today + 1, "建档以后没有照常结算", () -> {
            long experience = ledger.recorded(NotableTestProfiles.LATECOMER).orElseThrow()
                    .getFormsOrThrow(NotableTestProfiles.BLADE);
            context.assertTrue(experience == 930, "勤度 30 的人一日该到 930，实际 " + experience);
            context.succeed();
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void ledgerSurvivesTheSaveCodec(GameTestHelper context) {
        // 照世界存档的编解码走一轮：每位人物的记录和调试偏移都原样读回。
        MinecraftServer server = context.getLevel().getServer();
        NotableLedger ledger = NotableLedger.get(server);
        Notable walker = Notables.view(server, NotableTestProfiles.WALKER).orElseThrow();
        Tag saved = NotableLedger.CODEC.encodeStart(NbtOps.INSTANCE, ledger).getOrThrow();
        NotableLedger read = NotableLedger.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
        context.assertTrue(read.recorded(NotableTestProfiles.WALKER).equals(Optional.of(walker)),
                "行路人的记录没有读回");
        for (String key : Notables.keys()) {
            context.assertTrue(read.recorded(key).equals(ledger.recorded(key)), "读回的记录不一样：" + key);
        }
        context.assertTrue(read.today(server) == ledger.today(server), "调试偏移没有读回");
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT)
    public void anUnreadableLedgerIsKeptByteForByteAndRefusesToRun(GameTestHelper context) {
        // 存档里的账本读不出来：一种是字节坏了，一种是版本比本模组新（新版本开过的世界拿回旧版本开）。
        // 都不能变成一份空账本：读进来是封存的，再存盘时写出的和读到的逐字节相同，谁来用都被拒绝、原因里指到存档文件。
        MinecraftServer server = context.getLevel().getServer();
        byte[] broken = {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF};
        Notable walker = Notables.view(server, NotableTestProfiles.WALKER).orElseThrow();
        byte[] newer = Ledger.newBuilder().setSchema(NotableLedgers.SCHEMA + 1).setDebugDayOffset(ROLLOVER_DAYS)
                .putNotables(NotableTestProfiles.WALKER, walker).build().toByteArray();
        for (byte[] bytes : List.of(broken, newer)) {
            CompoundTag saved = (CompoundTag) NotableLedger.CODEC.encodeStart(NbtOps.INSTANCE,
                    NotableLedger.get(server)).getOrThrow();
            saved.putByteArray("ledger", bytes);
            NotableLedger read = NotableLedger.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
            context.assertTrue(read.sealed(), "读不出来的账本没有封存");
            Tag written = NotableLedger.CODEC.encodeStart(NbtOps.INSTANCE, read).getOrThrow();
            context.assertTrue(written.equals(saved), "封存的账本再存盘时写出的和读到的不一样，原档会被改写");
            try {
                read.today(server);
            } catch (IllegalStateException refused) {
                context.assertTrue(String.valueOf(refused.getMessage()).contains("data/meridian_notables/ledger.dat"),
                        "拒绝的原因里没有指到存档文件：" + refused.getMessage());
                continue;
            }
            throw context.assertionException(Component.literal("封存的账本还能接着用"));
        }
        context.assertTrue(!NotableLedger.get(server).sealed(), "好好的账本被当成了封存的");
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = COMMANDS)
    public void debugCommandsShowAndAdvance(GameTestHelper context) {
        // 依次：没权限被拒、补全、advance 拨 3 日、show 把人结到今天、show 没登记的键失败。
        MinecraftServer server = context.getLevel().getServer();
        CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
        CommandSourceStack source = server.createCommandSourceStack();
        CommandSourceStack player = source.withPermission(PermissionSet.NO_PERMISSIONS);
        CommandSourceStack operator = source.withPermission(LevelBasedPermissionSet.GAMEMASTER);
        refused(context, dispatcher, DEBUG + "advance 1", player);
        context.assertTrue(suggestions(dispatcher, operator, DEBUG).containsAll(Set.of("show", "advance", "heal", "forget")),
                "调试指令的字面量没有补全");
        context.assertTrue(suggestions(dispatcher, operator, DEBUG + "show ").contains(NotableTestProfiles.WALKER),
                "show 后面没有补全人物键");
        long before = Notables.today(server);
        try {
            context.assertTrue(dispatcher.execute(DEBUG + "advance " + COMMAND_DAYS, operator) == 1, "advance 没成");
            context.assertTrue(Notables.today(server) == before + COMMAND_DAYS, "advance 没有拨动世界日");
            context.assertTrue(dispatcher.execute(DEBUG + "show " + NotableTestProfiles.WALKER, operator) == 1,
                    "show 没成");
            long settled = settledDay(NotableLedger.get(server), NotableTestProfiles.WALKER);
            context.assertTrue(settled == before + COMMAND_DAYS, "show 没有把人结到今天：" + settled);
            context.assertTrue(dispatcher.execute(DEBUG + "show nobody", operator) == 0, "show 没登记的键应当失败");
            // heal：败了一场正养着的人，治过以后今天就不在养伤；没登记的键失败。用人群里的一位，不碰别的用例看的人。
            String mended = NotableTestProfiles.CROWD_PREFIX + 0;
            context.assertTrue(Notables.defeated(server, mended, UUID.randomUUID()), "败场没记上");
            context.assertTrue(Notables.restingLeft(server, mended).orElse(0) > 0, "败了没进养伤");
            context.assertTrue(dispatcher.execute(DEBUG + "heal " + mended, operator) == 1, "heal 没成");
            context.assertTrue(Notables.restingLeft(server, mended).equals(Optional.of(0)), "heal 以后还在养伤");
            context.assertTrue(dispatcher.execute(DEBUG + "heal nobody", operator) == 0, "heal 没登记的键应当失败");
            // forget：记了一场败的人，清掉以后账本里没有他；再看时照档案从今天重新建档，败场、养伤、名声都不在了。
            String erased = NotableTestProfiles.CROWD_PREFIX + 1;
            context.assertTrue(Notables.defeated(server, erased, UUID.randomUUID()), "败场没记上");
            context.assertTrue(!Notables.recent(server, erased, COMMAND_DAYS).isEmpty(), "败场没进近事");
            context.assertTrue(dispatcher.execute(DEBUG + "forget " + erased, operator) == 1, "forget 没成");
            context.assertTrue(NotableLedger.get(server).recorded(erased).isEmpty(), "forget 以后账本里还有他");
            Notable founded = Notables.view(server, erased).orElseThrow();
            context.assertTrue(founded.getFoundedDay() == Notables.today(server), "重新建档不在今天："
                    + founded.getFoundedDay());
            context.assertTrue(founded.getRenown() == 0, "重新建档的名声没有从零起：" + founded.getRenown());
            context.assertTrue(Notables.recent(server, erased, COMMAND_DAYS).isEmpty(), "重新建档以后还带着旧事");
            context.assertTrue(Notables.restingLeft(server, erased).equals(Optional.of(0)), "重新建档以后还在养伤");
            context.assertTrue(dispatcher.execute(DEBUG + "forget " + erased, operator) == 1, "forget 刚建档的人没成");
            context.assertTrue(dispatcher.execute(DEBUG + "forget nobody", operator) == 0, "forget 没登记的键应当失败");
        } catch (CommandSyntaxException failure) {
            throw context.assertionException(Component.literal("调试指令解析失败：" + failure.getMessage()));
        }
        context.succeed();
    }

    private static long settledDay(NotableLedger ledger, String key) {
        return ledger.recorded(key).map(Notable::getSettledDay).orElse(Long.MIN_VALUE);
    }

    private static int settledCount(NotableLedger ledger, long today) {
        // 登记在册的人里，已经结到 today 的有几位。
        int settled = 0;
        for (String key : Notables.keys()) {
            if (settledDay(ledger, key) == today) {
                settled++;
            }
        }
        return settled;
    }

    private static void await(GameTestHelper context, BooleanSupplier ready, String failure, Runnable then) {
        await(context, WAIT_TICKS, ready, failure, then);
    }

    private static void await(GameTestHelper context, int remaining, BooleanSupplier ready, String failure,
                              Runnable then) {
        // 每 tick 看一次，等到了就往下走；等满还没到就按 failure 判失败。
        if (ready.getAsBoolean()) {
            then.run();
            return;
        }
        if (remaining <= 0) {
            throw context.assertionException(Component.literal(failure));
        }
        context.runAfterDelay(1, () -> await(context, remaining - 1, ready, failure, then));
    }

    private static void refused(GameTestHelper context, CommandDispatcher<CommandSourceStack> dispatcher,
                                String command, CommandSourceStack source) {
        // 没权限时节点不可见，解析就失败。
        try {
            dispatcher.execute(command, source);
        } catch (CommandSyntaxException expected) {
            return;
        }
        throw context.assertionException(Component.literal("没权限也执行了：" + command));
    }

    private static Set<String> suggestions(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source,
                                           String input) {
        return dispatcher.getCompletionSuggestions(dispatcher.parse(input, source)).join().getList().stream()
                .map(Suggestion::getText)
                .collect(Collectors.toSet());
    }
}
