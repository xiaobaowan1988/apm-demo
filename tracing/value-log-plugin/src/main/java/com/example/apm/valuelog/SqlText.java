package com.example.apm.valuelog;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 只做到够用的 SQL 词法分析：给字面量脱敏，以及从 UPDATE 推导出查询更新后数据的 SELECT。 */
final class SqlText {
    private enum Type { WORD, STRING, NUMBER, PARAMETER, COMMENT, SYMBOL }

    private static final class Token {
        private final Type type;
        private final int start;
        private final int end;
        /** 单词去掉反引号并转成小写，其余为原文。 */
        private final String text;

        private Token(Type type, int start, int end, String text) {
            this.type = type;
            this.start = start;
            this.end = end;
            this.text = text;
        }

        private boolean is(String expected) {
            return text.equals(expected) && type != Type.STRING;
        }

        private boolean isLiteral() {
            return type == Type.STRING || type == Type.NUMBER;
        }
    }

    private final String sql;
    private final List<Token> tokens = new ArrayList<>();

    SqlText(String sql) {
        this.sql = sql;
        int position = 0;
        while (position < sql.length()) {
            char c = sql.charAt(position);
            int start = position;
            if (Character.isWhitespace(c)) {
                position++;
                continue;
            }
            Type type;
            if (c == '\'' || c == '"') {
                type = Type.STRING;
                position = quotedEnd(position, c);
            } else if (c == '`') {
                type = Type.WORD;
                position = quotedEnd(position, c);
            } else if (sql.startsWith("/*", position)) {
                type = Type.COMMENT;
                int end = sql.indexOf("*/", position + 2);
                position = end < 0 ? sql.length() : end + 2;
            } else if (c == '#' || sql.startsWith("--", position)) {
                type = Type.COMMENT;
                int end = sql.indexOf('\n', position);
                position = end < 0 ? sql.length() : end;
            } else if (Character.isDigit(c)) {
                type = Type.NUMBER;
                position = wordEnd(position, true);
            } else if (isWordPart(c)) {
                type = Type.WORD;
                position = wordEnd(position, false);
            } else {
                type = c == '?' ? Type.PARAMETER : Type.SYMBOL;
                position++;
            }
            String text = sql.substring(start, position);
            if (type == Type.WORD) {
                text = (c == '`' ? text.substring(1, Math.max(1, text.length() - 1)) : text).toLowerCase(Locale.ROOT);
            }
            tokens.add(new Token(type, start, position, text));
        }
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '@';
    }

    private int wordEnd(int position, boolean number) {
        while (position < sql.length() && (isWordPart(sql.charAt(position)) || number && sql.charAt(position) == '.')) {
            position++;
        }
        return position;
    }

    private int quotedEnd(int position, char quote) {
        for (position++; position < sql.length(); position++) {
            char c = sql.charAt(position);
            if (c == '\\' && quote != '`') {
                position++;
            } else if (c == quote) {
                if (position + 1 < sql.length() && sql.charAt(position + 1) == quote) {
                    position++;
                } else {
                    return position + 1;
                }
            }
        }
        return sql.length();
    }

    private Token at(int index) {
        return index >= 0 && index < tokens.size() ? tokens.get(index) : new Token(Type.SYMBOL, 0, 0, "");
    }

    // ---------- 脱敏 ----------

