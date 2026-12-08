package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.humanoid.fabric.HumanoidDuties;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.server.NotableProfile;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.KnownTechnique;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import dev.kizuna.meridian.technique.server.TechniqueErrors;
import dev.kizuna.meridian.technique.server.TechniquePractice;
import dev.kizuna.meridian.technique.server.TechniqueService;
import dev.kizuna.meridian.technique.server.TechniqueState;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Mob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 账本和身体之间的两条路：人物到场时把账本里的式、等级和训练成长落到他的身体上；在场期间把身体上实战练出来的经验读回账本。
 *
 * <p>两边都只升不降：功法库和生人的写入口本来就不降，读回时对同一式取较大的经验。同一位人物可以有不止一具身体
 * （每个玩家各见一位），各自从同一份账本落下来，各自读回。</p>
 *
 * <p>落之前先只读地排好：生人仓没认领这具身体、身体这一刻读不到，就什么都不写；账本里有这具身体学不了的式
 * （功法目录里没有、不适用于这种身体、天生式、要开了脉才能学而它没开），那一式跳过、记一条日志，别的照落。
 * 功法库对学不了的式是在写身体之前拒绝的，所以跳过的式不会在身体上留下半截。</p>
 *
 * <p>读回只在到场的那一刻、内容附属点名的时候（比试收场）和每隔若干 tick 的服务器 tick 末尾做，
 * 从不在实体卸载的回调里读身体。</p>
 */
final class NotableBodies {
    private static final double BASIS_POINTS = 10_000;
    private static final long NEVER_READ = Long.MIN_VALUE;
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_notables");
    /** 眼下在场、落过身体的实体；实体对象没人引用了就自己从表里消失。只在服务器线程上用。 */
    private static final Map<Mob, Presence> PRESENT = new WeakHashMap<>();
    /** 真正走到「动身体」这一步的次数；账本没变而跳过的不算。只在服务器线程上改。 */
    private static long landings;
    /** 已经记过日志的「人物键 + 式」：同一位人物的同一式落不上去只记一次。只在服务器线程上用。 */
    private static final Set<String> REFUSED = new HashSet<>();

    private NotableBodies() {
        // 纯静态。
    }

    /** 上一次落到这具身体上的是什么。 */
    private record Stance(Map<String, Integer> levels, int armGrowth, int legGrowth) { }

    /** 一具在场的身体：是哪位人物、上次落下去时账本里的那条记录和落下去的样子、上次读回时身体的版本。 */
    private static final class Presence {
        private final String key;
        private Notable source;
        private Stance stance;
        private long readRevision = NEVER_READ;

        private Presence(String key) {
            this.key = key;
        }
    }

    /**
     * 把这位人物此刻的成长落到这具身体上。生人仓没认领这具身体、或身体这一刻读不到（世界没接好、区域服务暂不可用），
     * 返回 false，可以稍后再调；这两种情况在写身体之前就回去了。账本从上次落下以后没有变化时不碰身体。
     * 学不了的式跳过并记一条日志，不算失败，等账本下次有变化时再试。
     */
    static boolean embody(MinecraftServer server, Mob mob, NotableProfile profile) {
        Notable notable = NotableLedger.get(server).settled(server, profile);
        Presence presence = PRESENT.get(mob);
        if (presence != null && !presence.key.equals(profile.key())) {
            presence = null;
        }
        // 账本里他的记录没换过对象，就是从上次落下以后什么都没变：每 tick 都调也只有这一次比较。
        if (presence != null && presence.source == notable) {
            return true;
        }
        var stance = new Stance(NotablesFabric.growth().levels(notable), notable.getArmGrowth(),
                notable.getLegGrowth());
        if (presence != null && stance.equals(presence.stance)) {
            // 只是经验在同一级里涨了、或记了别的事：身体上没有要改的。
            presence.source = notable;
            return true;
        }
        landings++;
        // 先只读地排好要学哪些式：生人仓没认领这具身体、或身体这一刻读不到，到这里就回去，什么都没写。
        // 问的是有没有身体，不是职守档位：大脑不接管的登记物种（剧情里的陈恪、费听潮）查不到档位，身体照样有。
        if (!HumanoidDuties.hasBody(mob)) {
            return false;
        }
        Optional<List<TechniqueDefinition>> lessons = lessons(profile.key(), mob.getUUID(), stance.levels().keySet());
        if (lessons.isEmpty()) {
            return false;
        }
        try {
            teach(profile.key(), mob.getUUID(), lessons.get(), stance.levels());
            if (!HumanoidDuties.trainLimbs(mob, stance.armGrowth() / BASIS_POINTS,
                    stance.legGrowth() / BASIS_POINTS)) {
                return false;
            }
        } catch (TechniqueService.NoHostException | TechniqueErrors.HostRejected unavailable) {
            // 身体这一刻交不进去（宿主刚离场或拒绝了这次提交）：各步都只升不降，不记在场，下次再调接着补齐。
            return false;
        }
        if (presence == null) {
            presence = new Presence(profile.key());
            PRESENT.put(mob, presence);
        }
        presence.source = notable;
        presence.stance = stance;
        return true;
    }

