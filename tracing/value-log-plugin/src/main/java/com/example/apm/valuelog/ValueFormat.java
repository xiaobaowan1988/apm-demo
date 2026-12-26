package com.example.apm.valuelog;

import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** 值的文本化、脱敏与切分。 */
public final class ValueFormat {
    private ValueFormat() {
    }

    /** 转成文本并遮盖其中敏感字段的值。 */
    public static String format(Object value) {
        if (value instanceof byte[]) {
            return Masker.INSTANCE.text(decode((byte[]) value));
        }
        if (value instanceof ByteBuffer) {
            ByteBuffer copy = ((ByteBuffer) value).duplicate();
            byte[] bytes = new byte[copy.remaining()];
            copy.get(bytes);
            return Masker.INSTANCE.text(decode(bytes));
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
            ((Map<?, ?>) value).forEach((k, v) -> items.add(format(k) + "="
                + (Masker.INSTANCE.isSensitive(String.valueOf(k)) ? Masker.MASK : format(v))));
            return "{" + String.join(", ", items) + "}";
        }
        if (value instanceof Iterable) {
            List<String> items = new ArrayList<>();
            ((Iterable<?>) value).forEach(item -> items.add(format(item)));
            return items.toString();
        }
        return Masker.INSTANCE.text(String.valueOf(value));
    }

    static boolean isText(byte[] bytes) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return text.chars().noneMatch(c -> c < ' ' && c != '\n' && c != '\r' && c != '\t');
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /** 二进制内容输出 base64。其中含有敏感词时无法只遮盖对应的字段，只输出长度。 */
    private static String decode(byte[] bytes) {
        return decode(bytes, Masker.INSTANCE);
    }

    static String decode(byte[] bytes, Masker masker) {
        if (isText(bytes)) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        return "<" + bytes.length + " bytes" + (masker.isSensitive(
            new String(bytes, StandardCharsets.ISO_8859_1)) ? "" : " base64 "
            + Base64.getEncoder().encodeToString(bytes)) + ">";
    }

    static String truncate(String text, int maxLength) {
        return maxLength <= 0 || text.length() <= maxLength ? text
            : text.substring(0, maxLength) + "...(" + text.length() + " chars)";
    }

    /** 按长度切分，不拆开代理对（如 emoji）。maxLength 不大于 0 时不切分。 */
    static List<String> split(String text, int maxLength) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (maxLength > 0 && text.length() - start > maxLength) {
            int end = start + maxLength;
            if (maxLength > 1 && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            parts.add(text.substring(start, end));
            start = end;
        }
        parts.add(text.substring(start));
        return parts;
    }

    /**
     * 遮盖 Redis 命令参数。key 是敏感的，后面的参数都是它的值；否则按“字段、值”相邻处理（HSET、MSET 等）。
     */
    static List<String> maskRedisArguments(List<String> arguments, Masker masker) {
        List<String> result = new ArrayList<>();
        boolean keyIsSensitive = !arguments.isEmpty() && masker.isSensitive(arguments.get(0));
        for (int i = 0; i < arguments.size(); i++) {
            boolean value = i > 0 && (keyIsSensitive || i > 1 && masker.isSensitive(arguments.get(i - 1)));
            result.add(value ? Masker.MASK : masker.text(arguments.get(i)));
        }
        return result;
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
