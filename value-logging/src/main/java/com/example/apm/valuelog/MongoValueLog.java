package com.example.apm.valuelog;

import com.mongodb.event.CommandFailedEvent;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import com.mongodb.event.CommandSucceededEvent;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 记录 MongoDB 命令的完整内容和响应。同步驱动的回调都在调用线程上执行。 */
final class MongoValueLog implements CommandListener {
    private final ValueLogger logger;
    /** 命令文档在回调返回后会失效，因此开始时就要转成文本。 */
    private final ThreadLocal<String> command = new ThreadLocal<>();

    MongoValueLog(ValueLogger logger) {
        this.logger = logger;
    }

    @Override
    public void commandStarted(CommandStartedEvent event) {
        try {
            command.set(event.getDatabaseName() + " " + event.getCommand().toJson());
        } catch (RuntimeException e) {
            command.set("<unreadable: " + e + ">");
        }
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        finish(event.getCommandName(), event.getElapsedTime(TimeUnit.NANOSECONDS), () -> event.getResponse().toJson());
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        finish(event.getCommandName(), event.getElapsedTime(TimeUnit.NANOSECONDS),
            () -> "ERROR " + event.getThrowable());
    }

    private void finish(String name, long elapsedNs, Supplier<Object> result) {
        String input = command.get();
        command.remove();
        logger.log("MongoDB", name, input, System.nanoTime() - elapsedNs, result);
    }
}
