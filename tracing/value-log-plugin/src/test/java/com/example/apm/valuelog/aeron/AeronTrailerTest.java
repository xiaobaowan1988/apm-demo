package com.example.apm.valuelog.aeron;

import com.example.apm.clusterlog.TraceTrailer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 写入方在插件里，读取方在 cluster-log 里，这里保证两边格式一致。 */
class AeronTrailerTest {
    private static final String SW8 = "1-dHJhY2U=-c2VnbWVudA==-3-YQ==-Yg==-Yw==-ZA==";
    private final UnsafeBuffer source = new UnsafeBuffer(new byte[64]);
    private final ExpandableArrayBuffer target = new ExpandableArrayBuffer(8);

    @Test
    void readerFindsWhatPluginWroteAndMessageIsUnchanged() {
        source.putStringWithoutLengthAscii(5, "business message");
        int length = AeronTrailer.write(target, source, 5, 16, SW8);

        assertEquals(16 + AeronTrailer.length(SW8), length);
        assertEquals("business message", target.getStringWithoutLengthAscii(0, 16));
        assertEquals(SW8, TraceTrailer.read(target, 0, length));

        ExpandableArrayBuffer framed = new ExpandableArrayBuffer();
        framed.putBytes(32, target, 0, length);
        assertEquals(SW8, TraceTrailer.read(framed, 32, length));
    }

    @Test
    void messagesWithoutTrailerAreRecognised() {
        assertEquals("", TraceTrailer.read(source, 0, 0));
        assertEquals("", TraceTrailer.read(source, 0, 6));
        assertEquals("", TraceTrailer.read(source, 0, 64));
        int length = AeronTrailer.write(target, source, 0, 4, SW8);
        // 标记吻合但长度越界
        target.putShort(length - 6, (short) 500);
        assertEquals("", TraceTrailer.read(target, 0, length));
    }
}
