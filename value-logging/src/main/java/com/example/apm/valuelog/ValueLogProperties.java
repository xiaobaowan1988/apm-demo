package com.example.apm.valuelog;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * @param enabled        总开关
 * @param maxLength      单条日志中语句、参数、结果各自的最大字符数
 * @param maxRows        每个结果集最多记录的行数
 * @param sensitiveWords 语句、字段名、key 或内容中出现这些词时，整条记录的值都用 *** 代替
 */
@ConfigurationProperties("value-log")
public record ValueLogProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("2048") int maxLength,
    @DefaultValue("20") int maxRows,
    @DefaultValue({"password", "passwd", "secret", "token"}) List<String> sensitiveWords) {
}
