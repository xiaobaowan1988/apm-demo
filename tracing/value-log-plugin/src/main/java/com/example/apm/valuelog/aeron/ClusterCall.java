package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.AeronTraceConfig.Plugin;
import com.example.apm.valuelog.PluginConfigs;
import com.example.apm.valuelog.ValueLog;
import org.agrona.ExpandableArrayBuffer;
import org.apache.skywalking.apm.agent.core.context.ContextCarrier;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.tag.Tags;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一次集群调用。Exit span 在业务线程上创建，在收到回报的线程上结束，耗时就是往返时间。
 *
 * <p>span 处于异步模式，<b>必须且只能结束一次</b>：不结束会导致它所在的整个 segment 无法上报。
 */
final class ClusterCall {
    static {
        PluginConfigs.load();
    }

    /** 创建 span 时还不知道目标集群，发送时再替换。 */
    private static final String UNKNOWN_PEER = "aeron-cluster";

    /** 发送时复用，背压重试不再分配。 */
    final ExpandableArrayBuffer outgoing;
    private final long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Plugin.Aeron.TIMEOUT_MS);
    private final AtomicBoolean finished = new AtomicBoolean();
    private final AbstractSpan span;
    private final ContextCarrier carrier;
    private volatile String sw8 = "";
    private volatile ValueLog reply;

    private ClusterCall(AbstractSpan span, ContextCarrier carrier) {
        this.span = span;
        this.carrier = carrier;
        this.outgoing = span == null ? null : new ExpandableArrayBuffer(512);
    }

    /** 当前线程没有 trace、没有采样或关闭了追踪时，返回的对象不含 span。 */
    static ClusterCall start() {
        if (!Plugin.Aeron.TRACE || !ContextManager.isActive() || ContextManager.activeSpan().isExit()) {
            return new ClusterCall(null, null);
        }
        ContextCarrier carrier = new ContextCarrier();
        AbstractSpan span = ContextManager.createExitSpan("Aeron/offer", carrier, UNKNOWN_PEER);
        try {
            if (carrier.isValid()) {
                span.prepareForAsync();
                return new ClusterCall(span, carrier);
            }
            return new ClusterCall(null, null);
        } finally {
            ContextManager.stopSpan(span);
        }
    }

    boolean isTraced() {
        return span != null;
    }

    boolean belongsTo(String traceId) {
        return span == null || carrier.getTraceId().equals(traceId);
    }

    /** 开始发送。重复调用没有副作用。 */
    void sending(String operation, String peer) {
        if (reply != null) {
            return;
        }
        if (span != null) {
            span.setOperationName(operation);
            span.setPeer(peer);
            sw8 = String.join("-", "1", base64(carrier.getTraceId()), base64(carrier.getTraceSegmentId()),
                Integer.toString(carrier.getSpanId()), base64(carrier.getParentService()),
                base64(carrier.getParentServiceInstance()), base64(carrier.getParentEndpoint()), base64(peer));
        }
        reply = new ValueLog("Aeron", sw8);
    }

    String sw8() {
        return sw8;
    }

    /** 收到回报时用来写日志，cost 从首次尝试发送算起。 */
    ValueLog reply() {
        return reply;
    }

    void finish() {
        if (span != null && finished.compareAndSet(false, true)) {
            span.asyncFinish();
        }
    }

    boolean isExpired(long nowNs) {
        return nowNs - deadlineNs >= 0;
    }

    /** 超时或被放弃。没有回报不一定是错误，可能是单向消息。 */
    void abandon(boolean sent) {
        if (span == null || !finished.compareAndSet(false, true)) {
            return;
        }
        span.tag(Tags.ofKey("cluster.result"), sent ? "no reply" : "not sent");
        if (!sent) {
            span.errorOccurred();
        }
        span.asyncFinish();
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
