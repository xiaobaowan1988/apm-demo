package com.example.apm.valuelog;

import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;
import java.sql.ResultSet;

/** 只收集业务代码实际读到的行，读完或关闭时输出一次，不会额外拉取数据。 */
public class JdbcResultSetInterceptor implements InstanceMethodsAroundInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance resultSet, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) throws Throwable {
        if (!ValueLog.isEnabled() || AfterUpdate.isActive()) {
            return;
        }
        if (method.getName().equals("next")) {
            JdbcCall.of(resultSet);
        } else if (resultSet.getSkyWalkingDynamicField() != null) {
            ((JdbcCall) resultSet.getSkyWalkingDynamicField()).finishRows();
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance resultSet, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) throws Throwable {
        JdbcCall call = (JdbcCall) resultSet.getSkyWalkingDynamicField();
        if (call != null && method.getName().equals("next")) {
            if (Boolean.TRUE.equals(ret)) {
                call.addRow((ResultSet) resultSet);
            } else {
                call.finishRows();
            }
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance resultSet, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
    }
}
