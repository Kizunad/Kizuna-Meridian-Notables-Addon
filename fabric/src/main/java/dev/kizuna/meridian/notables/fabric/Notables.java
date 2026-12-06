package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.server.NotableGrowth;
import dev.kizuna.meridian.notables.server.NotableProfile;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;

/**
 * 江湖人物的公开入口：内容附属在自己初始化时登记人物档案，之后按人物键查他此刻的成长；
 * 人物到场时调 {@link #embody} 把成长落到他的身体上，比试收场时调 {@link #absorb} 把实战练出来的经验读回账本。
 * 本模组不认识任何具体人物。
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
