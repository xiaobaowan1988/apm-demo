package com.example.apm.valuelog;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;

/**
 * 记录序列化之后的消息，即实际发往 Kafka 的内容。
 *
 * <p>此时消息只是交给了生产者，是否写入成功看自带插件的 {@code Kafka/Producer/Callback} span。
 */
public class KafkaSendInterceptor implements InstanceMethodsAroundInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance producer, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
        if (!ValueLog.isEnabled()) {
            return;
        }
        ProducerRecord<?, ?> record = (ProducerRecord<?, ?>) arguments[0];
        new ValueLog("Kafka").finish("SEND " + record.topic(), () -> KafkaMessage.format(record.topic(),
            readable((byte[]) arguments[1], record.key()), readable((byte[]) arguments[2], record.value()),
            record.headers()), () -> "queued");
    }

    /** Avro、Protobuf 等二进制格式无法直接显示，改用业务对象的 toString()。 */
    private static Object readable(byte[] serialized, Object original) {
        return serialized != null && ValueFormat.isText(serialized) ? serialized : original;
    }

    @Override
    public Object afterMethod(EnhancedInstance producer, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) {
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance producer, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
