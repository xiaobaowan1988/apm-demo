package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.ValueLog;
import io.aeron.cluster.client.AeronCluster;
import io.aeron.cluster.codecs.MessageHeaderDecoder;
import io.aeron.cluster.codecs.SessionMessageHeaderDecoder;
import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;

/** 集群返回给业务服务的消息，cost 是从发出请求到收到回报的往返时间。 */
public class AeronEgressInterceptor implements InstanceMethodsAroundInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance client, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) throws Throwable {
        if (!ValueLog.isEnabled()) {
            return;
        }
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
        String text = decoder.describe(buffer, bodyOffset, bodyLength);
        ValueLog request = decoder.isConfigured()
            ? PendingRequests.remove(sessionId, decoder.correlationId(buffer, bodyOffset, bodyLength)) : null;
        (request == null ? new ValueLog("Aeron", "") : request).finish("RECEIVE", () -> "-", () -> text);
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
