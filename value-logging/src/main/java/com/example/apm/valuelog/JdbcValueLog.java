package com.example.apm.valuelog;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 记录 SQL、参数、影响行数、自增主键和查询返回的行，以及事务的提交与回滚。 */
final class JdbcValueLog extends DelegatingDataSource {
    private static final String SYSTEM = "MySQL";

    private final ValueLogger logger;

    JdbcValueLog(DataSource target, ValueLogger logger) {
        super(target);
        this.logger = logger;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(super.getConnection(username, password));
    }

    private Connection wrap(Connection connection) {
        return ValueLogger.proxy(connection, new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            long startNs = System.nanoTime();
            Object result = ValueLogger.invoke(connection, method, args);
            switch (method.getName()) {
                case "prepareStatement" -> {
                    return wrap((PreparedStatement) result, PreparedStatement.class, (String) args[0]);
                }
                case "createStatement" -> {
                    return wrap((Statement) result, Statement.class, null);
                }
                case "commit", "rollback" -> logger.log(SYSTEM, method.getName().toUpperCase(), "-", startNs, () -> "ok");
                default -> {
                }
            }
            return result;
        });
    }

    private <T extends Statement> T wrap(T statement, Class<T> type, String preparedSql) {
        Map<Integer, Object> parameters = new TreeMap<>();
        List<Object> batch = new ArrayList<>();
        String[] lastSql = {preparedSql};
        return ValueLogger.proxy(statement, new Class<?>[] {type}, (proxy, method, args) -> {
            String name = method.getName();
            if (name.startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer index) {
                parameters.put(index, name.equals("setNull") ? null : args[1]);
            } else if (name.equals("clearParameters")) {
                parameters.clear();
            } else if (name.equals("addBatch")) {
                batch.add(args == null ? new ArrayList<>(parameters.values()) : args[0]);
            } else if (name.startsWith("execute") && args != null) {
                lastSql[0] = (String) args[0];
            }
            if (!name.startsWith("execute")) {
                Object result = ValueLogger.invoke(statement, method, args);
                if (name.equals("getGeneratedKeys")) {
                    return wrap((ResultSet) result, "GENERATED KEYS", "-", System.nanoTime());
                }
                return name.equals("getResultSet") && result != null
                    ? wrap((ResultSet) result, lastSql[0], new ArrayList<>(parameters.values()), System.nanoTime())
                    : result;
            }

            boolean isBatch = name.endsWith("Batch");
            Object input = new ArrayList<>(isBatch ? batch : parameters.values());
            String sql = lastSql[0] == null ? "BATCH" : lastSql[0];
            if (isBatch) {
                batch.clear();
            }
            long startNs = System.nanoTime();
            try {
                Object result = ValueLogger.invoke(statement, method, args);
                if (result instanceof ResultSet rows) {
                    return wrap(rows, sql, input, startNs);
                }
                // execute() 返回的 boolean 表示是否有结果集，有的话在 getResultSet 时记录
                if (!Boolean.TRUE.equals(result)) {
                    logger.log(SYSTEM, sql, input, startNs, () -> "affected " + ValueLogger.format(result));
                }
                return result;
            } catch (Throwable e) {
                logger.log(SYSTEM, sql, input, startNs, () -> "ERROR " + e);
                throw e;
            }
        });
    }

    /** 随业务代码的遍历收集行，在读完或关闭时输出一次；不会额外拉取业务没有读取的行。 */
    private ResultSet wrap(ResultSet resultSet, String sql, Object input, long startNs) {
        List<Object> rows = new ArrayList<>();
        int[] count = {0};
        boolean[] logged = {false};
        return ValueLogger.proxy(resultSet, new Class<?>[] {ResultSet.class}, (proxy, method, args) -> {
            Object result = ValueLogger.invoke(resultSet, method, args);
            boolean isNext = method.getName().equals("next");
            if (isNext && Boolean.TRUE.equals(result)) {
                if (count[0]++ < logger.maxRows()) {
                    rows.add(readRow(resultSet));
                }
            } else if ((isNext || method.getName().equals("close")) && !logged[0]) {
                logged[0] = true;
                logger.log(SYSTEM, sql, input, startNs, () -> count[0] + " rows " + ValueLogger.format(rows));
            }
            return result;
        });
    }

    private static Object readRow(ResultSet resultSet) {
        try {
            ResultSetMetaData metaData = resultSet.getMetaData();
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= metaData.getColumnCount(); i++) {
                row.put(metaData.getColumnLabel(i), resultSet.getObject(i));
            }
            return row;
        } catch (SQLException e) {
            return "<unreadable: " + e.getMessage() + ">";
        }
    }
}
