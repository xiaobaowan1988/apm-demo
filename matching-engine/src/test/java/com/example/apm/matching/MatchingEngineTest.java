package com.example.apm.matching;

import com.example.apm.common.Protocol.ExecutionReport;
import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.Side;
import org.agrona.ExpandableArrayBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MatchingEngineTest {
    private final ExpandableArrayBuffer in = new ExpandableArrayBuffer();
    private final ExpandableArrayBuffer out = new ExpandableArrayBuffer();

    private static MatchingEngine newEngine() {
        return new MatchingEngine();
    }

    private void submit(MatchingEngine engine, long orderId, Side side, long price, long qty, String trailer) {
        int length = NewOrder.encode(in, orderId, orderId, 1, side, price, qty);
        in.putStringWithoutLengthAscii(length, trailer);
        engine.process(in, 0, out);
    }

    private long trade(int index, int field) {
        return out.getLong(ExecutionReport.TRADES + index * ExecutionReport.TRADE_LENGTH + field * Long.BYTES);
    }

    @Test
    void matchesByPriceThenTimeAndRestsRemainder() {
        MatchingEngine engine = newEngine();
        submit(engine, 1, Side.SELL, 101, 5, "");
        submit(engine, 2, Side.SELL, 100, 5, "");
        submit(engine, 3, Side.SELL, 100, 5, "");
        submit(engine, 4, Side.BUY, 101, 18, "");

        assertEquals(3, out.getInt(ExecutionReport.TRADE_COUNT));
        assertEquals(2, trade(0, 1));
        assertEquals(3, trade(1, 1));
        assertEquals(1, trade(2, 1));
        assertEquals(101, trade(2, 2));
        assertEquals(3, out.getLong(ExecutionReport.REMAINING));

        submit(engine, 5, Side.SELL, 101, 3, "");
        assertEquals(4, trade(0, 1));
        assertEquals(0, out.getLong(ExecutionReport.REMAINING));
    }

    @Test
    void doesNotCrossWorsePrice() {
        MatchingEngine engine = newEngine();
        submit(engine, 1, Side.SELL, 101, 5, "");
        submit(engine, 2, Side.BUY, 100, 5, "");
        assertEquals(0, out.getInt(ExecutionReport.TRADE_COUNT));
        assertEquals(5, out.getLong(ExecutionReport.REMAINING));
    }

    @Test
    void snapshotRestoresBookAndTradeSequence() {
        MatchingEngine original = newEngine();
        submit(original, 1, Side.SELL, 100, 5, "");
        submit(original, 2, Side.SELL, 100, 5, "");
        submit(original, 3, Side.BUY, 100, 2, "");

        MatchingEngine restored = newEngine();
        original.writeSnapshot((buffer, length) -> restored.readSnapshotRecord(buffer, 0));

        submit(restored, 4, Side.BUY, 100, 8, "");
        assertEquals(2, out.getInt(ExecutionReport.TRADE_COUNT));
        assertEquals(2, trade(0, 0));
        assertEquals(1, trade(0, 1));
        assertEquals(3, trade(0, 3));
        assertEquals(2, trade(1, 1));
    }

    @Test
    void trailingBytesDoNotAffectResult() {
        MatchingEngine extended = newEngine();
        MatchingEngine plain = newEngine();
        submit(extended, 1, Side.SELL, 100, 5, "unknown field");
        submit(plain, 1, Side.SELL, 100, 5, "");
        submit(extended, 2, Side.BUY, 100, 3, "another field");
        byte[] first = out.byteArray().clone();
        submit(plain, 2, Side.BUY, 100, 3, "");
        assertArrayEquals(first, out.byteArray());
    }
}
