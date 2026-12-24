package com.example.apm.valuelog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class ValueLogTest {
    private static ValueLogger logger(int maxLength, int maxRows) {
        return new ValueLogger(new ValueLogProperties(true, maxLength, maxRows, List.of("password")));
    }

    private static JdbcTemplate jdbc(String name, ValueLogger logger) {
        return new JdbcTemplate(new JdbcValueLog(
            new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1"), logger));
    }

    @Test
    void logsSqlParametersRowsAndErrors(CapturedOutput output) {
        JdbcTemplate jdbc = jdbc("values", logger(2048, 2));
        jdbc.execute("CREATE TABLE t (id INT PRIMARY KEY, name VARCHAR(20))");
        jdbc.update("INSERT INTO t VALUES (?, ?)", 1, null);
        jdbc.batchUpdate("INSERT INTO t VALUES (?, ?)", List.of(new Object[] {2, "b"}, new Object[] {3, "c"}));

        assertThat(jdbc.queryForList("SELECT * FROM t WHERE id > ? ORDER BY id", 0)).hasSize(3);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO t VALUES (?, ?)", 1, "dup"))
            .isInstanceOf(DataAccessException.class);

        assertThat(output).contains("in=[1, null] out=affected 1");
        assertThat(output).contains("in=[[2, b], [3, c]] out=affected [1, 1]");
        assertThat(output).contains("in=[0] out=3 rows [{ID=1, NAME=null}, {ID=2, NAME=b}]");
        assertThat(output).contains("in=[1, dup] out=ERROR");
    }

    @Test
    void masksSensitiveAndTruncatesLongValues(CapturedOutput output) {
        JdbcTemplate jdbc = jdbc("masks", logger(60, 10));
        jdbc.execute("CREATE TABLE u (password VARCHAR(20), note VARCHAR(500))");
        jdbc.update("INSERT INTO u (password, note) VALUES (?, ?)", "hunter2", "n");
        jdbc.queryForList("SELECT * FROM u");
        jdbc.queryForObject("SELECT CAST(? AS VARCHAR)", String.class, "x".repeat(300));

        assertThat(output).doesNotContain("hunter2").contains("in=*** out=***");
        assertThat(output).contains("...(302 chars)").doesNotContain("x".repeat(100));
    }

    @Test
    void logsRedisReadValue(CapturedOutput output) {
        RedisStringCommands strings = mock(RedisStringCommands.class);
        when(strings.get(any())).thenReturn("15000".getBytes());
        RedisConnection connection = mock(RedisConnection.class);
        when(connection.stringCommands()).thenReturn(strings);
        when(connection.get(any())).thenReturn("15000".getBytes());
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        when(factory.getConnection()).thenReturn(connection);

        StringRedisTemplate redis = new StringRedisTemplate(new RedisValueLog(logger(2048, 10)).wrap(factory));

        assertThat(redis.opsForValue().get("price")).isEqualTo("15000");
        assertThat(output).containsOnlyOnce("Redis GET in=[price] out=15000");

        redis.opsForValue().setIfAbsent("k", "v", Duration.ofSeconds(5));
        assertThat(output).contains("Redis SET in=[k, v, ttl=5000ms, SET_IF_ABSENT]");
    }
}
