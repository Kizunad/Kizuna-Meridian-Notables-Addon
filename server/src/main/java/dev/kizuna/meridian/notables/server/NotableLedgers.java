package dev.kizuna.meridian.notables.server;

import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Ledger;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import java.io.IOException;

/** 世界账本的读写与逐人结算：只算消息，不碰世界。 */
public final class NotableLedgers {
    public static final int SCHEMA = 1;

    private NotableLedgers() {
        // 纯静态入口。
    }

    /** 新世界和没有账本的老世界都从空账本起。 */
    public static Ledger empty() {
        return Ledger.newBuilder().setSchema(SCHEMA).build();
    }

    /**
     * 把这位人物结算到 today：账本里还没有他就在 today 建档，之前的日子不补算。
     * 没有变化时返回传进来的同一个账本对象，调用方据此判断要不要存盘。
     */
    public static Ledger settle(Ledger ledger, NotableGrowth growth, NotableProfile profile, long today) {
        if (!ledger.containsNotables(profile.key())) {
            return ledger.toBuilder().putNotables(profile.key(), growth.settle(growth.found(profile, 0), profile, today)).build();
        }
        Notable before = ledger.getNotablesOrThrow(profile.key());
        Notable after = growth.settle(before, profile, today);
        if (after == before) {
            return ledger;
        }
        return ledger.toBuilder().putNotables(profile.key(), after).build();
    }

    /** 按键排序写出：同一份账本每次写出的字节都相同。 */
    public static byte[] encode(Ledger ledger) {
        byte[] bytes = new byte[ledger.getSerializedSize()];
        CodedOutputStream output = CodedOutputStream.newInstance(bytes);
        output.useDeterministicSerialization();
        try {
            ledger.writeTo(output);
        } catch (IOException failure) {
            throw new IllegalStateException("账本写不进内存缓冲", failure);
        }
        output.checkNoSpaceLeft();
        return bytes;
    }

    /** 读回账本：字节坏了或版本比本模组新都拒绝，不拿一份读不全的账本往下算。 */
    public static Ledger decode(byte[] bytes) {
        Ledger ledger;
        try {
            ledger = Ledger.parseFrom(bytes);
        } catch (InvalidProtocolBufferException failure) {
            throw new IllegalStateException("江湖人物账本读不出来", failure);
        }
        if (ledger.getSchema() > SCHEMA) {
            throw new IllegalStateException("江湖人物账本的版本比本模组新：" + ledger.getSchema());
        }
        return ledger.toBuilder().setSchema(SCHEMA).build();
    }
}
