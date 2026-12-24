package com.example.apm.valuelog.aeron;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

/** 格式为 {@code [业务消息][sw8 ascii][short 长度][int 标记]}，读取方见 common 模块的 {@code TraceTrailer}。 */
final class AeronTrailer {
    private static final int MAGIC = 0x38575340;
    private static final int FOOTER_LENGTH = Short.BYTES + Integer.BYTES;

    private AeronTrailer() {
    }

    static int length(String sw8) {
        return sw8.length() + FOOTER_LENGTH;
    }

    /** 从 target 的 0 位置写入，返回总长度。 */
    static int write(MutableDirectBuffer target, DirectBuffer message, int offset, int length, String sw8) {
        target.putBytes(0, message, offset, length);
        int index = length + target.putStringWithoutLengthAscii(length, sw8);
        target.putShort(index, (short) sw8.length());
        target.putInt(index + Short.BYTES, MAGIC);
        return index + FOOTER_LENGTH;
    }
}
