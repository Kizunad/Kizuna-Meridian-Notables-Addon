package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Event;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Relation;
import dev.kizuna.meridian.notables.server.NotableGrowth;
import dev.kizuna.meridian.notables.server.NotableMood;
import dev.kizuna.meridian.notables.server.NotableProfile;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;

/**
 * 江湖人物的公开入口：内容附属在自己初始化时登记人物档案，之后按人物键查他此刻的成长；
 * 人物到场时调 {@link #embody} 把成长落到他的身体上，比试收场时调 {@link #absorb} 把实战练出来的经验读回账本。
 * 玩家和他之间出的事（胜、负、搅场、打死、结交）由内容附属在自己的收场点上报，本模组不自己判胜负，
 * 也不认识任何具体人物。上报和查询都只在服务器线程上调。
 */
public final class Notables {
    private static final Map<String, NotableProfile> PROFILES = new TreeMap<>();

    private Notables() {
        // 纯静态入口。
    }

    /**
     * 登记一位人物；同一个键登记两次是内容附属之间撞了键，直接失败。
     * 起点式的等级不在等级表里也失败，报错里带人物键：本模组已经初始化就当场核对，还没有的等服务器启动时一起核对。
     */
    public static synchronized void register(NotableProfile profile) {
        NotableGrowth growth = NotablesFabric.growth();
        if (growth != null) {
            growth.check(profile);
        }
        if (PROFILES.putIfAbsent(profile.key(), profile) != null) {
            throw new IllegalStateException("人物键已经登记过：" + profile.key());
        }
    }

    public static synchronized Optional<NotableProfile> profile(String key) {
        return Optional.ofNullable(PROFILES.get(key));
    }

    /** 已登记的人物键，按字典序。 */
    public static synchronized List<String> keys() {
        return List.copyOf(PROFILES.keySet());
    }

    /** 世界日：主世界累计 tick 折成的日数，睡觉跳夜和 /time set 不多算。 */
    public static long today(MinecraftServer server) {
        return NotableLedger.get(server).today(server);
    }

    /** 这位人物结算到今天的成长；没登记过的键为空。还没建档的此刻建档。 */
    public static Optional<Notable> view(MinecraftServer server, String key) {
        return profile(key).map(profile -> NotableLedger.get(server).settled(server, profile));
    }

    /** 这位人物今天的心境；没登记过的键为空。 */
    public static Optional<NotableMood> mood(MinecraftServer server, String key) {
        NotableGrowth growth = NotablesFabric.growth();
        return view(server, key).map(notable -> growth.mood(notable, today(server)));
    }

    /**
     * 这位人物从今天算起还要养几日伤（含今天），不在养伤是 0；没登记过的键为空。
     * 养伤的人不接比试：内容附属在约战入口拿它回绝，也拿它告诉玩家大概还要等几日。
     */
    public static Optional<Integer> restingLeft(MinecraftServer server, String key) {
        NotableGrowth growth = NotablesFabric.growth();
        return view(server, key).map(notable -> growth.restingLeft(notable, today(server)));
    }

    /**
     * 这位人物的成长等级：建档以来各式多出来的级数，加上训练成长折成的级数，只增不减、不封顶。
     * 内容附属拿它查自己的表（查表的一方封顶）。没登记过的键为空。
     */
    public static Optional<Integer> grade(MinecraftServer server, String key) {
        NotableGrowth growth = NotablesFabric.growth();
        return profile(key).map(profile -> growth.grade(NotableLedger.get(server).settled(server, profile), profile));
    }

    /** 这位人物和这名玩家之间的账：好感、胜负场、有没有结仇；没打过交道的是全零的一条。没登记过的键为空。 */
    public static Optional<Relation> relation(MinecraftServer server, String key, UUID player) {
        return view(server, key)
                .map(notable -> notable.getRelationsOrDefault(player.toString(), Relation.getDefaultInstance()));
    }

    /** 这位人物最近 days 个世界日（含今天）里出的事，旧的在前；没登记过的键是空表。 */
    public static List<Event> recent(MinecraftServer server, String key, int days) {
        long since = today(server) - days;
        return view(server, key).map(notable -> notable.getEventsList().stream()
                .filter(event -> event.getDay() > since).toList()).orElse(List.of());
    }

    /** 他今天败给了这名玩家：先养伤、期满转知耻，记这名玩家胜一场，好感按性情增减。键没登记过返回 false。 */
    public static boolean defeated(MinecraftServer server, String key, UUID player) {
        NotableGrowth growth = NotablesFabric.growth();
        return happened(server, key,
                profile -> (notable, day) -> growth.defeated(notable, profile, player.toString(), day));
    }

