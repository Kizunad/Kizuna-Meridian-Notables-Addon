package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.humanoid.fabric.HumanoidVisitors;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Event;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.server.NotableProfile;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.KnownTechnique;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import dev.kizuna.meridian.technique.server.TechniquePractice;
import dev.kizuna.meridian.technique.server.TechniqueState;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * 账本落到身体、身体读回账本：到场的人身上的式、等级和两臂两腿的训练成长照账本来；同一位人物的两具身体一样；
 * 账本没变时再落一次不碰身体；身体上练出来的经验点名时读回、在场时自己也会读回；人一直在场时账本新长的自己落下去；人倒下再来等级还在；不是生人的不落；
 * 账本里有身体学不了的式（功法目录里没有、不适用于这种身体、天生的式）时那一式跳过并记下，别的照落，不抛异常。
 *
 * <p>每条用例现登记自己的人物，账本从那一刻记起，期望值都能写成字面数。会拨日子的两条各占一个批次环境。</p>
 */
public final class NotableBodyGameTest {
    private static final int TIMEOUT = 400;
    private static final int READ_BACK_WAIT = 260;
    private static final String EMBODY = "meridian_notables_test:embody";
    private static final String BODIES = "meridian_notables_test:bodies";
    private static final String FOLLOW = "meridian_notables_test:follow";
    private static final int FORTY_DAYS = 40;
    private static final String ARM_MUSCLE = "human:arm_muscle";
    private static final String LEG_MUSCLE = "human:leg_muscle";
    private static final double EPSILON = 1.0e-9;
    private static final int TEN_DAYS = 10;
    private static final int VISITOR_ATTEMPTS = 40;
    private static final String GONE = "meridian_notables_test:no_such_form";
    /** 猪灵的式：目录范围只有猪灵的身体。 */
    private static final String PIGLIN_FORM = "meridian_piglin:coin_dart";
    /** 基础功法里的抱架：天生式，不靠学。 */
    private static final String INNATE_FORM = "meridian_basic_techniques:guard";

    @GameTest(maxTicks = TIMEOUT, environment = EMBODY)
    public void arrivalGivesTheBodyTheLedgersFormsLevelsAndLimbs(GameTestHelper context) {
        // 勤度 30、劈四级起、清单里有弹腿：过 10 日，劈到 2,400（仍是四级），弹腿在第 10 日学成，训练成长 300 个万分点。
        // 到场以后：身体上劈的经验是四级门槛 2,100，弹腿已经学会，两臂两腿每块肌肉的训练成长抬到 0.03（不超过各自上限）。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("arrival", 4);
        Notables.register(profile);
        Notables.view(server, profile.key()).orElseThrow();
        NotableLedger.get(server).advance(TEN_DAYS);
        Notable grown = Notables.view(server, profile.key()).orElseThrow();
        context.assertTrue(grown.getFormsOrThrow(NotableTestProfiles.CLEAVE) == 2_400, "账本里劈的经验不对");
        context.assertTrue(grown.getFormsOrDefault(NotableTestProfiles.SNAP_KICK, -1) == 0, "账本里弹腿没学成");
        context.assertTrue(grown.getArmGrowth() == 300 && grown.getLegGrowth() == 300, "账本里训练成长不对");

        Villager villager = visitor(context, 1);
        TechniqueFabric.service().known(villager.getUUID());
        List<BodyMessages.TissueState> before = body(context, villager).getTissueStatesList();
        context.assertTrue(experience(context, villager, NotableTestProfiles.CLEAVE).isEmpty(), "来客生来就会劈");
        context.assertTrue(Notables.embody(villager, profile.key()), "没落成");

        long cleave = experience(context, villager, NotableTestProfiles.CLEAVE).orElse(-1);
        context.assertTrue(cleave == 2_100, "身体上劈的经验应当是四级门槛 2100，实际 " + cleave);
        long kick = experience(context, villager, NotableTestProfiles.SNAP_KICK).orElse(-1);
        context.assertTrue(kick == 0, "身体上应当学会了弹腿、经验为零，实际 " + kick);
        limbsRaised(context, villager, before, 0.03);
        villager.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = FOLLOW)
    public void aBodyThatStaysPresentFollowsTheLedger(GameTestHelper context) {
        // 人一直站着没有重新到场：过 40 日账本里劈从三级的 900 涨到四级的 2,100，在场的身体不用谁再调也跟到 2,100。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("follow", 3);
        Notables.register(profile);
        Villager villager = visitor(context, 1);
        context.assertTrue(Notables.embody(villager, profile.key()), "没落成");
        long start = experience(context, villager, NotableTestProfiles.CLEAVE).orElse(-1);
        context.assertTrue(start == 900, "到场时身体上劈应当是三级门槛 900，实际 " + start);
        NotableLedger.get(server).advance(FORTY_DAYS);
        awaitBody(context, villager, 2_100, READ_BACK_WAIT);
    }

