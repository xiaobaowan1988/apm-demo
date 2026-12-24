package com.example.apm.valuelog;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import com.example.apm.valuelog.LogbackConfig.Plugin;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.logging.api.ILog;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;
import org.apache.skywalking.apm.network.logging.v3.TraceContext;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 业务日志：上报 OAP，并在消息前加上 trace ID。不需要修改业务的日志配置。
 *
 * <p>每条日志通过级别过滤后，都会在打日志的线程上恰好经过一次 {@code Logger.callAppenders}。
 */
public class LogbackInterceptor implements InstanceMethodsAroundInterceptor {
    static {
        PluginConfigs.load();
    }

    private static final ILog LOG = LogManager.getLogger(LogbackInterceptor.class);
    private static final String PREFIX = "[TID:";
    /** 缓存格式化结果的字段。直接改它，所有 appender（包括异步的）都会输出改后的内容。 */
    private static final Field FORMATTED_MESSAGE = formattedMessageField();

    private static Field formattedMessageField() {
        try {
            Field field = LoggingEvent.class.getDeclaredField("formattedMessage");
            field.setAccessible(true);
            return field;
        } catch (Exception e) {
            LOG.error(e, "unsupported logback version, trace IDs will not be added to log messages");
            return null;
        }
    }

    @Override
    public void beforeMethod(EnhancedInstance logger, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) throws Throwable {
        ILoggingEvent event = (ILoggingEvent) arguments[0];
        String message = event.getFormattedMessage();
        if (message != null && message.startsWith(PREFIX)) {
            // 业务代码把同一个事件转发给了另一个 logger
            return;
        }
        TraceContext trace = LogReporter.currentTrace();
        if (Plugin.Logback.REPORT) {
            String text = event.getLoggerName() + " - " + message;
            if (event.getThrowableProxy() != null) {
                text += "\n" + ThrowableProxyUtil.asString(event.getThrowableProxy());
            }
            LogReporter.send(event.getTimeStamp(), event.getLevel().toString(), event.getLoggerName(),
                event.getThreadName(), text, ContextManager.getPrimaryEndpointName(), trace);
        }
        if (Plugin.Logback.TRACE_ID && trace != null && FORMATTED_MESSAGE != null && event instanceof LoggingEvent) {
            FORMATTED_MESSAGE.set(event, PREFIX + trace.getTraceId() + "] " + message);
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance logger, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) {
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance logger, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
