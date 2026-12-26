package com.example.apm.valuelog;

import io.lettuce.core.protocol.CompleteableCommand;
import io.lettuce.core.protocol.RedisCommand;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 命令在业务线程上发出、在 Netty 线程上完成。因此在发出时捕获 trace 上下文和参数，在完成回调里取返回值。
 */
public class LettuceDispatchInterceptor implements InstanceMethodsAroundInterceptor {
    /** 握手与心跳。HELLO 和 AUTH 的参数里有密码，绝不能记录。 */
    private static final Set<String> SKIPPED = new HashSet<>(Arrays.asList("HELLO", "AUTH", "CLIENT", "PING"));

    @Override
    public void beforeMethod(EnhancedInstance connection, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
        if (!ValueLog.isEnabled()) {
            return;
        }
        Collection<?> commands = arguments[0] instanceof Collection
            ? (Collection<?>) arguments[0] : Collections.singleton(arguments[0]);
        for (Object command : commands) {
            if (command instanceof RedisCommand && command instanceof CompleteableCommand) {
                record((RedisCommand<?, ?, ?>) command, (CompleteableCommand<?>) command);
            }
        }
    }

    private static void record(RedisCommand<?, ?, ?> command, CompleteableCommand<?> completeable) {
        String name = command.getType().toString();
        if (SKIPPED.contains(name)) {
            return;
        }
        ValueLog log = new ValueLog("Redis");
        List<String> arguments = arguments(command);
        Masker masker = Masker.INSTANCE;
        boolean sensitive = arguments.stream().anyMatch(masker::isSensitive);
        completeable.onComplete((value, error) -> log.finish(name,
            () -> ValueFormat.maskRedisArguments(arguments, masker).toString(), () -> {
                if (error != null) {
                    return masker.error(error);
                }
                if (command.getOutput() != null && command.getOutput().hasError()) {
                    return masker.error(command.getOutput().getError());
                }
                // 写命令的返回值（OK、数量）里没有敏感内容，读命令无法对应到字段，整体遮盖
                return sensitive && !(value instanceof Number || value instanceof Boolean || "OK".equals(value))
                    ? Masker.MASK : ValueFormat.format(value);
            }));
    }

    private static List<String> arguments(RedisCommand<?, ?, ?> command) {
        if (command.getArgs() == null) {
            return Collections.emptyList();
        }
        ByteBuf buffer = Unpooled.buffer();
        try {
            command.getArgs().encode(buffer);
            byte[] resp = new byte[buffer.readableBytes()];
            buffer.readBytes(resp);
            return ValueFormat.parseRespArguments(resp);
        } finally {
            buffer.release();
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance connection, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) {
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance connection, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
