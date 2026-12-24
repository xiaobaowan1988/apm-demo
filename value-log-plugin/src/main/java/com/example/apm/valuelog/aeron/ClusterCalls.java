package com.example.apm.valuelog.aeron;

import org.agrona.DirectBuffer;
import org.apache.skywalking.apm.agent.core.logging.api.ILog;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 进行中的集群调用：发送前按消息缓冲区查找，发送后按会话和关联 ID 查找。 */
final class ClusterCalls {
    private static final ILog LOG = LogManager.getLogger(ClusterCalls.class);

    private static final Map<BufferKey, ClusterCall> UNSENT = new ConcurrentHashMap<>();
    private static final Map<String, ClusterCall> AWAITING_REPLY = new ConcurrentHashMap<>();

    static {
        Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "aeron-trace-reaper");
            thread.setDaemon(true);
            return thread;
        }).scheduleWithFixedDelay(ClusterCalls::abandonExpired, 1, 1, TimeUnit.SECONDS);
    }

    private ClusterCalls() {
    }

    /** Agrona 缓冲区的 equals 比较内容，这里需要比较对象本身。 */
    private static final class BufferKey {
        private final DirectBuffer buffer;

        BufferKey(DirectBuffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(buffer);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof BufferKey && ((BufferKey) other).buffer == buffer;
        }
    }

    static void addUnsent(DirectBuffer buffer, ClusterCall call) {
        ClusterCall previous = UNSENT.put(new BufferKey(buffer), call);
        if (previous != null) {
            previous.abandon(false);
        }
    }

    static ClusterCall unsent(DirectBuffer buffer) {
        return UNSENT.get(new BufferKey(buffer));
    }

    static void removeUnsent(DirectBuffer buffer) {
        UNSENT.remove(new BufferKey(buffer));
    }

    static void addAwaitingReply(long sessionId, long correlationId, ClusterCall call) {
        ClusterCall previous = AWAITING_REPLY.put(sessionId + ":" + correlationId, call);
        if (previous != null && previous != call) {
            previous.abandon(true);
        }
    }

    static ClusterCall removeAwaitingReply(long sessionId, long correlationId) {
        return AWAITING_REPLY.remove(sessionId + ":" + correlationId);
    }

    private static void abandonExpired() {
        try {
            abandonExpired(UNSENT, false);
            abandonExpired(AWAITING_REPLY, true);
        } catch (Throwable e) {
            LOG.error(e, "failed to finish expired cluster calls");
        }
    }

    private static void abandonExpired(Map<?, ClusterCall> calls, boolean sent) {
        long nowNs = System.nanoTime();
        for (Iterator<ClusterCall> it = calls.values().iterator(); it.hasNext(); ) {
            ClusterCall call = it.next();
            if (call.isExpired(nowNs)) {
                it.remove();
                call.abandon(sent);
            }
        }
    }
}
