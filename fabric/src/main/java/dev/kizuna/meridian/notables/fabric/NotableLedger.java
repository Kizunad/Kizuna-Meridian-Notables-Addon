package dev.kizuna.meridian.notables.fabric;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Ledger;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.server.NotableLedgers;
import dev.kizuna.meridian.notables.server.NotableProfile;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * 一个世界一份的人物账本，存在主世界的数据存储里。结算只读写这份账本，不载入实体、不碰区块。
 * 换日以后把已登记的人物排进队里，每 tick 结算有上限；有人来查某一位时当场把他结到今天。
 */
final class NotableLedger extends SavedData {
    static final long TICKS_PER_DAY = 24_000;
    static final Codec<NotableLedger> CODEC = RecordCodecBuilder.create(builder -> builder.group(
            Codec.BYTE_BUFFER.fieldOf("ledger").forGetter(NotableLedger::encoded)
    ).apply(builder, NotableLedger::decoded));
    private static final SavedDataType<NotableLedger> TYPE = new SavedDataType<>(
            Identifier.parse("meridian_notables:ledger"), NotableLedger::new, CODEC, null);

    private Ledger ledger;
    /** 队里排的是哪一个世界日的结算；只在内存，重启后头一个 tick 重排。 */
    private long queuedDay = Long.MIN_VALUE;
    private final ArrayDeque<String> pending = new ArrayDeque<>();

    private NotableLedger() {
        this(NotableLedgers.empty());
    }

    private NotableLedger(Ledger ledger) {
        this.ledger = ledger;
    }

    static NotableLedger get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(TYPE);
    }

    private ByteBuffer encoded() {
        return ByteBuffer.wrap(NotableLedgers.encode(ledger));
    }

    private static NotableLedger decoded(ByteBuffer buffer) {
        // 只读缓冲里剩下的那一段，不动传进来的缓冲的位置。
        byte[] bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        return new NotableLedger(NotableLedgers.decode(bytes));
    }

    long today(MinecraftServer server) {
        long elapsed = Math.floorDiv(server.overworld().getGameTime(), TICKS_PER_DAY);
        return elapsed + ledger.getDebugDayOffset();
    }

    /** 账本里这位人物眼下的记录，不结算；还没建档为空。 */
    Optional<Notable> recorded(String key) {
        if (!ledger.containsNotables(key)) {
            return Optional.empty();
        }
        return Optional.of(ledger.getNotablesOrThrow(key));
    }

    /** 换日后重排队，然后从队头结算，每 tick 至多配置里的人数。 */
    void tick(MinecraftServer server) {
        long today = today(server);
        if (today != queuedDay) {
            pending.clear();
            pending.addAll(Notables.keys());
            queuedDay = today;
        }
        int limit = NotablesFabric.settings().settlesPerTick();
        for (int settled = 0; settled < limit && !pending.isEmpty(); settled++) {
            Notables.profile(pending.poll()).ifPresent(profile -> settle(profile, today));
        }
    }

    /** 把这位人物结到今天再返回；还没建档的此刻建档。 */
    Notable settled(MinecraftServer server, NotableProfile profile) {
        settle(profile, today(server));
        return ledger.getNotablesOrThrow(profile.key());
    }

    private void settle(NotableProfile profile, long today) {
        // 没有变化时规则返回同一个账本对象，不标脏。
        Ledger after = NotableLedgers.settle(ledger, NotablesFabric.growth(), profile, today);
        if (after != ledger) {
            ledger = after;
            setDirty();
        }
    }

    /** 调试：世界日往后拨这么多日，下一个 tick 起照常排队结算。 */
    void advance(long days) {
        ledger = ledger.toBuilder().setDebugDayOffset(ledger.getDebugDayOffset() + days).build();
        setDirty();
    }
}