    /**
     * 遮盖敏感列对应的字面量：{@code 列 = 值}，以及 INSERT 中按位置对应的值。
     * 敏感词出现在其他位置（表名、函数、LIKE、IN 等）时无法确定对应哪个值，遮盖全部字面量。
     */
    String mask(Masker masker) {
        if (!masker.isSensitive(sql)) {
            return sql;
        }
        Set<Integer> masked = new HashSet<>();
        Set<Integer> resolved = new HashSet<>();
        maskInsert(masker, masked, resolved);
        boolean maskAll = false;
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.type == Type.STRING && masker.hasSensitiveField(token.text)) {
                masked.add(i);
            } else if (token.type == Type.COMMENT && masker.isSensitive(token.text)) {
                maskAll = true;
            } else if (token.type == Type.WORD && !resolved.contains(i) && masker.isSensitive(token.text)) {
                Token next = at(i + 1);
                if (next.is("=") && (at(i + 2).isLiteral() || at(i + 2).type == Type.PARAMETER || at(i + 2).is("null"))
                    && endsExpression(at(i + 3))) {
                    masked.add(i + 2);
                } else if (!(next.is(",") || next.is("from") || next.is("as")) || at(i - 1).is("=")) {
                    maskAll = true;
                }
            }
        }
        StringBuilder result = new StringBuilder(sql.length());
        int copied = 0;
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (masked.contains(i) && token.type != Type.PARAMETER || maskAll && (token.isLiteral()
                || token.type == Type.COMMENT)) {
                result.append(sql, copied, token.start).append(Masker.MASK);
                copied = token.end;
            }
        }
        return result.append(sql, copied, sql.length()).toString();
    }

    private static boolean endsExpression(Token token) {
        return token.text.isEmpty() || token.is(",") || token.is(")") || token.is(";") || token.is("where")
            || token.is("and") || token.is("or") || token.is("order") || token.is("limit") || token.is("group")
            || token.is("on");
    }

    private void maskInsert(Masker masker, Set<Integer> masked, Set<Integer> resolved) {
        if (!at(0).is("insert") && !at(0).is("replace")) {
            return;
        }
        int index = 1;
        while (index < tokens.size() && !at(index).is("(")) {
            if (at(index).is("values") || at(index).is("select") || at(index).is("set")) {
                return;
            }
            index++;
        }
        List<Integer> sensitiveColumns = new ArrayList<>();
        int column = 0;
        for (index++; index < tokens.size() && !at(index).is(")"); index++) {
            if (at(index).is(",")) {
                column++;
            } else if (masker.isSensitive(at(index).text)) {
                sensitiveColumns.add(column);
                resolved.add(index);
            }
        }
        index++;
        if (!at(index).is("values") && !at(index).is("value")) {
            resolved.clear();
            return;
        }
        for (index++; at(index).is("(") || at(index).is(","); index++) {
            if (at(index).is(",")) {
                continue;
            }
            column = 0;
            int depth = 1;
            for (index++; index < tokens.size(); index++) {
                Token token = at(index);
                depth += token.is("(") ? 1 : token.is(")") ? -1 : 0;
                if (depth == 0) {
                    break;
                }
                if (depth == 1 && token.is(",")) {
                    column++;
                } else if (sensitiveColumns.contains(column) && token.type != Type.SYMBOL) {
                    masked.add(index);
                }
            }
        }
    }

    /** 敏感词是否出现在最后一个 FROM 之前，即查询列或子查询中。 */
    boolean selectsSensitive(Masker masker) {
        int from = -1;
        for (int i = 0; i < tokens.size(); i++) {
            from = at(i).is("from") ? i : from;
        }
        for (int i = 0; i < from; i++) {
            if (at(i).type == Type.WORD && masker.isSensitive(at(i).text)) {
                return true;
            }
        }
        return false;
    }

    // ---------- UPDATE 之后的查询 ----------

    static final class Select {
        final String table;
        final String where;
        /** WHERE 中保留下来的参数在原语句中的序号。 */
        final List<Integer> parameters;
        /** 是否去掉了部分条件，此时可能查出不是这次更新的行。 */
        final boolean relaxed;

        private Select(String table, String where, List<Integer> parameters, boolean relaxed) {
            this.table = table;
            this.where = where;
            this.parameters = parameters;
            this.relaxed = relaxed;
        }
    }

    boolean isUpdate() {
        return at(0).is("update");
    }

    /**
     * 只支持单表、WHERE 中没有函数和子查询的 UPDATE，其余情况抛出 {@link UnsupportedOperationException} 说明原因。
     *
     * <p>条件里用到了被更新的列时（如 {@code SET version = 2 WHERE id = 1 AND version = 1}），更新后这个条件已经不成立，
     * 需要去掉它，再由调用方核对行数。
     */
    Select selectUpdated() {
        int depth = 0;
        int set = -1;
        int where = -1;
        int end = at(tokens.size() - 1).is(";") ? tokens.size() - 1 : tokens.size();
        for (int i = 0; i < end; i++) {
            Token token = at(i);
            // 反斜杠是否转义取决于 sql_mode，判断错误会把字符串的内容当成 SQL
            if (token.type == Type.COMMENT || token.is(";") || token.type == Type.STRING && token.text.contains("\\")) {
                throw new UnsupportedOperationException("comment, backslash or multiple statements");
            }
            depth += token.is("(") ? 1 : token.is(")") ? -1 : 0;
            if (depth == 0 && set < 0 && token.is("set")) {
                set = i;
            } else if (depth == 0 && set >= 0 && where < 0 && token.is("where")) {
                where = i;
            }
        }
        if (set < 0 || where < 0) {
            throw new UnsupportedOperationException("no WHERE");
        }
        int table = 1;
        while (at(table).is("low_priority") || at(table).is("ignore")) {
            table++;
        }
        for (int i = table; i < set; i++) {
            if (at(i).type != Type.WORD && !at(i).is(".") || at(i).is("join")) {
                throw new UnsupportedOperationException("multiple tables");
            }
        }

        Set<String> updated = new HashSet<>();
        for (int i = set + 1; i < where; i++) {
            depth += at(i).is("(") ? 1 : at(i).is(")") ? -1 : 0;
            if (depth == 0 && at(i).is("=") && updated.size() == count(set + 1, i, ",")) {
                updated.add(at(i - 1).text);
            }
        }

        StringBuilder kept = new StringBuilder();
        List<Integer> parameters = new ArrayList<>();
        int parameter = 0;
        for (int i = 0; i < where; i++) {
            parameter += at(i).type == Type.PARAMETER ? 1 : 0;
        }
        boolean relaxed = false;
        for (int from = where + 1; from < end; ) {
            int to = conjunctEnd(from, end);
            boolean usesUpdated = false;
            List<Integer> own = new ArrayList<>();
            for (int i = from; i < to; i++) {
                Token token = at(i);
                usesUpdated |= token.type == Type.WORD && updated.contains(token.text);
                if (token.type == Type.PARAMETER) {
                    own.add(parameter++);
                }
            }
            if (usesUpdated) {
                relaxed = true;
            } else {
                kept.append(kept.length() == 0 ? "" : " AND ").append(sql, at(from).start, at(to - 1).end);
                parameters.addAll(own);
            }
            from = to + 1;
        }
        if (kept.length() == 0) {
            throw new UnsupportedOperationException("WHERE only uses updated columns");
        }
        return new Select(sql.substring(at(table).start, at(set - 1).end), kept.toString(), parameters, relaxed);
    }

    private int count(int from, int to, String symbol) {
        int depth = 0;
        int count = 0;
        for (int i = from; i < to; i++) {
            depth += at(i).is("(") ? 1 : at(i).is(")") ? -1 : 0;
            count += depth == 0 && at(i).is(symbol) ? 1 : 0;
        }
        return count;
    }

    /** 顶层 AND 分隔的一个条件；含有顶层 OR 时，整个 WHERE 视为一个条件。 */
    private int conjunctEnd(int from, int end) {
        int depth = 0;
        int first = -1;
        boolean between = false;
        for (int i = from; i < end; i++) {
            Token token = at(i);
            depth += token.is("(") ? 1 : token.is(")") ? -1 : 0;
            if (token.is("select") || token.is("limit") || token.is("order") || token.text.startsWith("@")
                || token.type == Type.WORD && at(i + 1).is("(") && !token.is("in") && !token.is("and")
                && !token.is("or") && !token.is("not")) {
                throw new UnsupportedOperationException("function, subquery, ORDER BY or LIMIT in WHERE");
            }
            if (depth > 0) {
                continue;
            }
            if (token.is("or") || token.is("xor") || token.is("|") || token.is("&")) {
                first = end;
            } else if (token.is("between")) {
                between = true;
            } else if (token.is("and")) {
                if (!between && first < 0) {
                    first = i;
                }
                between = false;
            }
        }
        return first < 0 ? end : first;
    }
}
