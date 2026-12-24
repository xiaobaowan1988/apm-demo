package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;

import java.lang.reflect.Method;

/**
 * 按配置加载业务协议的解码类；它可以在业务 classpath 上，也可以单独打成 jar 放进 agent 的 plugins 目录。
 * 没有配置或加载失败时输出十六进制，此时无法关联 trace。
 */
final class AeronDecoder {
    static final AeronDecoder INSTANCE = new AeronDecoder(Plugin.ValueLog.AERON_DECODER);

    private final Method describe;
    private final Method sw8;
    private final Method correlationId;

    private AeronDecoder(String className) {
        Method[] methods = new Method[3];
        if (className != null && !className.trim().isEmpty()) {
            try {
                Class<?> type = Class.forName(className.trim(), true, AeronDecoder.class.getClassLoader());
                String[] names = {"describe", "sw8", "correlationId"};
                Method[] found = new Method[names.length];
                for (int i = 0; i < names.length; i++) {
                    found[i] = type.getMethod(names[i], DirectBuffer.class, int.class, int.class);
                }
                methods = found;
            } catch (ReflectiveOperationException e) {
                LogManager.getLogger(AeronDecoder.class).error(e,
                    "invalid plugin.valuelog.aeron_decoder {}, falling back to hex", className);
            }
        }
        describe = methods[0];
        sw8 = methods[1];
        correlationId = methods[2];
    }

    boolean isConfigured() {
        return describe != null;
    }

    String describe(DirectBuffer buffer, int offset, int length) throws ReflectiveOperationException {
        if (describe != null) {
            return (String) describe.invoke(null, buffer, offset, length);
        }
        int shown = Math.min(length, Plugin.ValueLog.MAX_LENGTH / 2);
        StringBuilder hex = new StringBuilder(shown * 2 + 16).append(length).append(" bytes 0x");
        for (int i = 0; i < shown; i++) {
            hex.append(String.format("%02x", buffer.getByte(offset + i)));
        }
        return hex.toString();
    }

    String sw8(DirectBuffer buffer, int offset, int length) throws ReflectiveOperationException {
        return sw8 == null ? "" : (String) sw8.invoke(null, buffer, offset, length);
    }

    long correlationId(DirectBuffer buffer, int offset, int length) throws ReflectiveOperationException {
        return (Long) correlationId.invoke(null, buffer, offset, length);
    }
}
