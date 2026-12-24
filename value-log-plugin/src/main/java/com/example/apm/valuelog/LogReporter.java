package com.example.apm.valuelog;

import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.conf.Config;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.remote.LogReportServiceClient;
import org.apache.skywalking.apm.network.common.v3.KeyStringValuePair;
import org.apache.skywalking.apm.network.logging.v3.LogData;
import org.apache.skywalking.apm.network.logging.v3.LogDataBody;
import org.apache.skywalking.apm.network.logging.v3.LogTags;
import org.apache.skywalking.apm.network.logging.v3.TextLog;
import org.apache.skywalking.apm.network.logging.v3.TraceContext;

/** 日志经 agent 的通道直接上报 OAP，不依赖业务服务的日志框架和依赖。 */
final class LogReporter {
    private LogReporter() {
    }

    /** 当前线程没有 trace，或者没有被采样时返回 null。 */
    static TraceContext currentTrace() {
        return ContextManager.getSpanId() == -1 ? null : TraceContext.newBuilder()
            .setTraceId(ContextManager.getGlobalTraceId())
            .setTraceSegmentId(ContextManager.getSegmentId())
            .setSpanId(ContextManager.getSpanId())
            .build();
    }

    /**
     * @param endpoint 可以为 null
     * @param trace    可以为 null，此时日志不关联任何 trace
     */
    static void send(long timestamp, String level, String logger, String thread, String text, String endpoint,
                     TraceContext trace) {
        LogReportServiceClient client = ServiceManager.INSTANCE.findService(LogReportServiceClient.class);
        if (client == null) {
            return;
        }
        LogData.Builder data = LogData.newBuilder()
            .setTimestamp(timestamp)
            .setService(Config.Agent.SERVICE_NAME)
            .setServiceInstance(Config.Agent.INSTANCE_NAME)
            .setTags(LogTags.newBuilder()
                .addData(tag("level", level)).addData(tag("logger", logger)).addData(tag("thread", thread)))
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
