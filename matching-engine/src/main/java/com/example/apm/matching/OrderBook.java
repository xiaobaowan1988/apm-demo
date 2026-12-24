package com.example.apm.matching;

import com.example.apm.common.Side;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/** 单个交易对的价格优先、时间优先订单簿。纯内存且完全确定性。 */
final class OrderBook {
    @FunctionalInterface
    interface TradeListener {
        void onTrade(long makerOrderId, long price, long qty);
    }

    @FunctionalInterface
    interface OrderVisitor {
        void visit(long orderId, Side side, long price, long qty);
    }

    private static final class Resting {
        private final long orderId;
        private long qty;

        private Resting(long orderId, long qty) {
            this.orderId = orderId;
            this.qty = qty;
        }
    }

    private final TreeMap<Long, ArrayDeque<Resting>> bids = new TreeMap<>(Comparator.reverseOrder());
    private final TreeMap<Long, ArrayDeque<Resting>> asks = new TreeMap<>();

    /** 撮合一笔限价单，剩余数量挂单。返回剩余数量。 */
    long match(long orderId, Side side, long price, long qty, TradeListener listener) {
        long remaining = qty;
        Iterator<Map.Entry<Long, ArrayDeque<Resting>>> levels =
            (side == Side.BUY ? asks : bids).entrySet().iterator();
        while (remaining > 0 && levels.hasNext()) {
            Map.Entry<Long, ArrayDeque<Resting>> level = levels.next();
            long levelPrice = level.getKey();
            if (side == Side.BUY ? levelPrice > price : levelPrice < price) {
                break;
            }
            ArrayDeque<Resting> queue = level.getValue();
            while (remaining > 0 && !queue.isEmpty()) {
                Resting maker = queue.peekFirst();
                long traded = Math.min(remaining, maker.qty);
                maker.qty -= traded;
                remaining -= traded;
                listener.onTrade(maker.orderId, levelPrice, traded);
                if (maker.qty == 0) {
                    queue.pollFirst();
                }
            }
            if (queue.isEmpty()) {
                levels.remove();
            }
        }
        if (remaining > 0) {
            rest(orderId, side, price, remaining);
        }
        return remaining;
    }

    void rest(long orderId, Side side, long price, long qty) {
        (side == Side.BUY ? bids : asks)
            .computeIfAbsent(price, p -> new ArrayDeque<>())
            .addLast(new Resting(orderId, qty));
    }

    /** 按价格时间优先级遍历，写快照后按相同顺序 {@link #rest} 即可还原。 */
    void forEach(OrderVisitor visitor) {
        bids.forEach((price, queue) -> queue.forEach(o -> visitor.visit(o.orderId, Side.BUY, price, o.qty)));
        asks.forEach((price, queue) -> queue.forEach(o -> visitor.visit(o.orderId, Side.SELL, price, o.qty)));
    }
}
