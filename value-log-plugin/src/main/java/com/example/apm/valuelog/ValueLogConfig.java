package com.example.apm.valuelog;

import org.apache.skywalking.apm.agent.core.boot.PluginConfig;

/** 对应 agent.config 中的 plugin.valuelog.*，嵌套类名决定配置项的前缀。 */
public class ValueLogConfig {
    public static class Plugin {
        @PluginConfig(root = ValueLogConfig.class)
        public static class ValueLog {
            public static boolean ENABLED = true;
            /** 单条日志中输入、输出各自的最大字符数。 */
            public static int MAX_LENGTH = 2048;
            /** 每个结果集最多记录的行数。 */
            public static int MAX_ROWS = 20;
            /** 逗号分隔。语句、字段名、key 或内容中出现这些词时，整条记录的值都用 *** 代替。 */
            public static String SENSITIVE_WORDS = "password,passwd,secret,token";
            /** Aeron 消息的解码类，需要的静态方法见 {@code aeron.AeronDecoder}。为空则输出十六进制。 */
            public static String AERON_DECODER = "";
        }
    }
}
