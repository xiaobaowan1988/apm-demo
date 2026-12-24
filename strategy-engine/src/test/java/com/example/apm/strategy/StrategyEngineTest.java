package com.example.apm.strategy;

import com.example.apm.common.EngineTracer;
import com.example.apm.common.Protocol.Signal;
import com.example.apm.common.Protocol.TradeTick;
import com.example.apm.common.Side;
import org.agrona.ExpandableArrayBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StrategyEngineTest {
    private final ExpandableArrayBuffer in = new ExpandableArrayBuffer();
    private final ExpandableArrayBuffer out = new ExpandableArrayBuffer();
    private final StrategyEngine engine = new StrategyEngine(new EngineTracer("test", "id", "out"));

    private long signalQty(StrategyEngine target, long price, boolean fromStrategy) {
        TradeTick.encode(in, 1, 1, 1, price, 7, fromStrategy, "");
        target.process(in, 0, out);
        return out.getLong(Signal.QTY);
    }

    @Test
    void signalsAgainstLargeMoves() {
        assertEquals(0, signalQty(engine, 10_000, false));
        assertEquals(0, signalQty(engine, 10_050, false));
        assertEquals(7, signalQty(engine, 10_300, false));
        assertEquals(Side.SELL, Side.of(out.getByte(Signal.SIDE)));
        assertEquals(7, signalQty(engine, 9_000, false));
        assertEquals(Side.BUY, Side.of(out.getByte(Signal.SIDE)));
    }

    @Test
    void ignoresItsOwnTrades() {
        signalQty(engine, 10_000, false);
        assertEquals(0, signalQty(engine, 12_000, true));
    }

    @Test
    void snapshotRestoresAverage() {
        signalQty(engine, 10_000, false);
        StrategyEngine restored = new StrategyEngine(new EngineTracer("test", "id", "out"));
        engine.writeSnapshot((buffer, length) -> restored.readSnapshotRecord(buffer, 0));
        assertEquals(7, signalQty(restored, 10_300, false));
    }
}
