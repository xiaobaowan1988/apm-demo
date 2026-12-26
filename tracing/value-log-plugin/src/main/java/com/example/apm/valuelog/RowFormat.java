package com.example.apm.valuelog;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;

/** 把结果集的一行转成 {@code {列=值, ...}}，敏感列的值用 *** 代替。 */
final class RowFormat {
    private final String[] labels;
    private final boolean[] masked;

    /** @param sql 用来判断没有列名的表达式是否来自敏感列，可以是整条 SELECT，也可以是表名 */
    RowFormat(ResultSet result, String sql) throws SQLException {
        ResultSetMetaData metaData = result.getMetaData();
        Masker masker = Masker.INSTANCE;
        labels = new String[metaData.getColumnCount()];
        masked = new boolean[labels.length];
        boolean found = false;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = metaData.getColumnLabel(i + 1);
            // 别名会隐藏真正的列名，所以列名和表名也要检查
            masked[i] = masker.isSensitive(labels[i]) || masker.isSensitive(metaData.getColumnName(i + 1))
                || masker.isSensitive(metaData.getTableName(i + 1));
            found |= masked[i];
        }
        if (masker.isSensitive(sql) && new SqlText(sql).selectsSensitive(masker)) {
            for (int i = 0; i < labels.length; i++) {
                // 查询列里用到了敏感列，但结果中认不出是哪一列
                masked[i] |= !found || metaData.getTableName(i + 1).isEmpty();
            }
        }
    }

    String format(ResultSet result) throws SQLException {
        StringBuilder row = new StringBuilder("{");
        for (int i = 0; i < labels.length; i++) {
            row.append(i == 0 ? "" : ", ").append(labels[i]).append('=')
                .append(masked[i] ? Masker.MASK : ValueFormat.format(result.getObject(i + 1)));
        }
        return row.append('}').toString();
    }
}
