package com.example.apm.valuelog;

import com.mongodb.event.CommandFailedEvent;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import com.mongodb.event.CommandSucceededEvent;
import org.bson.BsonValue;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 驱动保证每个 started 事件都对应一个 succeeded 或 failed 事件，认证命令的内容由驱动自行抹去。 */
final class MongoValueListener implements CommandListener {
    private static final class Pending {
        private final ValueLog log = new ValueLog("MongoDB");
        private final String command;

        /** 集合名是敏感的，里面的字段名不一定看得出来，因此整条遮盖。 */
        private final boolean sensitive;

        private Pending(CommandStartedEvent event) {
            BsonValue collection = event.getCommand().get(event.getCommandName());
            sensitive = collection != null && collection.isString()
                && Masker.INSTANCE.isSensitive(collection.asString().getValue());
            // 命令文档在回调返回后失效，必须立即转成文本
            command = sensitive ? Masker.MASK : Masker.INSTANCE.text(event.getCommand().toJson());
        }
    }

    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();

    @Override
    public void commandStarted(CommandStartedEvent event) {
        pending.put(event.getRequestId(), new Pending(event));
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        finish(event.getRequestId(), event.getCommandName(), () -> Masker.INSTANCE.text(event.getResponse().toJson()));
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        finish(event.getRequestId(), event.getCommandName(), () -> Masker.INSTANCE.error(event.getThrowable()));
    }

    private void finish(int requestId, String name, Supplier<String> output) {
        Pending call = pending.remove(requestId);
        if (call != null) {
            call.log.finish(name, () -> call.command, call.sensitive ? () -> Masker.MASK : output);
        }
    }
}
