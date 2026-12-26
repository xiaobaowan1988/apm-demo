package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import com.mysql.cj.BindValue;
import com.mysql.cj.QueryBindings;
import com.mysql.cj.jdbc.JdbcConnection;
import com.mysql.cj.jdbc.JdbcPreparedStatement;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

/**
 * UPDATE 成功后，在同一个连接上查出更新后的行。事务中这些行仍被本事务锁住，因此读到的就是这次更新的结果。
 *
 * <p>会给每个 UPDATE 增加一次往返。查询不加锁，由服务端限制执行时间；失败只影响日志，不影响业务。
 */
final class AfterUpdate {
    private static final int TIMEOUT_MS = 200;
    /** 本类自己执行的查询不能再被记录。 */
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

    private AfterUpdate() {
    }

    static boolean isActive() {
        return ACTIVE.get() != null;
    }

    static boolean isEnabled(String sql) {
        return Plugin.ValueLog.AFTER_UPDATE_ROWS > 0 && sql != null
            && sql.regionMatches(true, leadingSpaces(sql), "UPDATE", 0, 6);
    }

    private static int leadingSpaces(String sql) {
        int position = 0;
        while (position < sql.length() && Character.isWhitespace(sql.charAt(position))) {
            position++;
        }
        return position;
    }

    /**
     * @param sql      带占位符的语句
     * @param bindings 可以为 null，表示没有参数
     * @return 附加在输出末尾的说明，无法查询时包含原因
     */
    static String read(Connection connection, String sql, QueryBindings bindings, long affected) {
        if (affected <= 0) {
            return "";
        }
        ACTIVE.set(true);
        try {
            if (affected > Plugin.ValueLog.AFTER_UPDATE_ROWS) {
                throw new UnsupportedOperationException("too many rows");
            }
            return query((JdbcConnection) connection, new SqlText(sql).selectUpdated(), bindings, affected);
        } catch (UnsupportedOperationException e) {
            return " after=<not captured: " + e.getMessage() + ">";
        } catch (Throwable e) {
            return " after=<not captured: " + e.getClass().getSimpleName() + ">";
        } finally {
            ACTIVE.remove();
        }
    }

    private static String query(JdbcConnection connection, SqlText.Select select, QueryBindings bindings,
                                long affected) throws Exception {
        // 之后的查询会清空服务端的警告，业务就读不到了
        if (((com.mysql.cj.NativeSession) connection.getSession()).getProtocol().getWarningCount() > 0) {
            throw new UnsupportedOperationException("statement has warnings");
        }
        int limit = select.relaxed ? (int) affected + 1 : Plugin.ValueLog.AFTER_UPDATE_ROWS;
        // clientPrepareStatement 没有被自带插件拦截，不会在 trace 里多出 span
        try (PreparedStatement statement = connection.clientPrepareStatement("SELECT /*+ MAX_EXECUTION_TIME("
            + TIMEOUT_MS + ") */ * FROM " + select.table + " WHERE " + select.where + " LIMIT " + limit)) {
            // 直接复用已绑定的参数，不拼接它们的文本
            BindValue[] values = new BindValue[select.parameters.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = bindings.getBindValues()[select.parameters.get(i)].clone();
                if (values[i].isStream()) {
                    throw new UnsupportedOperationException("stream parameter in WHERE");
                }
            }
            if (values.length > 0) {
                ((JdbcPreparedStatement) statement).getQueryBindings().setBindValues(values);
            }
            List<String> rows = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                RowFormat format = new RowFormat(result, select.table);
                while (result.next()) {
                    rows.add(format.format(result));
                }
            }
            if (select.relaxed && rows.size() > affected) {
                throw new UnsupportedOperationException("cannot tell which rows were updated");
            }
            // 自动提交时锁已经释放，读到的可能是其他事务之后写入的值
            return " after" + (connection.getAutoCommit() ? "(autocommit)" : "") + "=" + rows;
        }
    }
}
