package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.server.NotableProfile;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.server.MinecraftServer;

/**
 * 江湖人物的公开入口：内容附属在自己初始化时登记人物档案，之后按人物键查他此刻的成长。
 * 本模组不认识任何具体人物。
 */
public final class Notables {
    private static final Map<String, NotableProfile> PROFILES = new TreeMap<>();

    private Notables() {
        // 纯静态入口。
    }

    /** 登记一位人物；同一个键登记两次是内容附属之间撞了键，直接失败。 */
    public static synchronized void register(NotableProfile profile) {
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
}
