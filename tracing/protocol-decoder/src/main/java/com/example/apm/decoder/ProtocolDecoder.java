package com.example.apm.decoder;

import com.example.apm.common.Protocol;
import com.example.apm.common.Protocol.ExecutionReport;
import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.Protocol.Signal;
import com.example.apm.common.Protocol.TradeTick;
import com.example.apm.common.Side;
import com.example.apm.common.Symbols;
import org.agrona.DirectBuffer;

import java.util.StringJoiner;

/**
 * 把二进制消息转成可读文本，供日志查询工具和 value-log 插件使用。
 *
 * <p>打包时不包含协议类，放进 agent 的 plugins 目录后使用业务服务自己的那一份。业务协议变化后，本模块要重新编译。
 *
 * <p>插件通过反射按方法名和签名调用这两个静态方法（配置项 plugin.valuelog.aeron_decoder），修改时要同步。
 */
public final class ProtocolDecoder {
    private ProtocolDecoder() {
    }

    public static String describe(DirectBuffer buffer, int offset, int length) {
        String correlation = "correlationId=" + correlationId(buffer, offset, length);
        return switch (Protocol.type(buffer, offset)) {
            case Protocol.NEW_ORDER -> "NewOrder{" + correlation
                + ", orderId=" + buffer.getLong(offset + NewOrder.ORDER_ID)
                + ", symbol=" + Symbols.nameOf(buffer.getInt(offset + NewOrder.SYMBOL_ID))
                + ", side=" + Side.of(buffer.getByte(offset + NewOrder.SIDE))
                + ", price=" + buffer.getLong(offset + NewOrder.PRICE)
                + ", qty=" + buffer.getLong(offset + NewOrder.QTY) + "}";
            case Protocol.EXECUTION_REPORT -> "ExecutionReport{" + correlation
                + ", orderId=" + buffer.getLong(offset + ExecutionReport.ORDER_ID)
                + ", remaining=" + buffer.getLong(offset + ExecutionReport.REMAINING)
                + ", trades=" + trades(buffer, offset) + "}";
            case Protocol.TRADE_TICK -> "TradeTick{" + correlation
                + ", tradeId=" + buffer.getLong(offset + TradeTick.TRADE_ID)
                + ", symbol=" + Symbols.nameOf(buffer.getInt(offset + TradeTick.SYMBOL_ID))
                + ", price=" + buffer.getLong(offset + TradeTick.PRICE)
                + ", qty=" + buffer.getLong(offset + TradeTick.QTY)
                + ", fromStrategy=" + (buffer.getByte(offset + TradeTick.FROM_STRATEGY) == 1) + "}";
            case Protocol.SIGNAL -> "Signal{" + correlation
                + ", side=" + Side.of(buffer.getByte(offset + Signal.SIDE))
                + ", price=" + buffer.getLong(offset + Signal.PRICE)
                + ", qty=" + buffer.getLong(offset + Signal.QTY) + "}";
            default -> "Unknown{type=" + Protocol.type(buffer, offset) + ", length=" + length + "}";
        };
    }

    private static String trades(DirectBuffer buffer, int offset) {
        StringJoiner trades = new StringJoiner(", ", "[", "]");
        for (int i = 0; i < buffer.getInt(offset + ExecutionReport.TRADE_COUNT); i++) {
            int trade = offset + ExecutionReport.TRADES + i * ExecutionReport.TRADE_LENGTH;
            trades.add("{tradeId=" + buffer.getLong(trade) + ", makerOrderId=" + buffer.getLong(trade + 8)
                + ", price=" + buffer.getLong(trade + 16) + ", qty=" + buffer.getLong(trade + 24) + "}");
        }
        return trades.toString();
    }

    /** 请求与响应使用相同的值。 */
    public static long correlationId(DirectBuffer buffer, int offset, int length) {
        return Protocol.correlationId(buffer, offset);
    }
}
