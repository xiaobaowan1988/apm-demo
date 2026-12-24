package com.example.apm.valuelog.aeron;

import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceConstructorInterceptor;

/** 业务线程创建请求对象时开始一次调用，之后由发送线程按同一个缓冲区找回。 */
public class HandoffInterceptor implements InstanceConstructorInterceptor {
    @Override
    public void onConstruct(EnhancedInstance request, Object[] arguments) {
        for (Object argument : arguments) {
            if (argument instanceof DirectBuffer) {
                ClusterCall call = ClusterCall.start();
                if (call.isTraced()) {
                    ClusterCalls.addUnsent((DirectBuffer) argument, call);
                }
                return;
            }
        }
    }
}
