package com.example.apm.matching;

import com.example.apm.common.AbstractEngine;
import com.example.apm.common.ClusterNode;
import com.example.apm.common.EngineTracer;
import com.example.apm.common.Protocol;
import com.example.apm.common.Protocol.ExecutionReport;
import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.Side;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.TreeMap;

/** 运行在 Aeron Cluster 中的撮合引擎。 */
public final class MatchingEngine extends AbstractEngine {
    // 快照记录：[byte kind]，META 后跟 nextTradeId，ORDER 后跟一笔挂单
    private static final byte SNAPSHOT_META = 0;
    private static final byte SNAPSHOT_ORDER = 1;

    private final TreeMap<Integer, OrderBook> books = new TreeMap<>();
    private long nextTradeId = 1;
    private int tradeCount;

    MatchingEngine(EngineTracer tracer) {
        super(Protocol.NEW_ORDER, NewOrder.TRACE_LENGTH, tracer);
    }

    @Override
    protected int process(DirectBuffer in, int offset, MutableDirectBuffer reply) {
        long orderId = in.getLong(offset + NewOrder.ORDER_ID);
        ExecutionReport.encodeHeader(reply, Protocol.correlationId(in, offset), orderId);
        tradeCount = 0;
        long remaining = book(in.getInt(offset + NewOrder.SYMBOL_ID)).match(
            orderId,
            Side.of(in.getByte(offset + NewOrder.SIDE)),
            in.getLong(offset + NewOrder.PRICE),
            in.getLong(offset + NewOrder.QTY),
            (makerOrderId, price, qty) ->
                ExecutionReport.encodeTrade(reply, tradeCount++, nextTradeId++, makerOrderId, price, qty));
        traceInfo(orderId, tradeCount);
        return ExecutionReport.encodeResult(reply, remaining, tradeCount);
    }

    private OrderBook book(int symbolId) {
        return books.computeIfAbsent(symbolId, id -> new OrderBook());
    }

    TreeMap<Integer, OrderBook> books() {
        return books;
    }

    @Override
    protected void writeSnapshot(SnapshotWriter writer) {
        MutableDirectBuffer buffer = new ExpandableArrayBuffer(64);
        buffer.putByte(0, SNAPSHOT_META);
        buffer.putLong(1, nextTradeId);
        writer.write(buffer, 9);
        books.forEach((symbolId, book) -> book.forEach((orderId, side, price, qty) -> {
            buffer.putByte(0, SNAPSHOT_ORDER);
            buffer.putInt(1, symbolId);
            buffer.putByte(5, side.code());
            buffer.putLong(6, orderId);
            buffer.putLong(14, price);
            buffer.putLong(22, qty);
            writer.write(buffer, 30);
        }));
    }

    @Override
    protected void readSnapshotRecord(DirectBuffer buffer, int offset) {
        if (buffer.getByte(offset) == SNAPSHOT_META) {
            nextTradeId = buffer.getLong(offset + 1);
        } else {
            book(buffer.getInt(offset + 1)).rest(
                buffer.getLong(offset + 6),
                Side.of(buffer.getByte(offset + 5)),
                buffer.getLong(offset + 14),
                buffer.getLong(offset + 22));
        }
    }

    public static void main(String[] args) {
        ClusterNode.run(new MatchingEngine(new EngineTracer("Aeron/matching/NewOrder", "order.id", "trades")));
    }
}
