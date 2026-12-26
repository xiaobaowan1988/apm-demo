package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.ValueFormat;
import com.example.apm.valuelog.ValueLog;
import io.aeron.cluster.client.AeronCluster;
import io.aeron.cluster.codecs.MessageHeaderDecoder;
import io.aeron.cluster.codecs.SessionMessageHeaderDecoder;
import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;

/** 集群返回给业务服务的消息：结束对应的 span，并记录内容。 */
public class AeronEgressInterceptor implements InstanceMethodsAroundInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance client, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) throws Throwable {
        DirectBuffer buffer = (DirectBuffer) arguments[0];
        int offset = (Integer) arguments[1];
        MessageHeaderDecoder header = new MessageHeaderDecoder().wrap(buffer, offset);
        if (header.schemaId() != MessageHeaderDecoder.SCHEMA_ID
            || header.templateId() != SessionMessageHeaderDecoder.TEMPLATE_ID) {
            return;
        }
        long sessionId = new SessionMessageHeaderDecoder()
            .wrap(buffer, offset + MessageHeaderDecoder.ENCODED_LENGTH, header.blockLength(), header.version())
            .clusterSessionId();
        if (sessionId != ((AeronCluster) (Object) client).clusterSessionId()) {
            return;
        }

        int bodyOffset = offset + AeronCluster.SESSION_HEADER_LENGTH;
        int bodyLength = (Integer) arguments[2] - AeronCluster.SESSION_HEADER_LENGTH;
        AeronDecoder decoder = AeronDecoder.INSTANCE;
        ClusterCall call = decoder.isConfigured() ? ClusterCalls.removeAwaitingReply(sessionId,
            decoder.correlationId(buffer, bodyOffset, bodyLength)) : null;
        // 先结束 span 再交给业务，业务线程此时还在等待
        if (call != null) {
            call.finish();
        }
        if (ValueLog.isEnabled()) {
            String text = decoder.describe(buffer, bodyOffset, bodyLength);
            (call == null ? new ValueLog("Aeron", "") : call.reply()).finish("RECEIVE", () -> "-", () -> ValueFormat.format(text));
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance client, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) {
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance client, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