    private static void awaitBody(GameTestHelper context, Villager villager, long expected, int remaining) {
        long cleave = experience(context, villager, NotableTestProfiles.CLEAVE).orElse(-1);
        if (cleave == expected) {
            villager.discard();
            context.succeed();
            return;
        }
        if (remaining <= 0) {
            throw context.assertionException(Component.literal("在场的身体没有跟上账本，劈还是 " + cleave));
        }
        context.runAfterDelay(1, () -> awaitBody(context, villager, expected, remaining - 1));
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void twoBodiesOfOneNotableMatch(GameTestHelper context) {
        // 每个玩家各见一位：同一个人物键落到两具身体上，两边的式和等级一样。
        NotableProfile profile = NotableTestProfiles.fighter("twins", 3);
        Notables.register(profile);
        Villager first = visitor(context, 1);
        Villager second = visitor(context, 3);
        context.assertTrue(Notables.embodied(first).isEmpty(), "还没落就说带着人物");
        context.assertTrue(Notables.embody(first, profile.key()) && Notables.embody(second, profile.key()), "没落成");
        context.assertTrue(Notables.embodied(first).equals(Optional.of(profile.key()))
                && Notables.embodied(second).equals(Optional.of(profile.key())), "落成以后查不到是哪位人物");
        long one = experience(context, first, NotableTestProfiles.CLEAVE).orElse(-1);
        long two = experience(context, second, NotableTestProfiles.CLEAVE).orElse(-1);
        context.assertTrue(one == 900 && two == 900, "两具身体上劈的经验都该是三级门槛 900，实际 " + one + "、" + two);
        first.discard();
        second.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void embodyingAgainWithoutChangeLeavesTheBodyUntouched(GameTestHelper context) {
        // 账本没变：再落一次仍然算成，而且是跳过的（没有再走到动身体那一步），身体的版本号不动。
        NotableProfile profile = NotableTestProfiles.fighter("again", 3);
        Notables.register(profile);
        Villager villager = visitor(context, 1);
        context.assertTrue(Notables.embody(villager, profile.key()), "没落成");
        long revision = body(context, villager).getRevision();
        long landings = NotableBodies.landings();
        context.assertTrue(Notables.embody(villager, profile.key()), "再落一次没成");
        context.assertTrue(NotableBodies.landings() == landings, "账本没变，再落一次却又走到了动身体那一步");
        long after = body(context, villager).getRevision();
        context.assertTrue(after == revision, "账本没变，再落一次却写了身体：版本 " + revision + " 变成 " + after);
        villager.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void practiceOnTheBodyIsReadBackWhenAsked(GameTestHelper context) {
        // 身体上把劈练到五级（比试里练出来的），点名读回：账本里劈是 4,200，记了一条升到五级的事，名望加二（三级到五级）。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("asked", 3);
        Notables.register(profile);
        Villager villager = visitor(context, 1);
        context.assertTrue(Notables.embody(villager, profile.key()), "没落成");
        TechniqueFabric.service().setPractice(villager.getUUID(), NotableTestProfiles.CLEAVE, 5);
        long unread = recorded(server, profile).getFormsOrThrow(NotableTestProfiles.CLEAVE);
        context.assertTrue(unread == 900, "还没读回账本就变了：" + unread);
        Notables.absorb(villager, profile.key());
        Notable read = recorded(server, profile);
        long cleave = read.getFormsOrThrow(NotableTestProfiles.CLEAVE);
        context.assertTrue(cleave == 4_200, "读回以后账本里劈应当是 4200，实际 " + cleave);
        context.assertTrue(read.getRenown() == 2, "三级到五级名望应当加二，实际 " + read.getRenown());
        Event risen = read.getEvents(read.getEventsCount() - 1);
        context.assertTrue(risen.getKind() == Event.Kind.LEVEL_UP && risen.getValue() == 5
                && risen.getSubject().equals(NotableTestProfiles.CLEAVE), "没有记升到五级的事");
        villager.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void aClaimConflictSkipsReadBackWithoutThrowing(GameTestHelper context) {
        // 第二家宿主也认领这具身体：点名读回只放弃这一只、不抛，账本不动；撤回认领后照常读回。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("conflicted", 3);
        Notables.register(profile);
        Villager villager = visitor(context, 1);
        context.assertTrue(Notables.embody(villager, profile.key()), "没落成");
        TechniqueFabric.service().setPractice(villager.getUUID(), NotableTestProfiles.CLEAVE, 5);
        String id = villager.getStringUUID();
        NotableConflictHost.claim(id, body(context, villager));
        int reads;
        try {
            Notables.absorb(villager, profile.key());
        } finally {
            reads = NotableConflictHost.release(id);
        }
        context.assertTrue(reads > 0, "读回没有读到身体，冲突没有发生");
        long skipped = recorded(server, profile).getFormsOrThrow(NotableTestProfiles.CLEAVE);
        context.assertTrue(skipped == 900, "认领冲突时不该读回，账本里劈却成了 " + skipped);
        Notables.absorb(villager, profile.key());
        long cleave = recorded(server, profile).getFormsOrThrow(NotableTestProfiles.CLEAVE);
        context.assertTrue(cleave == 4_200, "撤回认领后读回，账本里劈应当是 4200，实际 " + cleave);
        villager.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void practiceOnTheBodyIsReadBackOnItsOwn(GameTestHelper context) {
        // 没有人点名：落过身体的人在场时，每隔 200 tick 自己读回一次。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("unasked", 3);
        Notables.register(profile);
        Villager villager = visitor(context, 1);
        context.assertTrue(Notables.embody(villager, profile.key()), "没落成");
        TechniqueFabric.service().setPractice(villager.getUUID(), NotableTestProfiles.CLEAVE, 4);
        awaitReadBack(context, server, profile, READ_BACK_WAIT, villager);
    }

    private static void awaitReadBack(GameTestHelper context, MinecraftServer server, NotableProfile profile,
                                      int remaining, Villager villager) {
        long cleave = recorded(server, profile).getFormsOrThrow(NotableTestProfiles.CLEAVE);
        if (cleave == 2_100) {
            villager.discard();
            context.succeed();
            return;
        }
        if (remaining <= 0) {
            throw context.assertionException(Component.literal("在场 260 tick 也没有自己读回，账本里劈还是 " + cleave));
        }
        context.runAfterDelay(1, () -> awaitReadBack(context, server, profile, remaining - 1, villager));
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void aNotableStruckDownAndSeenAgainKeepsItsLevels(GameTestHelper context) {
        // 练到四级的人被打死：读回过的等级在账本里，换一具新的身体再到场，劈还是四级门槛 2,100。
        NotableProfile profile = NotableTestProfiles.fighter("fallen", 3);
        Notables.register(profile);
        Villager first = visitor(context, 1);
        context.assertTrue(Notables.embody(first, profile.key()), "没落成");
        TechniqueFabric.service().setPractice(first.getUUID(), NotableTestProfiles.CLEAVE, 4);
        Notables.absorb(first, profile.key());
        first.kill(context.getLevel());
        Villager second = visitor(context, 3);
        context.assertTrue(Notables.embody(second, profile.key()), "再来的那一位没落成");
        long cleave = experience(context, second, NotableTestProfiles.CLEAVE).orElse(-1);
        context.assertTrue(cleave == 2_100, "再来的那一位劈应当是四级门槛 2100，实际 " + cleave);
        second.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void whatIsNotAHumanoidOrNotRegisteredIsLeftAlone(GameTestHelper context) {
        // 猪没有可训练的身体、没登记的人物键没有账本：都返回 false，账本里也不因此多出一位。
        MinecraftServer server = context.getLevel().getServer();
        NotableProfile profile = NotableTestProfiles.fighter("pig", 3);
        Notables.register(profile);
        Pig pig = EntityTypes.PIG.create(context.getLevel(), EntitySpawnReason.COMMAND);
        pig.snapTo(Vec3.atBottomCenterOf(context.absolutePos(new BlockPos(1, 2, 1))));
        pig.setNoAi(true /* aiDisabled */);
        context.assertTrue(context.getLevel().addFreshEntity(pig), "猪未加入世界");
        context.assertTrue(!Notables.embody(pig, profile.key()), "猪也落成了");
        context.assertTrue(Notables.embodied(pig).isEmpty(), "没落成的猪却记成了带着人物");
        Villager villager = visitor(context, 3);
        context.assertTrue(!Notables.embody(villager, "meridian_notables_test:nobody"), "没登记的人物键也落成了");
        context.assertTrue(NotableLedger.get(server).recorded("meridian_notables_test:nobody").isEmpty(),
                "没登记的人物键进了账本");
        pig.discard();
        villager.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void aFormGoneFromTheCatalogIsSkippedAndTheRestLands(GameTestHelper context) {
        // 账本里留着一个功法目录里已经没有的式（内容附属后来把它删了）：这一式跳过并记下，劈照落到三级门槛 900。
        context.assertTrue(TechniqueFabric.service().registry().findLatest(GONE).isEmpty(), "目录里竟然有这一式，用例什么都没验");
        skipsTheUnlearnableForm(context, "gone", GONE);
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void aFormForAnotherKindOfBodyIsSkippedAndTheRestLands(GameTestHelper context) {
        // 账本里有一式猪灵的功法，人的身体不在它的目录范围里：这一式跳过并记下，劈照落。
        context.assertTrue(!appliesToAVillager(context, PIGLIN_FORM), "猪灵的式竟然适用于村民的身体，用例什么都没验");
        skipsTheUnlearnableForm(context, "piglin", PIGLIN_FORM);
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void anInnateFormIsSkippedAndTheRestLands(GameTestHelper context) {
        // 账本里有一式天生的抱架，天生式不走学会这条路：这一式跳过并记下，劈照落。
        var definition = TechniqueFabric.service().registry().findLatest(INNATE_FORM).orElseThrow(
                () -> context.assertionException(Component.literal("目录里没有抱架，用例什么都没验")));
        context.assertTrue(definition.getInnate(), "抱架不是天生式了，用例什么都没验");
        context.assertTrue(appliesToAVillager(context, INNATE_FORM), "抱架不适用于村民的身体，验到的就不是天生式这一条");
        skipsTheUnlearnableForm(context, "innate", INNATE_FORM);
    }

    private static boolean appliesToAVillager(GameTestHelper context, String form) {
        // 目录里这一式的范围包不包含村民的身体模板；目录里没有这一式就是用例的前提不成立。
        var service = TechniqueFabric.service();
        var definition = service.registry().findLatest(form).orElseThrow(
                () -> context.assertionException(Component.literal("目录里没有 " + form + "，用例什么都没验")));
        var reference = TechniqueReference.newBuilder().setId(definition.getId()).setVersion(definition.getVersion())
                .build();
        Villager probe = visitor(context, 3);
        var template = service.observe(probe.getUUID()).orElseThrow().body().template();
        probe.discard();
        return service.registry().applies(reference, template);
    }

    private static void skipsTheUnlearnableForm(GameTestHelper context, String name, String unlearnable) {
        // 落的时候不抛异常、算落成；劈在身体上，学不了的那一式没有学会记录、记成了跳过；再落一次也一样。
        NotableProfile profile = NotableTestProfiles.fighterWith(name, unlearnable);
        Notables.register(profile);
        Villager villager = visitor(context, 1);
        context.assertTrue(!NotableBodies.refused(profile.key(), unlearnable), "还没落就记成了跳过");
        context.assertTrue(Notables.embody(villager, profile.key()), "有一式学不了，整个人就没落成");
        long cleave = experience(context, villager, NotableTestProfiles.CLEAVE).orElse(-1);
        context.assertTrue(cleave == 900, "学不了的式拖累了别的：劈应当是三级门槛 900，实际 " + cleave);
        context.assertTrue(experience(context, villager, unlearnable).isEmpty(), "学不了的式却有了学会记录");
        context.assertTrue(NotableBodies.refused(profile.key(), unlearnable), "跳过的式没有记下来");
        context.assertTrue(Notables.embodied(villager).equals(Optional.of(profile.key())), "落成以后查不到是哪位人物");
        context.assertTrue(Notables.embody(villager, profile.key()), "再落一次没成");
        villager.discard();
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT, environment = BODIES)
    public void aStartingLevelOffTheScaleIsRefusedAtRegistrationByName(GameTestHelper context) {
        // 起点等级写成六级（等级表只到五级）：登记当场失败，报错里有人物键和式，这位人物没有登记进来。
        NotableProfile profile = NotableTestProfiles.fighter("sixth", 6);
        try {
            Notables.register(profile);
        } catch (IllegalArgumentException refused) {
            String message = String.valueOf(refused.getMessage());
            context.assertTrue(message.contains(profile.key()) && message.contains(NotableTestProfiles.CLEAVE),
                    "报错里没有人物键和式：" + message);
            context.assertTrue(Notables.profile(profile.key()).isEmpty(), "被拒绝的档案却登记进来了");
            context.succeed();
            return;
        }
        throw context.assertionException(Component.literal("六级的起点等级登记成功了"));
    }

    private static Villager visitor(GameTestHelper context, int x) {
        // 垫一块石头当落脚点，请一位来客村民：入世后由生人照常认领身体。
        // 生人仓的卷池会让非凡人村民按 UUID 多学一部外系书，抽到破门斧、行脚腿法的来客生来就会劈或弹腿，
        // 起点等级还不由账本定；这里的用例都要生来不会这两式的来客，抽到会的就送走，再请一位。
        BlockPos floor = new BlockPos(x, 1, 1);
        context.setBlock(floor, Blocks.STONE);
        BlockPos feet = context.absolutePos(floor.above());
        for (int attempt = 0; attempt < VISITOR_ATTEMPTS; attempt++) {
            Villager villager = HumanoidVisitors.arrive(context.getLevel(), feet, UUID.randomUUID(),
                            Component.literal("来客"))
                    .orElseThrow(() -> context.assertionException(Component.literal("来客没到场")));
            TechniqueFabric.service().known(villager.getUUID());
            if (experience(context, villager, NotableTestProfiles.CLEAVE).isEmpty()
                    && experience(context, villager, NotableTestProfiles.SNAP_KICK).isEmpty()) {
                return villager;
            }
            villager.discard();
        }
        throw context.assertionException(Component.literal("连请 " + VISITOR_ATTEMPTS + " 位来客都生来会劈或弹腿"));
    }

    private static BodyMessages.BodySnapshot body(GameTestHelper context, Mob mob) {
        return VanillaDamageFabric.existingMobBody(mob)
                .orElseThrow(() -> context.assertionException(Component.literal("来客还没有身体")));
    }

    private static OptionalLong experience(GameTestHelper context, Mob mob, String form) {
        // 身体上这一式的练招经验；没学会为空。
        var progress = TechniqueState.read(BodyProtobuf.fromMessage(body(context, mob)));
        for (KnownTechnique known : progress.getKnownList()) {
            if (known.getTechnique().getId().equals(form)) {
                return OptionalLong.of(TechniquePractice.experience(known));
            }
        }
        return OptionalLong.empty();
    }

    private static Notable recorded(MinecraftServer server, NotableProfile profile) {
        return NotableLedger.get(server).recorded(profile.key()).orElseThrow();
    }

    private static void limbsRaised(GameTestHelper context, Villager villager, List<BodyMessages.TissueState> before,
                                    double growth) {
        // 两臂两腿带训练定义的每块肌肉：是「给定值和上限里小的那个」，且不低于原值；至少有一块真的涨了。
        BodyMessages.BodySnapshot body = body(context, villager);
        int raised = 0;
        for (int index = 0; index < body.getTissueStatesCount(); index++) {
            BodyMessages.TissueDefinition definition = body.getStructure().getTissues(index);
            List<String> tags = definition.getTagsList();
            if (!definition.hasTraining() || !(tags.contains(ARM_MUSCLE) || tags.contains(LEG_MUSCLE))) {
                continue;
            }
            double was = before.get(index).getTrainingGrowth();
            double expected = Math.max(was, Math.min(growth, definition.getTraining().getMaximumGrowth()));
            double actual = body.getTissueStates(index).getTrainingGrowth();
            context.assertTrue(Math.abs(actual - expected) < EPSILON,
                    definition.getId() + " 的训练成长是 " + actual + "，应当是 " + expected);
            if (expected > was + EPSILON) {
                raised++;
            }
        }
        context.assertTrue(raised > 0, "两臂两腿没有一块肌肉的训练成长涨了，这条用例什么都没验");
    }
}
