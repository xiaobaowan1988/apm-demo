package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.logging.api.ILog;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;
import org.apache.skywalking.apm.network.logging.v3.TraceContext;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 一次中间件调用的记录。在发起调用的线程上创建，捕获当时的 trace 上下文；
 * 可以在任意线程上 {@link #finish}，因此异步驱动也能正确关联。
 */
public final class ValueLog {
    static {
        PluginConfigs.load();
    }

    static final String LOGGER_NAME = "value-log";
    private static final ILog LOG = LogManager.getLogger(ValueLog.class);
    /** 拆分后的每一条都带上命令，但只保留开头，避免重复很长的 SQL。 */
    private static final int COMMAND_IN_PARTS = 200;
    private static final AtomicLong SPLIT_ID = new AtomicLong();

    private final long startNs = System.nanoTime();
    private final String system;
    private final String endpoint;
    private final TraceContext trace;
    private long endNs;

    ValueLog(String system) {
        this.system = system;
        this.endpoint = ContextManager.getPrimaryEndpointName();
        this.trace = LogReporter.currentTrace();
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

    /** 停止计时。调用之后还要做额外工作（例如查询更新后的行）时使用。 */
    void stop() {
        endNs = System.nanoTime();
    }

    /**
     * 任何异常都不能影响业务调用，因此取值也通过 Supplier 放在保护范围内。
     *
     * @param command 不含值的命令描述，脱敏时仍会输出
     * @param input   已经脱敏的文本，见 {@link ValueFormat#format}
     * @param output  同上
     */
    public void finish(String command, Supplier<String> input, Supplier<String> output) {
        try {
            long costUs = TimeUnit.NANOSECONDS.toMicros((endNs == 0 ? System.nanoTime() : endNs) - startNs);
            String in = input.get();
            String out = output.get();
            Masker masker = Masker.INSTANCE;
            if (Plugin.ValueLog.MASK_ENTIRE_RECORD
                && (masker.isSensitive(command) || masker.isSensitive(in) || masker.isSensitive(out))) {
                in = Masker.MASK;
                out = Masker.MASK;
            }
            int max = Plugin.ValueLog.MAX_TOTAL_LENGTH;
            send(command, " in=" + ValueFormat.truncate(in, max) + " out=" + ValueFormat.truncate(out, max)
                + " cost=" + costUs + "us");
        } catch (Throwable e) {
            LOG.warn("failed to log {} values: {}", system, e.toString());
        }
    }

    /** 太长时拆成多条，用 {@code [序号/总数 #编号]} 标记，同一次调用的编号相同。 */
    private void send(String command, String values) {
        long now = System.currentTimeMillis();
        List<String> parts = ValueFormat.split(values, Plugin.ValueLog.MAX_LENGTH);
        String mark = " #" + SPLIT_ID.incrementAndGet() + "]";
        for (int i = 0; i < parts.size(); i++) {
            String head = parts.size() == 1 ? " - " + system + " " + command
                : " [" + (i + 1) + "/" + parts.size() + mark + " - " + system + " "
                    + ValueFormat.truncate(command, COMMAND_IN_PARTS) + (i == 0 ? "" : " ...continued: ");
            LogReporter.send(now, "INFO", LOGGER_NAME, Thread.currentThread().getName(),
                LOGGER_NAME + head + parts.get(i), endpoint, trace);
        }
    }
}
