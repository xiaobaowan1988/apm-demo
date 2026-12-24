package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.conf.Config;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.logging.api.ILog;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;
import org.apache.skywalking.apm.agent.core.remote.LogReportServiceClient;
import org.apache.skywalking.apm.network.common.v3.KeyStringValuePair;
import org.apache.skywalking.apm.network.logging.v3.LogData;
import org.apache.skywalking.apm.network.logging.v3.LogDataBody;
import org.apache.skywalking.apm.network.logging.v3.LogTags;
import org.apache.skywalking.apm.network.logging.v3.TextLog;
import org.apache.skywalking.apm.network.logging.v3.TraceContext;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 一次中间件调用的记录。在发起调用的线程上创建，捕获当时的 trace 上下文；
 * 可以在任意线程上 {@link #finish}，因此异步驱动也能正确关联。
 *
 * <p>日志经 agent 的通道直接上报 OAP，不依赖业务服务的日志框架。
 */
public final class ValueLog {
    static {
        PluginConfigs.load();
    }

    static final String LOGGER_NAME = "value-log";
    private static final ILog LOG = LogManager.getLogger(ValueLog.class);
    private static final String MASK = "***";

    private final long startNs = System.nanoTime();
    private final String system;
    private final String endpoint;
    private final TraceContext trace;

    ValueLog(String system) {
        this.system = system;
        this.endpoint = ContextManager.getPrimaryEndpointName();
        // -1 表示当前没有 trace，或者没有被采样
        this.trace = ContextManager.getSpanId() == -1 ? null : TraceContext.newBuilder()
            .setTraceId(ContextManager.getGlobalTraceId())
            .setTraceSegmentId(ContextManager.getSegmentId())
            .setSpanId(ContextManager.getSpanId())
            .build();
    }

    /**
     * 用于发送线程上没有 trace、但消息自带上下文的场景。
     *
     * @param sw8 {@code 1-traceId-segmentId-spanId-...}，前两个 ID 是 Base64；为空表示没有上下文
     */
    public ValueLog(String system, String sw8) {
        this.system = system;
        this.endpoint = null;
        String[] parts = sw8.split("-");
        this.trace = parts.length < 4 ? null : TraceContext.newBuilder()
            .setTraceId(new String(Base64.getDecoder().decode(parts[1]), StandardCharsets.UTF_8))
            .setTraceSegmentId(new String(Base64.getDecoder().decode(parts[2]), StandardCharsets.UTF_8))
            .setSpanId(Integer.parseInt(parts[3]))
            .build();
    }

    public static boolean isEnabled() {
        return Plugin.ValueLog.ENABLED;
    }

    /**
     * 任何异常都不能影响业务调用，因此取值也通过 Supplier 放在保护范围内。
     *
     * @param command 不含值的命令描述，脱敏时仍会输出
     */
    public void finish(String command, Supplier<Object> input, Supplier<Object> output) {
        try {
            long costUs = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - startNs);
            String in = ValueFormat.format(input.get());
            String out = ValueFormat.format(output.get());
            String words = Plugin.ValueLog.SENSITIVE_WORDS;
            if (ValueFormat.isSensitive(command, words) || ValueFormat.isSensitive(in, words)
                || ValueFormat.isSensitive(out, words)) {
                in = MASK;
                out = MASK;
            }
            int max = Plugin.ValueLog.MAX_LENGTH;
            send(LOGGER_NAME + " - " + system + " " + ValueFormat.truncate(command, max)
                + " in=" + ValueFormat.truncate(in, max) + " out=" + ValueFormat.truncate(out, max)
                + " cost=" + costUs + "us");
        } catch (Throwable e) {
            LOG.warn("failed to log {} values: {}", system, e.toString());
        }
    }

    private void send(String text) {
        LogReportServiceClient client = ServiceManager.INSTANCE.findService(LogReportServiceClient.class);
        if (client == null) {
            return;
        }
        LogData.Builder data = LogData.newBuilder()
            .setTimestamp(System.currentTimeMillis())
            .setService(Config.Agent.SERVICE_NAME)
            .setServiceInstance(Config.Agent.INSTANCE_NAME)
            .setTags(LogTags.newBuilder().addData(tag("level", "INFO")).addData(tag("logger", LOGGER_NAME)))
            .setBody(LogDataBody.newBuilder().setType(LogDataBody.ContentCase.TEXT.name())
                .setText(TextLog.newBuilder().setText(text)));
        if (endpoint != null) {
            data.setEndpoint(endpoint);
        }
        if (trace != null) {
            data.setTraceContext(trace);
        }
        client.produce(data);
    }

    private static KeyStringValuePair tag(String key, String value) {
        return KeyStringValuePair.newBuilder().setKey(key).setValue(value).build();
    }
}
