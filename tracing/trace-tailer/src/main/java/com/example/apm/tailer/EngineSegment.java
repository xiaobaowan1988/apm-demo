package com.example.apm.tailer;

import com.example.apm.clusterlog.TraceTrailer;
import com.example.apm.common.Protocol;
import com.example.apm.decoder.ProtocolDecoder;
import org.agrona.DirectBuffer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 把一条日志消息转成 SkyWalking Trace Data Protocol v3 的 segment，字段名由该协议规定。 */
record EngineSegment(String traceId, String traceSegmentId, String service, String serviceInstance,
                     List<Map<String, Object>> spans) {
    /** 日志是整个集群的，不属于某个节点。 */
    private static final String INSTANCE = "raft-log";
    private static final int SW8_FIELDS = 8;

    /** 没有携带 trace 上下文（例如未采样）时返回 null。 */
    static EngineSegment of(String service, long position, long timestampNs, long sessionId,
                            DirectBuffer buffer, int offset, int length) {
        String sw8 = TraceTrailer.read(buffer, offset, length);
        if (sw8.isEmpty()) {
            return null;
        }
        String[] parent = sw8.split("-");
        if (parent.length != SW8_FIELDS) {
            throw new IllegalArgumentException("malformed sw8: " + sw8);
        }
        String traceId = decode(parent[1]);
        long timeMs = TimeUnit.NANOSECONDS.toMillis(timestampNs);

        Map<String, Object> ref = Map.of(
            "refType", "CrossProcess",
            "traceId", traceId,
            "parentTraceSegmentId", decode(parent[2]),
            "parentSpanId", Integer.parseInt(parent[3]),
            "parentService", decode(parent[4]),
            "parentServiceInstance", decode(parent[5]),
            "parentEndpoint", decode(parent[6]),
            "networkAddressUsedAtPeer", decode(parent[7]));
        Map<String, Object> span = Map.ofEntries(
            Map.entry("spanId", 0),
            Map.entry("parentSpanId", -1),
            Map.entry("operationName", operation(Protocol.type(buffer, offset))),
            Map.entry("spanType", "Entry"),
            Map.entry("spanLayer", "Unknown"),
            Map.entry("componentId", 0),
            Map.entry("isError", false),
            // 日志里只有写入时间，没有处理耗时，因此起止时间相同
            Map.entry("startTime", timeMs),
            Map.entry("endTime", timeMs),
            Map.entry("refs", List.of(ref)),
            Map.entry("tags", List.of(
                tag("cluster.log_time", Instant.ofEpochSecond(0, timestampNs).toString()),
                tag("cluster.log_position", Long.toString(position)),
                tag("cluster.session_id", Long.toString(sessionId)),
                tag("message", ProtocolDecoder.describe(buffer, offset, length)))));
        // 由日志位置决定，便于和日志对照。注意 OAP 不会按它去重
        String segmentId = service + "." + position + "." + timestampNs;
        return new EngineSegment(traceId, segmentId, service, INSTANCE, List.of(span));
    }

    private static String operation(int messageType) {
        return switch (messageType) {
            case Protocol.NEW_ORDER -> "Aeron/matching/NewOrder";
            case Protocol.TRADE_TICK -> "Aeron/strategy/TradeTick";
            default -> "Aeron/unknown/" + messageType;
        };
    }

    private static Map<String, String> tag(String key, String value) {
        return Map.of("key", key, "value", value);
    }

    private static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }
}
