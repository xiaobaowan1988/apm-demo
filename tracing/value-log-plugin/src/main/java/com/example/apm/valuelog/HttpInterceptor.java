package com.example.apm.valuelog;

import org.apache.coyote.Request;
import org.apache.coyote.Response;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;
import org.apache.tomcat.util.net.ApplicationBufferHandler;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * 四个拦截点共同完成一次 HTTP 记录，状态保存在 {@code coyote.Request} 上，每个连接会重复使用它。
 *
 * <p>响应在自带插件的 Tomcat span 结束之后才真正写出，所以在 span 内开始记录，到请求回收时才写日志。
 */
public abstract class HttpInterceptor implements InstanceMethodsAroundInterceptor {
    static HttpExchange exchange(Object request) {
        return request instanceof EnhancedInstance
            ? (HttpExchange) ((EnhancedInstance) request).getSkyWalkingDynamicField() : null;
    }

    @Override
    public void beforeMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
    }

    @Override
    public Object afterMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) {
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance target, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }

    /** StandardContextValve.invoke：此时自带插件的 span 已经创建。异步请求会再次进入，沿用第一次的记录。 */
    public static class Start extends HttpInterceptor {
        @Override
        public void beforeMethod(EnhancedInstance valve, Method method, Object[] arguments, Class<?>[] types,
                                 MethodInterceptResult result) {
            Request request = ((org.apache.catalina.connector.Request) arguments[0]).getCoyoteRequest();
            if (ValueLog.isEnabled() && exchange(request) == null) {
                ((EnhancedInstance) (Object) request).setSkyWalkingDynamicField(new HttpExchange());
            }
        }
    }

    /** coyote.Request.doRead */
    public static class Read extends HttpInterceptor {
        @Override
        public Object afterMethod(EnhancedInstance request, Method method, Object[] arguments, Class<?>[] types,
                                  Object ret) {
            HttpExchange exchange = exchange(request);
            ByteBuffer data = ((ApplicationBufferHandler) arguments[0]).getByteBuffer();
            if (exchange != null && ret instanceof Integer && (Integer) ret > 0 && data != null) {
                exchange.received((Request) (Object) request, data);
            }
            return ret;
        }
    }

    /** coyote.Response.doWrite */
    public static class Write extends HttpInterceptor {
        @Override
        public void beforeMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                                 MethodInterceptResult result) {
            Response response = (Response) (Object) target;
            HttpExchange exchange = exchange(response.getRequest());
            if (exchange != null) {
                exchange.sent(response, (ByteBuffer) arguments[0]);
            }
        }
    }

    /** connector.Request.recycle：响应已经写完，请求的内容还没有清空。 */
    public static class Finish extends HttpInterceptor {
        @Override
        public void beforeMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                                 MethodInterceptResult result) {
            Request request = ((org.apache.catalina.connector.Request) (Object) target).getCoyoteRequest();
            HttpExchange exchange = exchange(request);
            if (exchange != null) {
                ((EnhancedInstance) (Object) request).setSkyWalkingDynamicField(null);
                exchange.finish(request);
            }
        }
    }
}
