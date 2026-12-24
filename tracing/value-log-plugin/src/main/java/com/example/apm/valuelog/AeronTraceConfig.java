package com.example.apm.valuelog;

import org.apache.skywalking.apm.agent.core.boot.PluginConfig;

/** 对应 agent.config 中的 plugin.aeron.*。 */
public class AeronTraceConfig {
    public static class Plugin {
        @PluginConfig(root = AeronTraceConfig.class)
        public static class Aeron {
            /** 是否为 AeronCluster.offer 创建 span，并把 sw8 附加到消息末尾。 */
            public static boolean TRACE = true;
            /**
             * 业务线程不直接调用 offer，而是把请求交给另一个线程发送时，填写请求对象的类名，逗号分隔。
             * 要求它在业务线程上创建，并且构造参数中包含之后传给 offer 的那个 DirectBuffer 对象。
             */
            public static String HANDOFF_CLASSES = "";
            /** 等待回报的上限。超过后结束 span，否则整个 trace segment 都无法上报。 */
            public static int TIMEOUT_MS = 10000;
        }
    }
}
