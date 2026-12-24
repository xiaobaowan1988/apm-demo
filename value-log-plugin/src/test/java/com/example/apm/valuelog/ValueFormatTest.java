package com.example.apm.valuelog;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValueFormatTest {
    @Test
    void formatsNestedAndBinaryValues() {
        assertEquals("[中文, <2 bytes>, null]", ValueFormat.format(Arrays.asList(
            "中文".getBytes(StandardCharsets.UTF_8), new byte[] {(byte) 0xff, 1}, null)));
        assertEquals("{a=[1, 2]}", ValueFormat.format(Collections.singletonMap("a", new int[] {1, 2})));
    }

    @Test
    void parsesArgumentsContainingProtocolDelimiters() {
        byte[] resp = "$1\r\nk\r\n$6\r\na\r\n$9b\r\n$0\r\n\r\n".getBytes(StandardCharsets.UTF_8);
        assertEquals(Arrays.asList("k", "a\r\n$9b", ""), ValueFormat.parseRespArguments(resp));
    }

    @Test
    void truncatesAndDetectsSensitiveWords() {
        assertEquals("abc...(5 chars)", ValueFormat.truncate("abcde", 3));
        assertTrue(ValueFormat.isSensitive("SET user:PassWord", "secret, password"));
        assertFalse(ValueFormat.isSensitive("SET price", "secret,password"));
        assertFalse(ValueFormat.isSensitive("SET price", ""));
    }
}
