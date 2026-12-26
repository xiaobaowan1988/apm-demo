package com.example.apm.valuelog;

import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 一条消息的文本形式。topic 或 key 是敏感的，内容整体遮盖，否则只遮盖其中敏感的字段。 */
final class KafkaMessage {
    /** 自带插件写入的追踪头，配置了命名空间时带有前缀。 */
    private static final String[] TRACE_HEADERS = {"sw8", "sw8-correlation", "sw8-x"};

    private KafkaMessage() {
    }

    static String format(String topic, Object key, Object value, Headers headers) {
        String keyText = ValueFormat.format(key);
        Map<String, Object> business = new LinkedHashMap<>();
        for (Header header : headers) {
            if (!isTraceHeader(header.key())) {
                business.put(header.key(), header.value());
            }
        }
        boolean sensitive = Masker.INSTANCE.isSensitive(topic) || Masker.INSTANCE.isSensitive(keyText);
        return "{key=" + keyText + ", value=" + (sensitive ? Masker.MASK : ValueFormat.format(value))
            + (business.isEmpty() ? "" : ", headers=" + ValueFormat.format(business)) + "}";
    }

    /** 没有携带追踪上下文（例如未采样）时返回空串。 */
    static String sw8(Headers headers) {
        for (Header header : headers) {
            if (matches(header.key(), TRACE_HEADERS[0]) && header.value() != null) {
                return new String(header.value(), StandardCharsets.UTF_8);
            }
        }
        return "";
    }

    private static boolean isTraceHeader(String name) {
        for (String header : TRACE_HEADERS) {
            if (matches(name, header)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(String name, String header) {
        return name.equals(header) || name.endsWith("-" + header);
    }
}
