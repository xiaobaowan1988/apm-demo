package com.example.apm.strategy;

import com.example.apm.common.AbstractEngine;
import com.example.apm.common.ClusterNode;
import com.example.apm.common.EngineTracer;
import com.example.apm.common.Protocol;
import com.example.apm.common.Protocol.Signal;
import com.example.apm.common.Protocol.TradeTick;
import com.example.apm.common.Side;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.TreeMap;

/**
 * 运行在 Aeron Cluster 中的均值回归策略：成交价偏离均线 1% 以上时反向下单。
 * 全部使用整数运算，避免浮点误差影响确定性。
 */
public final class StrategyEngine extends AbstractEngine {
    private static final int EMA_WEIGHT = 8;
    private static final int THRESHOLD_DIVISOR = 100;

    private final TreeMap<Integer, Long> emaBySymbol = new TreeMap<>();

    StrategyEngine(EngineTracer tracer) {
        super(Protocol.TRADE_TICK, TradeTick.TRACE_LENGTH, tracer);
    }

    @Override
    protected int process(DirectBuffer in, int offset, MutableDirectBuffer reply) {
        int symbolId = in.getInt(offset + TradeTick.SYMBOL_ID);
        long price = in.getLong(offset + TradeTick.PRICE);
        boolean fromStrategy = in.getByte(offset + TradeTick.FROM_STRATEGY) == 1;

        long ema = emaBySymbol.getOrDefault(symbolId, price);
        long deviation = price - ema;
        emaBySymbol.put(symbolId, ema + deviation / EMA_WEIGHT);

        boolean triggered = !fromStrategy && Math.abs(deviation) * THRESHOLD_DIVISOR >= ema;
        long qty = triggered ? in.getLong(offset + TradeTick.QTY) : 0;
        traceInfo(in.getLong(offset + TradeTick.TRADE_ID), triggered ? 1 : 0);
        return Signal.encode(reply, Protocol.correlationId(in, offset),
            deviation > 0 ? Side.SELL : Side.BUY, price, qty);
    }

    @Override
    protected void writeSnapshot(SnapshotWriter writer) {
        MutableDirectBuffer buffer = new ExpandableArrayBuffer(16);
        emaBySymbol.forEach((symbolId, ema) -> {
            buffer.putInt(0, symbolId);
            buffer.putLong(4, ema);
            writer.write(buffer, 12);
        });
    }

    @Override
    protected void readSnapshotRecord(DirectBuffer buffer, int offset) {
        emaBySymbol.put(buffer.getInt(offset), buffer.getLong(offset + 4));
    }

    public static void main(String[] args) {
        ClusterNode.run(new StrategyEngine(new EngineTracer("Aeron/strategy/TradeTick", "trade.id", "signals")));
    }
}
