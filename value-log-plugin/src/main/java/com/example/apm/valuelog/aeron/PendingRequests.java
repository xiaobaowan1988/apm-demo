package com.example.apm.valuelog.aeron;

import com.example.apm.valuelog.ValueLog;

import java.util.LinkedHashMap;
import java.util.Map;

/** 已发送、等待回报的请求。响应里没有 trace 上下文，靠它找回。容量有限，没有回报的请求最终会被淘汰。 */
final class PendingRequests {
    private static final int CAPACITY = 10_000;

    private static final Map<String, ValueLog> REQUESTS = new LinkedHashMap<String, ValueLog>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ValueLog> eldest) {
            return size() > CAPACITY;
        }
    };

    private PendingRequests() {
    }

    static void put(long sessionId, long correlationId, ValueLog log) {
        synchronized (REQUESTS) {
            REQUESTS.put(sessionId + ":" + correlationId, log);
        }
    }

    static ValueLog remove(long sessionId, long correlationId) {
        synchronized (REQUESTS) {
            return REQUESTS.remove(sessionId + ":" + correlationId);
        }
    }
}
