package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.PluginConfigs;
import com.example.apm.valuelog.ValueLogConfig.Plugin;
import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;

import java.lang.reflect.Method;

/**
 * 按配置加载业务协议的解码类；它可以在业务 classpath 上，也可以单独打成 jar 放进 agent 的 plugins 目录。
 * 没有配置或加载失败时输出十六进制，此时无法匹配回报，span 只到发送成功为止。
 */
final class AeronDecoder {
    static {
        PluginConfigs.load();
    }

    static final AeronDecoder INSTANCE = new AeronDecoder(Plugin.ValueLog.AERON_DECODER);

    private final Method describe;
    private final Method correlationId;

    private AeronDecoder(String className) {
        Method[] methods = new Method[2];
        if (className != null && !className.trim().isEmpty()) {
            try {
                Class<?> type = Class.forName(className.trim(), true, AeronDecoder.class.getClassLoader());
                String[] names = {"describe", "correlationId"};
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
        correlationId = methods[1];
    }

    boolean isConfigured() {
        return describe != null;
    }

    String describe(DirectBuffer buffer, int offset, int length) throws ReflectiveOperationException {
        if (describe != null) {
            return (String) describe.invoke(null, buffer, offset, length);
        }
        int max = Plugin.ValueLog.MAX_TOTAL_LENGTH;
        int shown = max > 0 ? Math.min(length, max / 2) : length;
        StringBuilder hex = new StringBuilder(shown * 2 + 16).append(length).append(" bytes 0x");
        for (int i = 0; i < shown; i++) {
            hex.append(String.format("%02x", buffer.getByte(offset + i)));
        }
        return hex.toString();
    }

    /** 取 describe 输出中 { 之前的消息类型作为 span 名称。 */
    String operation(DirectBuffer buffer, int offset, int length) throws ReflectiveOperationException {
        if (describe == null) {
            return "Aeron/offer";
        }
        String text = describe(buffer, offset, length);
        int end = text.indexOf('{');
        return "Aeron/" + (end > 0 ? text.substring(0, end) : "offer");
    }

    long correlationId(DirectBuffer buffer, int offset, int length) throws ReflectiveOperationException {
        return (Long) correlationId.invoke(null, buffer, offset, length);
    }
}
