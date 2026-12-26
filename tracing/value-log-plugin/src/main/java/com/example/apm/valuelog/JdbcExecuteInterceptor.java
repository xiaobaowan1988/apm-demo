package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import com.mysql.cj.QueryBindings;
import com.mysql.cj.jdbc.ClientPreparedStatement;
import com.mysql.cj.protocol.Resultset;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceMethodsAroundInterceptor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.MethodInterceptResult;

import java.lang.reflect.Method;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** 拦截的方法会嵌套（executeBatchInternal -> executeInternal -> execSQL），用深度计数保证只记录最外层。 */
public class JdbcExecuteInterceptor implements InstanceMethodsAroundInterceptor {
    private static final class Frame {
        private int depth;
        private JdbcCall call;
        /** 批量执行的各组参数，执行完驱动就会清空，所以先留一份。 */
        private List<Object> batch;
    }

    private static final ThreadLocal<Frame> FRAME = ThreadLocal.withInitial(Frame::new);

    @Override
    public void beforeMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                             MethodInterceptResult result) {
        if (AfterUpdate.isActive()) {
            return;
        }
        Frame frame = FRAME.get();
        if (frame.depth++ == 0) {
            frame.call = ValueLog.isEnabled() ? new JdbcCall() : null;
            if (frame.call != null && method.getName().equals("executeBatchInternal")) {
                List<Object> batch = ((ClientPreparedStatement) target).getQuery().getBatchedArgs();
                frame.batch = batch == null ? null : new ArrayList<>(batch);
            }
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance target, Method method, Object[] arguments, Class<?>[] types,
                              Object ret) throws Throwable {
        if (AfterUpdate.isActive()) {
            return ret;
        }
        Frame frame = FRAME.get();
        if (--frame.depth > 0) {
            return ret;
        }
        FRAME.remove();
        JdbcCall call = frame.call;
        if (call == null) {
            return ret;
        }
        call.log.stop();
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
            call.finish(Masker.INSTANCE.error(call.error));
        } else if (ret instanceof Resultset) {
            Resultset result = (Resultset) ret;
            if (result.hasRows()) {
                call.attachTo(result);
            } else {
                call.finish("affected " + result.getUpdateCount() + afterUpdate(target, arguments, result));
            }
        } else if (method.getName().equals("addBatch")) {
            call.finish("queued");
        } else {
            // 各行的参数已在 addBatch 时记录
            call.finish("batch affected " + ValueFormat.format(ret)
                + afterBatch((ClientPreparedStatement) target, frame.batch, ret));
        }
        return ret;
    }

    private static String afterUpdate(EnhancedInstance target, Object[] arguments, Resultset result)
        throws SQLException {
        if (target instanceof ClientPreparedStatement) {
            ClientPreparedStatement statement = (ClientPreparedStatement) target;
            return AfterUpdate.isEnabled(statement.getPreparedSql()) ? AfterUpdate.read(statement.getConnection(),
                statement.getPreparedSql(), statement.getQueryBindings(), result.getUpdateCount()) : "";
        }
        String sql = (String) arguments[1];
        if (!AfterUpdate.isEnabled(sql) || !(result instanceof ResultSet)) {
            return "";
        }
        Statement statement = ((ResultSet) result).getStatement();
        return statement == null ? "" : AfterUpdate.read(statement.getConnection(), sql, null,
            result.getUpdateCount());
    }

    /** 逐组查询的是整批执行完之后的值，多组参数更新同一行时，看到的都是最终结果。 */
    private static String afterBatch(ClientPreparedStatement statement, List<Object> batch, Object ret)
        throws SQLException {
        if (batch == null || !(ret instanceof long[]) || !AfterUpdate.isEnabled(statement.getPreparedSql())) {
            return "";
        }
        long[] affected = (long[]) ret;
        if (batch.size() > Plugin.ValueLog.AFTER_UPDATE_ROWS || batch.size() != affected.length) {
            return " after=<not captured: too many rows>";
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < affected.length; i++) {
            if (batch.get(i) instanceof QueryBindings) {
                text.append(AfterUpdate.read(statement.getConnection(), statement.getPreparedSql(),
                    (QueryBindings) batch.get(i), affected[i]));
            }
        }
        return text.toString();
    }

    @Override
    public void handleMethodException(EnhancedInstance target, Method method, Object[] arguments,
                                      Class<?>[] types, Throwable t) {
        if (AfterUpdate.isActive()) {
            return;
        }
        JdbcCall call = FRAME.get().call;
        if (call != null) {
            call.error = t;
        }
    }
}
