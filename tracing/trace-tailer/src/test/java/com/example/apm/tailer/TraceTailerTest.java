package com.example.apm.tailer;

import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.Side;
import com.example.apm.tailer.ClusterLogReader.Source;
import org.agrona.ExpandableArrayBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TraceTailerTest {
    private final ExpandableArrayBuffer buffer = new ExpandableArrayBuffer();

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private EngineSegment segment(String sw8) {
        int length = NewOrder.encode(buffer, 7, 42, 1, Side.SELL, 100, 5);
        if (!sw8.isEmpty()) {
            length += buffer.putStringWithoutLengthAscii(length, sw8);
            buffer.putShort(length, (short) sw8.length());
            buffer.putInt(length + 2, 0x38575340);
            length += 6;
        }
        return EngineSegment.of("matching-engine", 704, 1_700_000_000_123_456_789L, 3, buffer, 0, length);
    }

    @Test
    void convertsMessageToSegment() {
        EngineSegment segment = segment(String.join("-", "1", base64("trace"), base64("parent"), "4",
            base64("order-service"), base64("pod-1"), base64("/orders"), base64("10.0.0.1:9002")));
        Map<String, Object> span = segment.spans().getFirst();
        Map<?, ?> ref = (Map<?, ?>) ((List<?>) span.get("refs")).getFirst();

        assertEquals("trace", segment.traceId());
        assertEquals("Aeron/matching/NewOrder", span.get("operationName"));
        assertEquals(1_700_000_000_123L, span.get("startTime"));
        assertEquals("parent", ref.get("parentTraceSegmentId"));
        assertEquals(4, ref.get("parentSpanId"));
        assertEquals("order-service", ref.get("parentService"));
        assertEquals("10.0.0.1:9002", ref.get("networkAddressUsedAtPeer"));
    }

    @Test
    void skipsUnsampledAndRejectsMalformed() {
        assertNull(segment(""));
        assertThrows(IllegalArgumentException.class, () -> segment("1-abc"));
    }

    @Test
    void readsOnlyWhatMajorityHasRecorded() {
        Source ahead = new Source("a", null, 300);
        Source middle = new Source("b", null, 200);
        Source behind = new Source("c", null, 100);
        assertEquals(middle, ClusterLogReader.select(List.of(ahead, behind, middle), 3));
        assertEquals(behind, ClusterLogReader.select(List.of(ahead, behind), 3));
        assertNull(ClusterLogReader.select(List.of(ahead), 3));
        assertEquals(ahead, ClusterLogReader.select(List.of(ahead), 1));
    }

    @Test
    void checkpointSurvivesRestart(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("state/checkpoint");
        assertEquals(Checkpoint.NONE, new Checkpoint(file).load());
        new Checkpoint(file).save(1);
        new Checkpoint(file).save(2944);
        assertEquals(2944, new Checkpoint(file).load());
    }
}
