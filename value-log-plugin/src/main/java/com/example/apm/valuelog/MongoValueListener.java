package com.example.apm.valuelog;

import com.mongodb.event.CommandFailedEvent;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import com.mongodb.event.CommandSucceededEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 驱动保证每个 started 事件都对应一个 succeeded 或 failed 事件，认证命令的内容由驱动自行抹去。 */
final class MongoValueListener implements CommandListener {
    private static final class Pending {
        private final ValueLog log = new ValueLog("MongoDB");
        private final String command;

        private Pending(String command) {
            this.command = command;
        }
    }

    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();

    @Override
    public void commandStarted(CommandStartedEvent event) {
        // 命令文档在回调返回后失效，必须立即转成文本
        pending.put(event.getRequestId(), new Pending(event.getCommand().toJson()));
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        finish(event.getRequestId(), event.getCommandName(), () -> event.getResponse().toJson());
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        finish(event.getRequestId(), event.getCommandName(), () -> "ERROR " + event.getThrowable());
    }

    private void finish(int requestId, String name, Supplier<Object> output) {
        Pending call = pending.remove(requestId);
        if (call != null) {
            call.log.finish(name, () -> call.command, output);
        }
    }
}