    /** 他今天胜了这名玩家：得意几日，记这名玩家负一场。键没登记过返回 false。 */
    public static boolean prevailed(MinecraftServer server, String key, UUID player) {
        NotableGrowth growth = NotablesFabric.growth();
        return happened(server, key, profile -> (notable, day) -> growth.prevailed(notable, player.toString(), day));
    }

    /** 他今天被这名玩家搅了场：对这名玩家的好感降。键没登记过返回 false。 */
    public static boolean disrupted(MinecraftServer server, String key, UUID player) {
        NotableGrowth growth = NotablesFabric.growth();
        return happened(server, key, profile -> (notable, day) -> growth.disrupted(notable, player.toString(), day));
    }

    /** 他今天被这名玩家打死：结仇、好感大降，先养伤、期满转知耻。键没登记过返回 false。 */
    public static boolean slain(MinecraftServer server, String key, UUID player) {
        NotableGrowth growth = NotablesFabric.growth();
        return happened(server, key, profile -> (notable, day) -> growth.slain(notable, player.toString(), day));
    }

    /** 他今天和这名玩家结交：好感加 favor（按这件事的分量给，1 到 100）。键没登记过返回 false。 */
    public static boolean befriended(MinecraftServer server, String key, UUID player, int favor) {
        NotableGrowth growth = NotablesFabric.growth();
        return happened(server, key,
                profile -> (notable, day) -> growth.befriended(notable, player.toString(), favor, day));
    }

    /** 调试指令用：他今天起不再养伤，下一次出事照常养。键没登记过返回 false。 */
    static boolean healed(MinecraftServer server, String key) {
        NotableGrowth growth = NotablesFabric.growth();
        return happened(server, key, profile -> growth::healed);
    }

    /**
     * 调试指令用：把他的账本记录整条清掉（各式经验、训练成长、心境、名声、和各人的交情、近事），下次结算时照档案从当天重新建档。
     * 在场的身体不动：身上已有的等级不降，身体再有变化时读回，身上的经验会记进新档。键没登记过返回 false。
     */
    static boolean forgot(MinecraftServer server, String key) {
        if (profile(key).isEmpty()) {
            return false;
        }
        NotableLedger.get(server).forgotten(key);
        return true;
    }

    private static boolean happened(MinecraftServer server, String key,
                                    Function<NotableProfile, BiFunction<Notable, Long, Notable>> event) {
        Optional<NotableProfile> profile = profile(key);
        if (profile.isEmpty()) {
            return false;
        }
        NotableLedger.get(server).happened(server, profile.get(), event.apply(profile.get()));
        return true;
    }

    /**
     * 人物到场：把他此刻学会的式、各式的等级和两臂两腿的训练成长落到这具身体上，只升不降，可以重复调。
     * 人物键没登记过、实体不在服务端世界里、生人仓没认领它的身体、或身体这一刻读不到（世界没接好、区域服务暂不可用）时返回 false。
     * false 不是永久结论：分不出「没有身体」和「暂时落不了」，可以稍后再调，不要把它缓存下来。
     * 账本里有这具身体学不了的式（功法目录里没有、不适用于这种身体、天生的式、要开了脉才能学而它没开）时，
     * 那一式跳过并记一条日志，别的照落，仍然返回 true；账本下次有变化时会再试。不往外抛异常。
     * 落过的身体在场期间会定时把实战练出来的经验读回账本。
     */
    public static boolean embody(Mob mob, String key) {
        Optional<NotableProfile> profile = profile(key);
        if (profile.isEmpty() || !(mob.level() instanceof ServerLevel level)) {
            return false;
        }
        return NotableBodies.embody(level.getServer(), mob, profile.get());
    }

    /** 这具身体眼下带着哪位人物的成长（上一次 {@link #embody} 落成的那一位）；没落过的为空。只在服务器线程上调。 */
    public static Optional<String> embodied(Mob mob) {
        return NotableBodies.key(mob);
    }

    /**
     * 此刻就把这具身体上各式的经验读回账本（比如一场比试刚收场）。只在服务器线程、实体还在世界里时调，
     * 不要在实体卸载的回调里调。
     */
    public static void absorb(Mob mob, String key) {
        Optional<NotableProfile> profile = profile(key);
        if (profile.isPresent() && mob.level() instanceof ServerLevel level) {
            NotableBodies.absorb(level.getServer(), mob, profile.get());
        }
    }
}
