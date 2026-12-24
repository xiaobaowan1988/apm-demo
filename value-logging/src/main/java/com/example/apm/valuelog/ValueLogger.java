package com.example.apm.valuelog;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 统一的格式化、截断和脱敏。必须在发起调用的业务线程上使用，日志才能带上 trace ID。 */
final class ValueLogger {
    private static final Logger LOG = LoggerFactory.getLogger("value-log");
    private static final String MASK = "***";

    private final ValueLogProperties properties;

    ValueLogger(ValueLogProperties properties) {
        this.properties = properties;
    }

    int maxRows() {
        return properties.maxRows();
    }

    /** 记录日志时的任何异常都不能影响业务调用。result 惰性求值，取值失败同样被隔离。 */
    void log(String system, String command, Object input, long startNs, Supplier<Object> result) {
        try {
            String in = format(input);
            String out = format(result.get());
            if (isSensitive(command) || isSensitive(in) || isSensitive(out)) {
                in = MASK;
                out = MASK;
            }
            LOG.info("{} {} in={} out={} cost={}us", system, truncate(command), truncate(in), truncate(out),
                TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - startNs));
        } catch (Exception e) {
            LOG.warn("failed to log {} values: {}", system, e.toString());
        }
    }

    private boolean isSensitive(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return properties.sensitiveWords().stream().anyMatch(word -> lower.contains(word.toLowerCase(Locale.ROOT)));
    }

    private String truncate(String text) {
        return text.length() <= properties.maxLength() ? text
            : text.substring(0, properties.maxLength()) + "...(" + text.length() + " chars)";
    }

    static String format(Object value) {
        if (value instanceof byte[] bytes) {
            return decode(bytes);
        }
        if (value != null && value.getClass().isArray()) {
            List<String> items = new ArrayList<>();
            for (int i = 0; i < Array.getLength(value); i++) {
                items.add(format(Array.get(value, i)));
            }
            return items.toString();
        }
        if (value instanceof Map<?, ?> map) {
            List<String> items = new ArrayList<>();
            map.forEach((k, v) -> items.add(format(k) + "=" + format(v)));
            return "{" + String.join(", ", items) + "}";
        }
        if (value instanceof Iterable<?> iterable) {
            List<String> items = new ArrayList<>();
            iterable.forEach(item -> items.add(format(item)));
            return items.toString();
        }
        return String.valueOf(value);
    }

    private static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return "<" + bytes.length + " bytes>";
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T proxy(T target, Class<?>[] interfaces, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(ValueLogger.class.getClassLoader(), interfaces, (proxy, method, args) -> {
            if (method.getName().equals("equals") && args != null && args.length == 1) {
                return proxy == args[0];
            }
            return handler.invoke(proxy, method, args);
        });
    }

    /** 反射调用并还原原始异常，使代理对调用方透明。 */
    static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
