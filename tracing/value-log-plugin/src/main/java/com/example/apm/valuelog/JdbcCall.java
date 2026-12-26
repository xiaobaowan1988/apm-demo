package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import com.mysql.cj.jdbc.ClientPreparedStatement;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** 一次 SQL 执行；若产生结果集，则挂在结果集的动态字段上，随业务代码的读取收集行。 */
final class JdbcCall {
    static {
        PluginConfigs.load();
    }

    private static final String SYSTEM = "MySQL";

    final ValueLog log = new ValueLog(SYSTEM);
    Throwable error;
    private String template = "LOCAL RESULT";
    private String sql = "-";
    private RowFormat format;
    private final List<String> rows = new ArrayList<>();
    private int pendingLength;
    private int firstPending = 1;
    private int rowCount;
    private boolean finished;

    void describe(String statementSql) {
        template = "STATEMENT";
        sql = new SqlText(statementSql).mask(Masker.INSTANCE);
    }

    /** 驱动的 toString() 会输出已代入参数的 SQL，格式为“类名: SQL”。 */
    void describe(ClientPreparedStatement statement) {
        String text = statement.toString();
        template = new SqlText(statement.getPreparedSql()).mask(Masker.INSTANCE);
        sql = new SqlText(text.substring(text.indexOf(": ") + 2)).mask(Masker.INSTANCE);
    }

    void finish(String output) {
        log.finish(template, () -> sql, () -> output);
    }

    void attachTo(Object resultSet) {
        if (resultSet instanceof EnhancedInstance) {
            ((EnhancedInstance) resultSet).setSkyWalkingDynamicField(this);
        }
    }

    /** 自增主键等结果集由驱动在本地构造，不经过执行方法，第一次读取时再创建记录。 */
    static JdbcCall of(EnhancedInstance resultSet) {
        JdbcCall call = (JdbcCall) resultSet.getSkyWalkingDynamicField();
        if (call == null) {
            call = new JdbcCall();
            call.attachTo(resultSet);
        }
        return call;
    }

    void addRow(ResultSet resultSet) throws SQLException {
        rowCount++;
        int maxRows = Plugin.ValueLog.MAX_ROWS;
        if (maxRows > 0 && rowCount > maxRows) {
            return;
        }
        if (format == null) {
            format = new RowFormat(resultSet, template.equals("STATEMENT") ? sql : template);
        }
        String row = format.format(resultSet);
        rows.add(row);
        pendingLength += row.length();
        // 读取大结果集时边读边输出，不在内存里积累
        if (Plugin.ValueLog.MAX_LENGTH > 0 && pendingLength >= Plugin.ValueLog.MAX_LENGTH) {
            flushRows("rows " + firstPending + "-" + rowCount + ", continued ");
        }
    }

    private void flushRows(String summary) {
        String text = summary + rows;
        log.finish(template, () -> sql, () -> text);
        rows.clear();
        pendingLength = 0;
        firstPending = rowCount + 1;
    }

    void finishRows() {
        if (!finished) {
            finished = true;
            int maxRows = Plugin.ValueLog.MAX_ROWS;
            flushRows(rowCount + " rows " + (maxRows > 0 && rowCount > maxRows ? "(first " + maxRows + " logged) "
                : firstPending > 1 ? "(last part) " : ""));
        }
    }
}
