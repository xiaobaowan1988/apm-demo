package com.example.apm.valuelog;

import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 值的文本化、截断与敏感词判断。 */
final class ValueFormat {
    private ValueFormat() {
    }

    static String format(Object value) {
        if (value instanceof byte[]) {
            return decode((byte[]) value);
        }
        if (value instanceof ByteBuffer) {
            ByteBuffer copy = ((ByteBuffer) value).duplicate();
            byte[] bytes = new byte[copy.remaining()];
            copy.get(bytes);
            return decode(bytes);
        }
        if (value != null && value.getClass().isArray()) {
            List<String> items = new ArrayList<>();
            for (int i = 0; i < Array.getLength(value); i++) {
                items.add(format(Array.get(value, i)));
            }
            return items.toString();
        }
        if (value instanceof Map) {
            List<String> items = new ArrayList<>();
            ((Map<?, ?>) value).forEach((k, v) -> items.add(format(k) + "=" + format(v)));
            return "{" + String.join(", ", items) + "}";
        }
        if (value instanceof Iterable) {
            List<String> items = new ArrayList<>();
            ((Iterable<?>) value).forEach(item -> items.add(format(item)));
            return items.toString();
        }
        return String.valueOf(value);
    }

    private static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return "<" + bytes.length + " bytes>";
        }
    }

    static String truncate(String text, int maxLength) {
        return text.length() <= maxLength ? text
            : text.substring(0, maxLength) + "...(" + text.length() + " chars)";
    }

    static boolean isSensitive(String text, String commaSeparatedWords) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : commaSeparatedWords.toLowerCase(Locale.ROOT).split(",")) {
            if (!word.trim().isEmpty() && lower.contains(word.trim())) {
                return true;
            }
        }
        return false;
    }

    /** 解析 RESP 编码的参数序列 {@code $<长度>\r\n<内容>\r\n...}，即实际发往 Redis 的内容。 */
    static List<String> parseRespArguments(byte[] resp) {
        List<String> arguments = new ArrayList<>();
        int position = 0;
        while (position < resp.length && resp[position] == '$') {
            int length = 0;
            for (position++; resp[position] != '\r'; position++) {
                length = length * 10 + resp[position] - '0';
            }
            position += 2;
            byte[] argument = new byte[length];
            System.arraycopy(resp, position, argument, 0, length);
            arguments.add(decode(argument));
            position += length + 2;
        }
        return arguments;
    }
}
