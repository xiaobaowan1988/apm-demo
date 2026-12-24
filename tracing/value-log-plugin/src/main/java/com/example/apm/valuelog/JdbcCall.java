package com.example.apm.valuelog;

import com.mysql.cj.jdbc.ClientPreparedStatement;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    private final List<Object> rows = new ArrayList<>();
    private int rowCount;
    private boolean finished;

    void describe(String statementSql) {
        template = "STATEMENT";
        sql = statementSql;
    }

    /** 驱动的 toString() 会输出已代入参数的 SQL，格式为“类名: SQL”。 */
    void describe(ClientPreparedStatement statement) {
        String text = statement.toString();
        template = statement.getPreparedSql();
        sql = text.substring(text.indexOf(": ") + 2);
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
        if (rowCount++ >= ValueLogConfig.Plugin.ValueLog.MAX_ROWS) {
            return;
        }
        ResultSetMetaData metaData = resultSet.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= metaData.getColumnCount(); i++) {
            row.put(metaData.getColumnLabel(i), resultSet.getObject(i));
        }
        rows.add(row);
    }

    void finishRows() {
        if (!finished) {
            finished = true;
            log.finish(template, () -> sql, () -> rowCount + " rows " + ValueFormat.format(rows));
            rows.clear();
        }
    }
}
