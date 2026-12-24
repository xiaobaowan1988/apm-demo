package com.example.apm.order;

import com.example.apm.order.OrderController.OrderRequest;
import com.example.apm.order.OrderController.OrderResult;
import com.example.apm.order.OrderController.Trade;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Map;
import java.util.Objects;

@Repository
public class OrderRepository {
    /** 按增量更新，因此同一订单的多次成交以任意顺序落库，结果都一致。 */
    private static final String FILL =
        "UPDATE orders SET remaining = remaining - ?, "
            + "status = IF(remaining = 0, 'FILLED', 'PARTIALLY_FILLED') WHERE id = ?";

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(OrderRequest request) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO orders (client_order_id, symbol, side, price, qty, remaining, status) "
                    + "VALUES (?, ?, ?, ?, ?, ?, 'NEW')", Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, request.clientOrderId());
            statement.setString(2, request.symbol());
            statement.setString(3, request.side().name());
            statement.setLong(4, request.price());
            statement.setLong(5, request.qty());
            statement.setLong(6, request.qty());
            return statement;
        }, key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }

    @Transactional
    public void applyExecution(OrderResult result, String symbol) {
        for (Trade trade : result.trades()) {
            jdbc.update("INSERT INTO trades (id, symbol, taker_order_id, maker_order_id, price, qty) "
                    + "VALUES (?, ?, ?, ?, ?, ?)",
                trade.tradeId(), symbol, result.orderId(), trade.makerOrderId(), trade.price(), trade.qty());
            jdbc.update(FILL, trade.qty(), trade.makerOrderId());
            jdbc.update(FILL, trade.qty(), result.orderId());
        }
    }

    public void markUnknown(long orderId) {
        jdbc.update("UPDATE orders SET status = 'UNKNOWN' WHERE id = ?", orderId);
    }

    public Map<String, Object> find(long id) {
        return jdbc.queryForMap("SELECT * FROM orders WHERE id = ?", id);
    }
}
