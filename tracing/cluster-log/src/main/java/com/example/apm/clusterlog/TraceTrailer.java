package com.example.apm.clusterlog;

import org.agrona.DirectBuffer;

import static org.agrona.BitUtil.SIZE_OF_INT;
import static org.agrona.BitUtil.SIZE_OF_SHORT;

/**
 * 读取 agent 插件附加在消息末尾的追踪上下文：{@code [业务消息][sw8 ascii][short 长度][int 标记]}。
 *
 * <p>从末尾识别，因此不需要了解业务协议；没有 trace 的消息不会被附加任何内容。
 * 写入方是 value-log-plugin 的 {@code AeronTrailer}，两边的格式必须一致。
 */
public final class TraceTrailer {
    private static final int MAGIC = 0x38575340;
    private static final int FOOTER_LENGTH = SIZE_OF_SHORT + SIZE_OF_INT;
    private static final String SW8_PREFIX = "1-";

    private TraceTrailer() {
    }

    /** 消息没有携带追踪上下文时返回空串。 */
    public static String read(DirectBuffer buffer, int offset, int length) {
        int end = offset + length;
        if (length <= FOOTER_LENGTH || buffer.getInt(end - SIZE_OF_INT) != MAGIC) {
            return "";
        }
        int sw8Length = buffer.getShort(end - FOOTER_LENGTH);
        if (sw8Length <= 0 || sw8Length > length - FOOTER_LENGTH) {
            return "";
        }
        String sw8 = buffer.getStringWithoutLengthAscii(end - FOOTER_LENGTH - sw8Length, sw8Length);
        return sw8.startsWith(SW8_PREFIX) ? sw8 : "";
    }
}
