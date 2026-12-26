package com.example.apm.valuelog;

import org.apache.skywalking.apm.agent.core.plugin.interceptor.ConstructorInterceptPoint;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.InstanceMethodsInterceptPoint;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.ClassInstanceMethodsEnhancePluginDefine;
import org.apache.skywalking.apm.agent.core.plugin.match.ClassMatch;
import org.apache.skywalking.apm.agent.core.plugin.match.NameMatch;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.description.method.MethodDescription;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatcher;

import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.named;
import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.namedOneOf;
import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.takesArgument;
import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.takesArguments;

/**
 * 拦截点定义。
 *
 * <p><b>绝不能拦截自带插件已经拦截的方法</b>（如 PreparedStatement.execute*、Connection.commit、
 * RedisChannelWriter.write）：同一个方法只有一个插件会生效，结果是自带插件的 span 静默消失，
 * 或者这里的日志静默消失。因此选用的都是更底层的方法，升级 agent 或驱动后要重新核对。
 *
 * <p>类名和拦截器只能用字符串：此时业务类还没有加载。
 */
public abstract class ValueLogInstrumentation extends ClassInstanceMethodsEnhancePluginDefine {
    private static final String PACKAGE = "com.example.apm.valuelog.";

    private final String className;
    private final String interceptor;
    private final ElementMatcher<MethodDescription> methods;

    private ValueLogInstrumentation(String className, String interceptor, ElementMatcher<MethodDescription> methods) {
        this.className = className;
        this.interceptor = PACKAGE + interceptor;
        this.methods = methods;
    }

    @Override
    protected ClassMatch enhanceClass() {
        return NameMatch.byName(className);
    }

    @Override
    public ConstructorInterceptPoint[] getConstructorsInterceptPoints() {
        return new ConstructorInterceptPoint[0];
    }

    @Override
    public InstanceMethodsInterceptPoint[] getInstanceMethodsInterceptPoints() {
        return new InstanceMethodsInterceptPoint[] {
            new InstanceMethodsInterceptPoint() {
                @Override
                public ElementMatcher<MethodDescription> getMethodsMatcher() {
                    return methods;
                }

                @Override
                public String getMethodsInterceptor() {
                    return interceptor;
                }

                @Override
                public boolean isOverrideArgs() {
                    return overrideArguments();
                }
            }
        };
    }

    protected boolean overrideArguments() {
        return false;
    }

    /** 客户端预编译语句，以及批量执行。 */
    public static class PreparedStatements extends ValueLogInstrumentation {
        public PreparedStatements() {
            super("com.mysql.cj.jdbc.ClientPreparedStatement", "JdbcExecuteInterceptor",
                named("executeInternal").or(named("executeBatchInternal"))
                    .or(named("addBatch").and(takesArguments(0))));
        }
    }

    /** 服务端预编译语句重写了这两个方法，其余继承自上面的类。 */
    public static class ServerPreparedStatements extends ValueLogInstrumentation {
        public ServerPreparedStatements() {
            super("com.mysql.cj.jdbc.ServerPreparedStatement", "JdbcExecuteInterceptor",
                named("executeInternal").or(named("addBatch").and(takesArguments(0))));
        }
    }

    /** 普通语句最终都走到这里，驱动自己发出的 COMMIT、ROLLBACK 也是。 */
    public static class Sessions extends ValueLogInstrumentation {
        public Sessions() {
            super("com.mysql.cj.NativeSession", "JdbcExecuteInterceptor", named("execSQL"));
        }
    }

    public static class ResultSets extends ValueLogInstrumentation {
        public ResultSets() {
            // 语句关闭时驱动绕过 close()，8.x 走 realClose，9.x 走 doClose
            super("com.mysql.cj.jdbc.result.ResultSetImpl", "JdbcResultSetInterceptor",
                namedOneOf("next", "close", "realClose", "doClose"));
        }
    }

    public static class Lettuce extends ValueLogInstrumentation {
        public Lettuce() {
            super("io.lettuce.core.RedisChannelHandler", "LettuceDispatchInterceptor", named("dispatch"));
        }
    }

    public static class Mongo extends ValueLogInstrumentation {
        public Mongo() {
            super("com.mongodb.MongoClientSettings", "MongoSettingsInterceptor", named("getCommandListeners"));
        }
    }

    /** 自带插件拦截的是 doSend，这个方法在它内部调用，此时 span 已经创建，消息也已经序列化。 */
    public static class KafkaProducer extends ValueLogInstrumentation {
        public KafkaProducer() {
            super("org.apache.kafka.clients.producer.KafkaProducer", "KafkaSendInterceptor",
                named("partition").and(takesArguments(4)));
        }
    }

    /** poll 返回数据前必定经过这里，不论业务用的是哪种消费框架。自带插件拦截的是 pollForFetches 等方法。 */
    public static class KafkaConsumer extends ValueLogInstrumentation {
        public KafkaConsumer() {
            super("org.apache.kafka.clients.consumer.internals.ConsumerInterceptors", "KafkaReceiveInterceptor",
                named("onConsume"));
        }
    }

    /** 业务日志。toolkit 的激活插件拦截的是 LoggingEvent 和 AsyncAppenderBase，与这里不冲突。 */
    public static class Logback extends ValueLogInstrumentation {
        public Logback() {
            super("ch.qos.logback.classic.Logger", "LogbackInterceptor", named("callAppenders"));
        }
    }

    /** 只拦截客户端。引擎进程的输入从 Archive 读取，不在撮合线程上做拦截。 */
    public static class AeronOffer extends ValueLogInstrumentation {
        public AeronOffer() {
            super("io.aeron.cluster.client.AeronCluster", "aeron.AeronOfferInterceptor",
                named("offer").and(takesArguments(3)));
        }

        @Override
        protected boolean overrideArguments() {
            return true;
        }
    }

    public static class AeronEgress extends ValueLogInstrumentation {
        public AeronEgress() {
            super("io.aeron.cluster.client.AeronCluster", "aeron.AeronEgressInterceptor", named("onFragment"));
        }
    }

    /** 以下四个配合使用，见 {@link HttpInterceptor}。自带插件拦截的是 StandardHostValve，不能用。 */
    public static class HttpStart extends ValueLogInstrumentation {
        public HttpStart() {
            super("org.apache.catalina.core.StandardContextValve", "HttpInterceptor$Start", named("invoke"));
        }
    }

    public static class HttpRead extends ValueLogInstrumentation {
        public HttpRead() {
            super("org.apache.coyote.Request", "HttpInterceptor$Read", named("doRead").and(takesArguments(1)));
        }
    }

    public static class HttpWrite extends ValueLogInstrumentation {
        public HttpWrite() {
            super("org.apache.coyote.Response", "HttpInterceptor$Write", named("doWrite")
                .and(takesArgument(0, named("java.nio.ByteBuffer"))));
        }
    }

    public static class HttpFinish extends ValueLogInstrumentation {
        public HttpFinish() {
            super("org.apache.catalina.connector.Request", "HttpInterceptor$Finish",
                named("recycle").and(takesArguments(0)));
        }
    }
}
