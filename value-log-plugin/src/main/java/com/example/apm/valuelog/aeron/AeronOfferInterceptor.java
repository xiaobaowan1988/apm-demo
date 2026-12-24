package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.ValueLog;
import io.aeron.cluster.client.AeronCluster;
import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;

/** 业务服务发往集群的消息。 */
public class AeronOfferInterceptor implements InstanceMethodsAroundInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance client, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
    }

    @Override
    public Object afterMethod(EnhancedInstance client, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) throws Throwable {
        // 背压时调用方会反复重试，只记录真正发出的那一次
        if (!ValueLog.isEnabled() || !(ret instanceof Long) || (Long) ret <= 0) {
            return ret;
        }
        DirectBuffer buffer = (DirectBuffer) arguments[0];
        int offset = (Integer) arguments[1];
        int length = (Integer) arguments[2];
        AeronDecoder decoder = AeronDecoder.INSTANCE;
        String text = decoder.describe(buffer, offset, length);
        String sw8 = decoder.sw8(buffer, offset, length);

        new ValueLog("Aeron", sw8).finish("SEND", () -> text, () -> "ok");
        if (decoder.isConfigured()) {
            PendingRequests.put(((AeronCluster) (Object) client).clusterSessionId(),
                decoder.correlationId(buffer, offset, length), new ValueLog("Aeron", sw8));
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance client, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
