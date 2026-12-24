package com.example.apm.valuelog;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.types.Expiration;
import org.springframework.util.ClassUtils;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/**
 * 记录 Redis 命令的参数和返回值。
 *
 * <p>没有使用 Lettuce 自带的 CommandListener：它的完成回调在 Netty 线程上执行，日志关联不到 trace。
 */
final class RedisValueLog {
    private static final Set<String> HOUSEKEEPING = Set.of("close", "isClosed", "getNativeConnection", "isQueueing",
        "isPipelined", "openPipeline", "getSentinelConnection", "isSubscribed", "getSubscription",
        "toString", "hashCode");

    private final ValueLogger logger;

    RedisValueLog(ValueLogger logger) {
        this.logger = logger;
    }

    RedisConnectionFactory wrap(RedisConnectionFactory factory) {
        return ValueLogger.proxy(factory, ClassUtils.getAllInterfaces(factory), (proxy, method, args) -> {
            Object result = ValueLogger.invoke(factory, method, args);
            return result instanceof RedisConnection connection ? wrapCommands(connection) : result;
        });
    }

    private <T> T wrapCommands(T commands) {
        return ValueLogger.proxy(commands, ClassUtils.getAllInterfaces(commands), (proxy, method, args) -> {
            String name = method.getName();
            // stringCommands()、hashCommands() 等返回按类型划分的命令接口
            if (name.endsWith("Commands") && args == null) {
                return wrapCommands(ValueLogger.invoke(commands, method, null));
            }
            if (HOUSEKEEPING.contains(name)) {
                return ValueLogger.invoke(commands, method, args);
            }
            String command = name.toUpperCase(Locale.ROOT);
            Object input = args == null ? "-" : Arrays.stream(args).map(RedisValueLog::describe).toList();
            long startNs = System.nanoTime();
            try {
                Object result = ValueLogger.invoke(commands, method, args);
                logger.log("Redis", command, input, startNs, () -> result);
                return result;
            } catch (Throwable e) {
                logger.log("Redis", command, input, startNs, () -> "ERROR " + e);
                throw e;
            }
        });
    }

    /** Expiration 没有实现 toString。 */
    private static Object describe(Object argument) {
        return argument instanceof Expiration expiration
            ? "ttl=" + (expiration.isPersistent() ? "none" : expiration.getExpirationTimeInMilliseconds() + "ms")
            : argument == null ? "null" : argument;
    }
}
