package com.example.apm.valuelog;

import org.apache.skywalking.apm.agent.core.boot.PluginConfig;

/** 对应 agent.config 中的 plugin.valuelog.*，嵌套类名决定配置项的前缀。 */
public class ValueLogConfig {
    public static class Plugin {
        @PluginConfig(root = ValueLogConfig.class)
        public static class ValueLog {
            public static boolean ENABLED = true;
            /** 单条日志的最大字符数，超过时拆成多条，不丢内容。 */
            public static int MAX_LENGTH = 30000;
            /** 一次调用的输入、输出各自的最大字符数，超过才截断。保护内存和 agent 的发送缓冲区，0 表示不限制。 */
            public static int MAX_TOTAL_LENGTH = 3000000;
            /** 每个结果集最多记录的行数，0 表示不限制。 */
            public static int MAX_ROWS = 10000;
            /** UPDATE 之后在同一个连接上查询更新后的行，影响行数超过这个值时不查。0 表示关闭。 */
            public static int AFTER_UPDATE_ROWS = 100;
            /** 逗号分隔。名称中包含这些词的字段，值用 *** 代替。默认 none，不脱敏。 */
            public static String SENSITIVE_WORDS = "none";
            /** 出现敏感词时遮盖整条记录的值，而不只是对应的字段。 */
            public static boolean MASK_ENTIRE_RECORD = false;
            /** 逗号分隔。这些 HTTP 头只记录名称，默认是登录凭证。none 表示全部记录。 */
            public static String HTTP_EXCLUDE_HEADERS = "authorization,proxy-authorization,cookie,set-cookie";
            /** Aeron 消息的解码类，需要的静态方法见 {@code aeron.AeronDecoder}。为空则输出十六进制。 */
            public static String AERON_DECODER = "";
        }
    }
}
