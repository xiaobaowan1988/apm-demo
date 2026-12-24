package com.example.apm.common;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

import static org.agrona.BitUtil.SIZE_OF_BYTE;
import static org.agrona.BitUtil.SIZE_OF_INT;
import static org.agrona.BitUtil.SIZE_OF_LONG;
import static org.agrona.BitUtil.SIZE_OF_SHORT;

/**
 * Aeron 上的二进制协议。价格、数量都是定点整数。
 *
 * <p>所有消息以 {@code [int type][long correlationId]} 开头。进入集群的消息以
 * {@code [short traceLength][sw8 ascii]} 结尾：追踪上下文随消息进入 Raft 日志，但它只是
 * 不透明的附加数据，<b>业务状态绝不能依赖它</b>，否则会破坏状态机的确定性。
 * traceLength 为 0 表示该请求没有被采样。
 */
public final class Protocol {
    public static final int NEW_ORDER = 1;
    public static final int EXECUTION_REPORT = 2;
    public static final int TRADE_TICK = 3;
    public static final int SIGNAL = 4;

    public static final int TYPE_OFFSET = 0;
    public static final int CORRELATION_ID_OFFSET = SIZE_OF_INT;
    private static final int BODY_OFFSET = CORRELATION_ID_OFFSET + SIZE_OF_LONG;

    private Protocol() {
    }

    public static int type(DirectBuffer buffer, int offset) {
        return buffer.getInt(offset + TYPE_OFFSET);
    }

    public static long correlationId(DirectBuffer buffer, int offset) {
        return buffer.getLong(offset + CORRELATION_ID_OFFSET);
    }

    private static int putHeader(MutableDirectBuffer buffer, int type, long correlationId) {
        buffer.putInt(TYPE_OFFSET, type);
        buffer.putLong(CORRELATION_ID_OFFSET, correlationId);
        return BODY_OFFSET;
    }

    private static int putTrace(MutableDirectBuffer buffer, int index, String sw8) {
        buffer.putShort(index, (short) sw8.length());
        return index + SIZE_OF_SHORT + buffer.putStringWithoutLengthAscii(index + SIZE_OF_SHORT, sw8);
    }

    /** 网关 -> 撮合。 */
    public static final class NewOrder {
        public static final int ORDER_ID = BODY_OFFSET;
        public static final int PRICE = ORDER_ID + SIZE_OF_LONG;
        public static final int QTY = PRICE + SIZE_OF_LONG;
        public static final int SYMBOL_ID = QTY + SIZE_OF_LONG;
        public static final int SIDE = SYMBOL_ID + SIZE_OF_INT;
        public static final int TRACE_LENGTH = SIDE + SIZE_OF_BYTE;
        public static final int TRACE = TRACE_LENGTH + SIZE_OF_SHORT;

        private NewOrder() {
        }

        public static int encode(MutableDirectBuffer buffer, long correlationId, long orderId, int symbolId,
                                 Side side, long price, long qty, String sw8) {
            putHeader(buffer, NEW_ORDER, correlationId);
            buffer.putLong(ORDER_ID, orderId);
            buffer.putLong(PRICE, price);
            buffer.putLong(QTY, qty);
            buffer.putInt(SYMBOL_ID, symbolId);
            buffer.putByte(SIDE, side.code());
            return putTrace(buffer, TRACE_LENGTH, sw8);
        }
    }

    /** 撮合 -> 网关，尾部是变长的成交列表。 */
    public static final class ExecutionReport {
        public static final int ORDER_ID = BODY_OFFSET;
        public static final int REMAINING = ORDER_ID + SIZE_OF_LONG;
        public static final int TRADE_COUNT = REMAINING + SIZE_OF_LONG;
        public static final int TRADES = TRADE_COUNT + SIZE_OF_INT;
        public static final int TRADE_LENGTH = 4 * SIZE_OF_LONG;

        private ExecutionReport() {
        }

        public static void encodeHeader(MutableDirectBuffer buffer, long correlationId, long orderId) {
            putHeader(buffer, EXECUTION_REPORT, correlationId);
            buffer.putLong(ORDER_ID, orderId);
        }

        public static void encodeTrade(MutableDirectBuffer buffer, int index, long tradeId, long makerOrderId,
                                       long price, long qty) {
            int offset = TRADES + index * TRADE_LENGTH;
            buffer.putLong(offset, tradeId);
            buffer.putLong(offset + SIZE_OF_LONG, makerOrderId);
            buffer.putLong(offset + 2 * SIZE_OF_LONG, price);
            buffer.putLong(offset + 3 * SIZE_OF_LONG, qty);
        }

        public static int encodeResult(MutableDirectBuffer buffer, long remaining, int tradeCount) {
            buffer.putLong(REMAINING, remaining);
            buffer.putInt(TRADE_COUNT, tradeCount);
            return TRADES + tradeCount * TRADE_LENGTH;
        }
    }

    /** 策略网关 -> 策略引擎。 */
    public static final class TradeTick {
        public static final int TRADE_ID = BODY_OFFSET;
        public static final int PRICE = TRADE_ID + SIZE_OF_LONG;
        public static final int QTY = PRICE + SIZE_OF_LONG;
        public static final int SYMBOL_ID = QTY + SIZE_OF_LONG;
        /** 1 表示成交由策略自己的订单产生，策略不能对它再次发出信号，否则会自激。 */
        public static final int FROM_STRATEGY = SYMBOL_ID + SIZE_OF_INT;
        public static final int TRACE_LENGTH = FROM_STRATEGY + SIZE_OF_BYTE;
        public static final int TRACE = TRACE_LENGTH + SIZE_OF_SHORT;

        private TradeTick() {
        }

        public static int encode(MutableDirectBuffer buffer, long correlationId, long tradeId, int symbolId,
                                 long price, long qty, boolean fromStrategy, String sw8) {
            putHeader(buffer, TRADE_TICK, correlationId);
            buffer.putLong(TRADE_ID, tradeId);
            buffer.putLong(PRICE, price);
            buffer.putLong(QTY, qty);
            buffer.putInt(SYMBOL_ID, symbolId);
            buffer.putByte(FROM_STRATEGY, (byte) (fromStrategy ? 1 : 0));
            return putTrace(buffer, TRACE_LENGTH, sw8);
        }
    }

    /** 策略引擎 -> 策略网关。qty 为 0 表示没有信号。 */
    public static final class Signal {
        public static final int PRICE = BODY_OFFSET;
        public static final int QTY = PRICE + SIZE_OF_LONG;
        public static final int SIDE = QTY + SIZE_OF_LONG;
        public static final int LENGTH = SIDE + SIZE_OF_BYTE;

        private Signal() {
        }

        public static int encode(MutableDirectBuffer buffer, long correlationId, Side side, long price, long qty) {
            putHeader(buffer, SIGNAL, correlationId);
            buffer.putLong(PRICE, price);
            buffer.putLong(QTY, qty);
            buffer.putByte(SIDE, side.code());
            return LENGTH;
        }
    }
}
