package com.example.apm.valuelog;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.skywalking.apm.agent.core.logging.api.ILog;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;

/**
 * 在业务处理之前记录拉取到的每条消息，因此处理失败时也有记录。
 *
 * <p>一次拉取的消息可能来自不同的 trace，所以用每条消息自带的 {@code sw8} 关联，而不是当前线程的上下文。
 */
public class KafkaReceiveInterceptor implements InstanceMethodsAroundInterceptor {
    private static final ILog LOG = LogManager.getLogger(KafkaReceiveInterceptor.class);

    @Override
    public void beforeMethod(EnhancedInstance interceptors, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
        if (!ValueLog.isEnabled()) {
            return;
        }
        for (ConsumerRecord<?, ?> record : (ConsumerRecords<?, ?>) arguments[0]) {
            try {
                new ValueLog("Kafka", KafkaMessage.sw8(record.headers())).finish("RECEIVE " + record.topic(),
                    () -> "partition=" + record.partition() + " offset=" + record.offset(),
                    () -> KafkaMessage.format(record.topic(), record.key(), record.value(), record.headers()));
            } catch (RuntimeException e) {
                // sw8 来自消息，格式可能不正确
                LOG.warn("failed to log Kafka message: {}", e.toString());
            }
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance interceptors, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) {
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance interceptors, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
