package dev.kizuna.meridian.notables.fabric;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Ledger;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.server.NotableLedgers;
import dev.kizuna.meridian.notables.server.NotableProfile;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * 一个世界一份的人物账本，存在主世界的数据存储里。结算只读写这份账本，不载入实体、不碰区块。
 * 换日以后把已登记的人物排进队里，每 tick 结算有上限；有人来查某一位时当场把他结到今天。
 *
 * <p>存档里的账本读不出来（字节坏了，或版本比本模组新）时不换成空账本：把读到的字节原样封存，存盘时原样写回，
 * 谁来用都拒绝并说明原因。原版读存档时会吞掉异常、换一份新建的空数据，照那样下一次存盘就把原来的账本盖掉了。</p>
 */
final class NotableLedger extends SavedData {
    static final long TICKS_PER_DAY = 24_000;
    static final Codec<NotableLedger> CODEC = RecordCodecBuilder.create(builder -> builder.group(
            Codec.BYTE_BUFFER.fieldOf("ledger").forGetter(NotableLedger::encoded)
    ).apply(builder, NotableLedger::decoded));
    private static final SavedDataType<NotableLedger> TYPE = new SavedDataType<>(
            Identifier.parse("meridian_notables:ledger"), NotableLedger::new, CODEC, null);

    private static final String UNREADABLE = "江湖人物账本读不出来（%s）。存档 data/meridian_notables/ledger.dat 原样保留，没有被改写："
            + "版本比模组新就换回新版本的模组；文件坏了就把它移走，人物的成长从头记起。";

    private Ledger ledger;
    /** 封存的账本才有：存档里读到的原始字节和读不出来的原因。 */
    private final byte[] sealedBytes;
    private final String sealedReason;
    /** 队里排的是哪一个世界日的结算；只在内存，重启后头一个 tick 重排。 */
    private long queuedDay = Long.MIN_VALUE;
    private final ArrayDeque<String> pending = new ArrayDeque<>();

    private NotableLedger() {
        this(NotableLedgers.empty());
    }

    private NotableLedger(Ledger ledger) {
        this.ledger = ledger;
        this.sealedBytes = null;
        this.sealedReason = null;
    }

    private NotableLedger(byte[] sealedBytes, String sealedReason) {
        this.ledger = NotableLedgers.empty();
        this.sealedBytes = sealedBytes;
        this.sealedReason = sealedReason;
    }

    /** 这个世界的账本；封存的账本在这里就拒绝，服务器带着原因停下，存档不动。 */
    static NotableLedger get(MinecraftServer server) {
        NotableLedger ledger = server.overworld().getDataStorage().computeIfAbsent(TYPE);
        ledger.requireReadable();
        return ledger;
    }

    private ByteBuffer encoded() {
        if (sealedBytes != null) {
            return ByteBuffer.wrap(sealedBytes.clone());
        }
        return ByteBuffer.wrap(NotableLedgers.encode(ledger));
    }

    private static NotableLedger decoded(ByteBuffer buffer) {
        // 只读缓冲里剩下的那一段，不动传进来的缓冲的位置。
        byte[] bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        try {
            return new NotableLedger(NotableLedgers.decode(bytes));
        } catch (IllegalStateException unreadable) {
            // 在这里抛出去会被原版的存档读取吞掉、换成一份空账本。所以不抛：封存原始字节，等有人来用时再拒绝。
            return new NotableLedger(bytes, unreadable.getMessage());
        }
    }

    /** 是不是一份读不出来、原样封存的账本。 */
    boolean sealed() {
        return sealedBytes != null;
    }

    private void requireReadable() {
        if (sealedBytes != null) {
            throw new IllegalStateException(String.format(UNREADABLE, sealedReason));
        }
    }

    long today(MinecraftServer server) {
        requireReadable();
        long elapsed = Math.floorDiv(server.overworld().getGameTime(), TICKS_PER_DAY);
        return elapsed + ledger.getDebugDayOffset();
    }

    /** 账本里这位人物眼下的记录，不结算；还没建档为空。 */
    Optional<Notable> recorded(String key) {
        requireReadable();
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

    /** 先把这位人物结到今天，再把身体上练出来的经验读回他的记录（只升不降）。 */
    void practiced(MinecraftServer server, NotableProfile profile, Map<String, Long> observed) {
        long today = today(server);
        settle(profile, today);
        Ledger after = NotableLedgers.practiced(ledger, NotablesFabric.growth(), profile.key(), observed, today);
        if (after != ledger) {
            ledger = after;
            setDirty();
        }
    }

    /** 先把这位人物结到今天，再把今天出的这件事（规则按他结好的记录和今天的世界日算）记进账本。 */
    void happened(MinecraftServer server, NotableProfile profile, BiFunction<Notable, Long, Notable> event) {
        long today = today(server);
        settle(profile, today);
        Notable before = ledger.getNotablesOrThrow(profile.key());
        Notable after = event.apply(before, today);
        if (after != before) {
            ledger = ledger.toBuilder().putNotables(profile.key(), after).build();
            setDirty();
        }
    }

    /** 调试：把这位人物的记录从账本里拿掉，下次结算时照档案从当天重新建档；本来就没建档返回 false。 */
    boolean forgotten(String key) {
        requireReadable();
        if (!ledger.containsNotables(key)) {
            return false;
        }
        ledger = ledger.toBuilder().removeNotables(key).build();
        setDirty();
        return true;
    }

    /** 调试：世界日往后拨这么多日，下一个 tick 起照常排队结算。 */
    void advance(long days) {
        requireReadable();
        ledger = ledger.toBuilder().setDebugDayOffset(ledger.getDebugDayOffset() + days).build();
        setDirty();
    }
}
