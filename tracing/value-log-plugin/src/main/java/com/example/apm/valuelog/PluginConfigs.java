package com.example.apm.valuelog;

/**
 * SkyWalking 先定义配置类，再填入 agent.config 中的值，两步都在类加载器的 loadClass 里完成。
 * 如果另一个线程恰好在两步之间直接访问字段，会读到代码里的默认值，例如漏掉自定义的敏感词。
 *
 * <p>因此，读取配置的类都要在静态初始化块里先调用 {@link #load()}：显式的 loadClass 会等待正在进行的加载完成。
 */
public final class PluginConfigs {
    private static final String[] CLASSES = {
        "com.example.apm.valuelog.ValueLogConfig$Plugin$ValueLog",
        "com.example.apm.valuelog.AeronTraceConfig$Plugin$Aeron",
        "com.example.apm.valuelog.LogbackConfig$Plugin$Logback"
    };

    private PluginConfigs() {
    }

    public static void load() {
        try {
            for (String name : CLASSES) {
                PluginConfigs.class.getClassLoader().loadClass(name);
            }
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
