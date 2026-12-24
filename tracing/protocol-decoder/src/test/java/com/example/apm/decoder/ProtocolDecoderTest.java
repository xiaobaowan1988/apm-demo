package com.example.apm.decoder;

import com.example.apm.common.Protocol.ExecutionReport;
import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.Protocol.Signal;
import com.example.apm.common.Protocol.TradeTick;
import com.example.apm.common.Side;
import org.agrona.ExpandableArrayBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProtocolDecoderTest {
    private static final int OFFSET = 32;
    private final ExpandableArrayBuffer message = new ExpandableArrayBuffer();
    private final ExpandableArrayBuffer framed = new ExpandableArrayBuffer();

    /** 真实消息前面有会话头，解码器必须正确处理非零偏移。 */
    private String describe(int length) {
        framed.putBytes(OFFSET, message, 0, length);
        return ProtocolDecoder.describe(framed, OFFSET, length);
    }

    @Test
    void describesRequests() {
        int length = NewOrder.encode(message, 7, 42, 1, Side.SELL, 100, 5);
        assertEquals("NewOrder{correlationId=7, orderId=42, symbol=BTC-USDT, side=SELL, price=100, qty=5}",
            describe(length));
        assertEquals(7, ProtocolDecoder.correlationId(framed, OFFSET, length));

        length = TradeTick.encode(message, 8, 3, 2, 100, 5, true);
        assertEquals("TradeTick{correlationId=8, tradeId=3, symbol=ETH-USDT, price=100, qty=5, fromStrategy=true}",
            describe(length));
    }

    @Test
    void describesResponses() {
        ExecutionReport.encodeHeader(message, 7, 42);
        ExecutionReport.encodeTrade(message, 0, 1, 40, 100, 2);
        ExecutionReport.encodeTrade(message, 1, 2, 41, 101, 3);
        int length = ExecutionReport.encodeResult(message, 4, 2);
        assertEquals("ExecutionReport{correlationId=7, orderId=42, remaining=4, trades=["
            + "{tradeId=1, makerOrderId=40, price=100, qty=2}, {tradeId=2, makerOrderId=41, price=101, qty=3}]}",
            describe(length));
        assertEquals("Signal{correlationId=9, side=BUY, price=100, qty=5}",
            describe(Signal.encode(message, 9, Side.BUY, 100, 5)));
    }
}
