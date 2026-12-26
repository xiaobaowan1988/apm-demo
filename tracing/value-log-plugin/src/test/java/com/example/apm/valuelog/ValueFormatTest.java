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
        assertEquals("[中文, <2 bytes base64 /wE=>, null]", ValueFormat.format(Arrays.asList(
            "中文".getBytes(StandardCharsets.UTF_8), new byte[] {(byte) 0xff, 1}, null)));
        assertEquals("{a=[1, 2]}", ValueFormat.format(Collections.singletonMap("a", new int[] {1, 2})));
    }

    @Test
    void parsesArgumentsContainingProtocolDelimiters() {
        byte[] resp = "$1\r\nk\r\n$6\r\na\r\n$9b\r\n$0\r\n\r\n".getBytes(StandardCharsets.UTF_8);
        assertEquals(Arrays.asList("k", "a\r\n$9b", ""), ValueFormat.parseRespArguments(resp));
    }

    @Test
    void splitsWithoutLosingContent() {
        assertEquals(Arrays.asList("abc", "de"), ValueFormat.split("abcde", 3));
        assertEquals(Collections.singletonList("abc"), ValueFormat.split("abc", 3));
        assertEquals(Collections.singletonList("abc"), ValueFormat.split("abc", 0));
        String emoji = "ab\uD83D\uDE00c";
        assertEquals(Arrays.asList("ab", "\uD83D\uDE00c"), ValueFormat.split(emoji, 3));
        assertEquals("abc...(5 chars)", ValueFormat.truncate("abcde", 3));
        assertEquals("abcde", ValueFormat.truncate("abcde", 0));
    }

    @Test
    void masksRedisArguments() {
        Masker masker = new Masker("password,token");
        assertEquals(Arrays.asList("user:1", "name", "bob", "password", "***"),
            ValueFormat.maskRedisArguments(Arrays.asList("user:1", "name", "bob", "password", "x"), masker));
        // key 的后半段可能就是令牌本身，所以也要遮盖
        assertEquals(Arrays.asList("token:***", "***", "***"),
            ValueFormat.maskRedisArguments(Arrays.asList("token:1", "abc", "EX"), masker));
        assertEquals(Arrays.asList("a", "1", "token:***", "***"),
            ValueFormat.maskRedisArguments(Arrays.asList("a", "1", "token:1", "abc"), masker));
    }

    @Test
    void hidesBinaryThatContainsSensitiveWords() {
        assertEquals("<10 bytes>", ValueFormat.decode("\0password\1".getBytes(StandardCharsets.UTF_8),
            new Masker("password")));
    }

    @Test
    void distinguishesTextFromBinary() {
        assertTrue(ValueFormat.isText("{\"价格\": 1}\n".getBytes(StandardCharsets.UTF_8)));
        assertFalse(ValueFormat.isText(new byte[] {0, 0, 0, 0, 1, 'a'}));
        assertFalse(ValueFormat.isText(new byte[] {(byte) 0xff}));
    }
}
