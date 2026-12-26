package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.ValueFormat;
import com.example.apm.valuelog.ValueLog;
import io.aeron.cluster.client.AeronCluster;
import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;

/**
 * 业务服务发往集群的消息：附加 sw8，并记录内容。
 *
 * <p>背压时调用方会反复重试，每次都会进入这里；只有真正发出的那一次才记录日志。
 */
public class AeronOfferInterceptor implements InstanceMethodsAroundInterceptor {
    private static final ThreadLocal<Attempt> CURRENT = new ThreadLocal<>();

    private static final class Attempt {
        final ClusterCall call;
        final DirectBuffer message;
        final int offset;
        final int length;
        final long sessionId;

        Attempt(ClusterCall call, DirectBuffer message, int offset, int length, long sessionId) {
            this.call = call;
            this.message = message;
            this.offset = offset;
            this.length = length;
            this.sessionId = sessionId;
        }
    }

    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) throws Throwable {
        AeronCluster client = (AeronCluster) (Object) instance;
        DirectBuffer message = (DirectBuffer) arguments[0];
        int offset = (Integer) arguments[1];
        int length = (Integer) arguments[2];
        AeronDecoder decoder = AeronDecoder.INSTANCE;

        ClusterCall call = callFor(message);
        call.sending(decoder.operation(message, offset, length), peer(client));
        // 先登记再发送：回报可能由另一个线程接收，并在 offer 返回前到达
        if (decoder.isConfigured()) {
            ClusterCalls.addAwaitingReply(client.clusterSessionId(),
                decoder.correlationId(message, offset, length), call);
        }
        CURRENT.set(new Attempt(call, message, offset, length, client.clusterSessionId()));

        if (call.isTraced() && length + AeronTrailer.length(call.sw8())
            <= client.ingressPublication().maxMessageLength() - AeronCluster.SESSION_HEADER_LENGTH) {
            arguments[2] = AeronTrailer.write(call.outgoing, message, offset, length, call.sw8());
            arguments[1] = 0;
            arguments[0] = call.outgoing;
        }
    }

    private static ClusterCall callFor(DirectBuffer message) {
        ClusterCall call = ClusterCalls.unsent(message);
        if (call != null && (!ContextManager.isActive() || call.belongsTo(ContextManager.getGlobalTraceId()))) {
            return call;
        }
        call = ClusterCall.start();
        if (call.isTraced()) {
            ClusterCalls.addUnsent(message, call);
        }
        return call;
    }

    /** ingressEndpoints 的格式是 {@code 0=host:port,1=host:port}。 */
    private static String peer(AeronCluster client) {
        String endpoints = client.context().ingressEndpoints();
        return endpoints == null || endpoints.isEmpty()
            ? client.context().ingressChannel() : endpoints.replaceAll("(^|,)\\d+=", "$1");
    }

    @Override
    public Object afterMethod(EnhancedInstance instance, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) throws Throwable {
        Attempt attempt = CURRENT.get();
        CURRENT.remove();
        if (attempt == null) {
            return ret;
        }
        AeronDecoder decoder = AeronDecoder.INSTANCE;
        if (!(ret instanceof Long) || (Long) ret <= 0) {
            if (decoder.isConfigured()) {
                ClusterCalls.removeAwaitingReply(attempt.sessionId,
                    decoder.correlationId(attempt.message, attempt.offset, attempt.length));
            }
            return ret;
        }

        ClusterCalls.removeUnsent(attempt.message);
        if (!decoder.isConfigured()) {
            // 无法匹配回报，耗时只到发送成功为止
            attempt.call.finish();
        }
        if (ValueLog.isEnabled()) {
            String text = decoder.describe(attempt.message, attempt.offset, attempt.length);
            new ValueLog("Aeron", attempt.call.sw8()).finish("SEND", () -> ValueFormat.format(text), () -> "ok");
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance instance, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
