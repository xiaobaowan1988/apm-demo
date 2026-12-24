package com.example.apm.valuelog;

import org.apache.skywalking.apm.agent.core.boot.PluginConfig;

/** 对应 agent.config 中的 plugin.logback.*。 */
public class LogbackConfig {
    public static class Plugin {
        @PluginConfig(root = LogbackConfig.class)
        public static class Logback {
            /** 在消息前加上 [TID:...]。 */
            public static boolean TRACE_ID = true;
            /** 把业务日志上报到 OAP。 */
            public static boolean REPORT = true;
        }
    }
}
