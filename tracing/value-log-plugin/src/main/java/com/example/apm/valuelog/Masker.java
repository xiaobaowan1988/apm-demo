package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只遮盖敏感字段的值，其余内容保留。 */
final class Masker {
    static {
        PluginConfigs.load();
    }

    static final String MASK = "***";
    private static final String DISABLED = "none";
    static final Masker INSTANCE = new Masker(Plugin.ValueLog.SENSITIVE_WORDS);

    /** 不脱敏时为 null。 */
    private final Pattern word;
    /** 敏感词所在的字段名，后面跟着 {@code :}、{@code =} 或 XML 标签的 {@code >}。 */
    private final Pattern field;

    Masker(String commaSeparatedWords) {
        List<String> words = new ArrayList<>();
        for (String item : commaSeparatedWords.split(",")) {
            if (!item.trim().isEmpty() && !commaSeparatedWords.trim().equalsIgnoreCase(DISABLED)) {
                words.add(Pattern.quote(item.trim()));
            }
        }
        String any = "(?:" + String.join("|", words) + ")";
        int flags = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        word = words.isEmpty() ? null : Pattern.compile(any, flags);
        field = words.isEmpty() ? null
            : Pattern.compile(any + "[\\w.$-]{0,64}[\\\\\"'`]{0,8}\\s{0,8}[:=>]\\s{0,8}", flags);
    }

    boolean isSensitive(String text) {
        return word != null && text != null && word.matcher(text).find();
    }

    boolean hasSensitiveField(String text) {
        return field != null && field.matcher(text).find();
    }

    /** 异常信息里常带有出错的值（如唯一键冲突），格式不固定，因此整段遮盖。 */
    String error(Object error) {
        String text = String.valueOf(error);
        return "ERROR " + (!isSensitive(text) ? text
            : error instanceof Throwable ? error.getClass().getName() + ": " + MASK : MASK);
    }

    /** 处理 JSON、{@code toString()}、查询串、XML 等文本中的 {@code 字段: 值}，值可以是字符串、对象或数组。 */
    String text(String text) {
        if (field == null) {
            return text;
        }
        Matcher matcher = field.matcher(text);
        StringBuilder result = null;
        int copied = 0;
        int from = 0;
        while (from <= text.length() && matcher.find(from)) {
            int start = matcher.end();
            int end = valueEnd(text, start, text.substring(matcher.start(), start).trim().endsWith(">"));
            if (end > start) {
                result = result == null ? new StringBuilder(text.length()) : result;
                result.append(text, copied, start).append(MASK);
                copied = end;
            }
            from = Math.max(end, start);
        }
        return result == null ? text : result.append(text, copied, text.length()).toString();
    }

    private static int valueEnd(String text, int start, boolean xml) {
        int position = start;
        while (position < text.length() && text.charAt(position) == '\\') {
            position++;
        }
        if (position == text.length()) {
            return position;
        }
        char first = text.charAt(position);
        if (first == '"' || first == '\'') {
            // 嵌在另一个字符串里的 JSON，引号前带有反斜杠，结尾也必须是同样的形式
            return stringEnd(text, position + 1, first, position - start);
        }
        if (first == '{' || first == '[') {
            return blockEnd(text, position);
        }
        String stops = xml ? "<" : ",}])&;\n";
        while (position < text.length() && stops.indexOf(text.charAt(position)) < 0) {
            position++;
        }
        return position;
    }

    private static int stringEnd(String text, int position, char quote, int escapes) {
        int backslashes = 0;
        for (; position < text.length(); position++) {
            char c = text.charAt(position);
            if (c == quote && (escapes == 0 ? backslashes % 2 == 0 : backslashes <= escapes)) {
                return position + 1;
            }
            backslashes = c == '\\' ? backslashes + 1 : 0;
        }
        return position;
    }

    private static int blockEnd(String text, int position) {
        int depth = 0;
        while (position < text.length()) {
            char c = text.charAt(position++);
            if (c == '"') {
                position = stringEnd(text, position, c, 0);
            } else if (c == '{' || c == '[') {
                depth++;
            } else if ((c == '}' || c == ']') && --depth == 0) {
                return position;
            }
        }
        return position;
    }
}
