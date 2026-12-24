package com.example.apm.valuelog;

import com.mongodb.event.CommandListener;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 驱动创建客户端时会读取监听器列表，在这里追加一个，同步和响应式客户端都适用。 */
public class MongoSettingsInterceptor implements InstanceMethodsAroundInterceptor {
    private static final CommandListener LISTENER = new MongoValueListener();

    @Override
    public void beforeMethod(EnhancedInstance settings, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object afterMethod(EnhancedInstance settings, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) {
        List<CommandListener> listeners = (List<CommandListener>) ret;
        if (!ValueLog.isEnabled() || listeners == null || listeners.contains(LISTENER)) {
            return ret;
        }
        List<CommandListener> extended = new ArrayList<>(listeners);
        extended.add(LISTENER);
        return Collections.unmodifiableList(extended);
    }

    @Override
    public void handleMethodException(EnhancedInstance settings, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