    /**
     * 只读：账本里的式，这具身体还没学、又学得了的有哪些。身体这一刻读不到时为空。
     * 功法目录里没有的、不适用于这种身体的、天生的式学不了，记一次日志后不排进来。
     */
    private static Optional<List<TechniqueDefinition>> lessons(String key, UUID body, Set<String> forms) {
        var service = TechniqueFabric.service();
        var observed = service.observe(body);
        if (observed.isEmpty()) {
            return Optional.empty();
        }
        Set<String> known = new HashSet<>();
        for (KnownTechnique learned : TechniqueState.read(observed.get().body()).getKnownList()) {
            known.add(learned.getTechnique().getId());
        }
        List<TechniqueDefinition> lessons = new ArrayList<>();
        for (String form : forms) {
            if (known.contains(form)) {
                continue;
            }
            Optional<TechniqueDefinition> definition = service.registry().findLatest(form);
            if (definition.isEmpty()) {
                refuse(key, form, "功法目录里没有这一式");
            } else if (!service.registry().applies(reference(definition.get()), observed.get().body().template())) {
                refuse(key, form, "这一式不适用于这种身体");
            } else if (definition.get().getInnate()) {
                refuse(key, form, "天生的式不靠学");
            } else {
                lessons.add(definition.get());
            }
        }
        return Optional.of(lessons);
    }

    private static TechniqueReference reference(TechniqueDefinition definition) {
        return TechniqueReference.newBuilder().setId(definition.getId()).setVersion(definition.getVersion()).build();
    }

    private static void teach(String key, UUID body, List<TechniqueDefinition> lessons, Map<String, Integer> levels) {
        // 排好的式逐个学会，再把同一等级的式一起补到该级门槛；一级的门槛是零，不用补。
        var service = TechniqueFabric.service();
        for (TechniqueDefinition lesson : lessons) {
            try {
                service.learn(body, lesson);
            } catch (IllegalArgumentException denied) {
                // 要开了脉才能学、而这具身体没有可用的脉：功法库在写身体之前就拒绝了，这一式跳过。
                refuse(key, lesson.getId(), denied.getMessage());
            }
        }
        for (int level = 2; level <= NotablesFabric.scale().maxLevel(); level++) {
            List<String> forms = new ArrayList<>();
            for (Map.Entry<String, Integer> form : levels.entrySet()) {
                if (form.getValue() == level) {
                    forms.add(form.getKey());
                }
            }
            if (!forms.isEmpty()) {
                // 没学会的、不开放练级的式，功法库自己会跳过。
                service.raisePractice(body, forms, level);
            }
        }
    }

    private static void refuse(String key, String form, String reason) {
        if (REFUSED.add(key + ' ' + form)) {
            LOGGER.warn("江湖人物 {} 的 {} 落不到身体上，先跳过：{}", key, form, reason);
        }
    }

    /** 这位人物的这一式是不是因为身体学不了而跳过过；用例拿它核对跳过是记下来的，不是悄悄丢了。 */
    static boolean refused(String key, String form) {
        return REFUSED.contains(key + ' ' + form);
    }

    /** 到现在为止走到「动身体」这一步多少次：用例拿它核对账本没变时再落一次是跳过的，不是又做了一遍。 */
    static long landings() {
        return landings;
    }

    /** 这具身体眼下带着哪位人物的成长；没落过的为空。 */
    static Optional<String> key(Mob mob) {
        return Optional.ofNullable(PRESENT.get(mob)).map(presence -> presence.key);
    }

    /** 把这具身体上各式的经验读回账本；身体还没建、或从上次读回以后没变过，就什么都不做。 */
    static void absorb(MinecraftServer server, Mob mob, NotableProfile profile) {
        Optional<BodyMessages.BodySnapshot> body;
        try {
            body = VanillaDamageFabric.existingMobBody(mob);
        } catch (VanillaDamageFabric.BodyClaimConflict conflict) {
            // 两家宿主认领了同一具身体：读不准是谁的经验，这只这次不读回，记一条警告，不往上抛。
            LOGGER.warn("身体认领冲突，江湖人物 {} 这次不读回经验 {}", profile.key(), conflict.getMessage());
            return;
        }
        if (body.isEmpty()) {
            return;
        }
        Presence presence = PRESENT.get(mob);
        long revision = body.get().getRevision();
        if (presence != null && presence.readRevision == revision) {
            return;
        }
        Map<String, Long> observed = new HashMap<>();
        for (KnownTechnique known : TechniqueState.read(BodyProtobuf.fromMessage(body.get())).getKnownList()) {
            // 同一式学过几个版本时取经验高的那个。
            observed.merge(known.getTechnique().getId(), TechniquePractice.experience(known), Math::max);
        }
        NotableLedger.get(server).practiced(server, profile, observed);
        if (presence != null) {
            presence.readRevision = revision;
        }
    }

    /**
     * 服务器 tick 末尾：每隔配置的 tick 数，把还在场的身体各读回一次，再把账本这段时间新长的落回去
     * （人一直站在那里没有重新到场，换日以后也跟得上）；已经移出世界的从表里去掉。
     */
    static void tick(MinecraftServer server) {
        if (server.getTickCount() % NotablesFabric.settings().readBackTicks() != 0 || PRESENT.isEmpty()) {
            return;
        }
        PRESENT.keySet().removeIf(Mob::isRemoved);
        // 读回和落下都不增删这张表的键；先抄一份在场名单再逐个处理。
        for (Mob mob : List.copyOf(PRESENT.keySet())) {
            if (mob.isAlive() && mob.level().getServer() == server) {
                Notables.profile(PRESENT.get(mob).key).ifPresent(profile -> {
                    absorb(server, mob, profile);
                    embody(server, mob, profile);
                });
            }
        }
    }
}
