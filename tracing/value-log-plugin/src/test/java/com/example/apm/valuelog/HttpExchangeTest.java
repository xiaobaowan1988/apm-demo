package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpExchangeTest {
    private static String body(String type, byte[]... chunks) {
        HttpExchange.Body body = new HttpExchange.Body();
        for (byte[] chunk : chunks) {
            ByteBuffer data = ByteBuffer.wrap(chunk);
            body.append(type, data);
            assertEquals(chunk.length, data.remaining());
        }
        return body.format(type);
    }

    @Test
    void joinsChunksSplitInsideCharacter() {
        byte[] bytes = "{\"备注\":1}".getBytes(StandardCharsets.UTF_8);
        assertEquals("{\"备注\":1}", body("application/json",
            java.util.Arrays.copyOfRange(bytes, 0, 3), java.util.Arrays.copyOfRange(bytes, 3, bytes.length)));
        assertEquals("中文", body("text/plain;charset=\"GBK\"", "中文".getBytes(Charset.forName("GBK"))));
        assertEquals("<empty>", body("application/json"));
    }

    @Test
    void logsOnlySizeOfBinaryContent() {
        assertEquals("<3 bytes image/png>", body("image/png", "abc".getBytes()));
        assertEquals("<3 bytes multipart/form-data; boundary=json>", body("multipart/form-data; boundary=json", "abc".getBytes()));
        assertEquals("<2 bytes application/json>", body("application/json", new byte[] {(byte) 0x1f, (byte) 0x8b}));
        assertEquals("<2 bytes>", body(null, new byte[] {0, 1}));
        assertEquals("a=1", body(null, "a=1".getBytes()));
    }

    @Test
    void truncatesWithoutBrokenCharacter() {
        int max = Plugin.ValueLog.MAX_TOTAL_LENGTH;
        try {
            Plugin.ValueLog.MAX_TOTAL_LENGTH = 4;
            assertEquals("中...(6 bytes)", body("text/plain", "中文".getBytes(StandardCharsets.UTF_8)));
        } finally {
            Plugin.ValueLog.MAX_TOTAL_LENGTH = max;
        }
    }

    @Test
    void parsesExcludedHeaders() {
        assertTrue(HttpExchange.excludedHeaders(" Cookie , X-Api-Key").contains("x-api-key"));
        assertFalse(HttpExchange.excludedHeaders("none").contains("cookie"));
    }
}
