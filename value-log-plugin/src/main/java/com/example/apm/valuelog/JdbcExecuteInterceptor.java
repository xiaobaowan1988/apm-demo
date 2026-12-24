package com.example.apm.valuelog;

import com.mysql.cj.jdbc.ClientPreparedStatement;
import com.mysql.cj.protocol.Resultset;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;

/** 拦截的方法会嵌套（executeBatchInternal -> executeInternal -> execSQL），用深度计数保证只记录最外层。 */
public class JdbcExecuteInterceptor implements InstanceMethodsAroundInterceptor {
    private static final class Frame {
        private int depth;
        private JdbcCall call;
    }

    private static final ThreadLocal<Frame> FRAME = ThreadLocal.withInitial(Frame::new);

    @Override
    public void beforeMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
        Frame frame = FRAME.get();
        if (frame.depth++ == 0) {
            frame.call = ValueLog.isEnabled() ? new JdbcCall() : null;
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) throws Throwable {
        Frame frame = FRAME.get();
        if (--frame.depth > 0) {
            return ret;
        }
        FRAME.remove();
        JdbcCall call = frame.call;
        if (call == null) {
            return ret;
        }
        if (method.getName().equals("execSQL")) {
            String sql = (String) arguments[1];
            // 驱动切换事务模式时的命令，没有业务含义
            if (sql == null || sql.startsWith("SET autocommit")) {
                return ret;
            }
            call.describe(sql);
        } else {
            call.describe((ClientPreparedStatement) target);
        }

        if (call.error != null) {
            call.finish("ERROR " + call.error);
        } else if (ret instanceof Resultset) {
            Resultset result = (Resultset) ret;
            if (result.hasRows()) {
                call.attachTo(result);
            } else {
                call.finish("affected " + result.getUpdateCount());
            }
        } else if (method.getName().equals("addBatch")) {
            call.finish("queued");
        } else {
            // 各行的参数已在 addBatch 时记录
            call.finish("batch affected " + ValueFormat.format(ret));
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance target, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
        JdbcCall call = FRAME.get().call;
        if (call != null) {
            call.error = t;
        }
    }
}
