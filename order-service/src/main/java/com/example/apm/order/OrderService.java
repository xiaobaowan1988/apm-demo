package com.example.apm.order;

import com.example.apm.common.ClusterGateway;
import com.example.apm.common.Protocol.ExecutionReport;
import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.Symbols;
import com.example.apm.order.OrderController.OrderRequest;
import com.example.apm.order.OrderController.OrderResult;
import com.example.apm.order.OrderController.Trade;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.agrona.DirectBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/** 下单链路：Redis 幂等 -> MySQL 落单 -> Aeron 撮合 -> MySQL 更新 -> Redis 最新价 -> Kafka 成交。 */
@Service
public class OrderService {
    private static final Logger LOG = LoggerFactory.getLogger(OrderService.class);
    private static final String TRADES_TOPIC = "trades";

    private final StringRedisTemplate redis;
    private final OrderRepository repository;
    private final ClusterGateway matching;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;

    public OrderService(StringRedisTemplate redis, OrderRepository repository, ClusterGateway matching,
                        KafkaTemplate<String, String> kafka, ObjectMapper json) {
        this.redis = redis;
        this.repository = repository;
        this.matching = matching;
        this.kafka = kafka;
        this.json = json;
    }

    public OrderResult place(OrderRequest request) throws TimeoutException {
        int symbolId = Symbols.idOf(request.symbol());
        Boolean first = redis.opsForValue()
            .setIfAbsent("order:client-id:" + request.clientOrderId(), "1", Duration.ofHours(24));
        if (!Boolean.TRUE.equals(first)) {
            throw new IllegalArgumentException("duplicate clientOrderId");
        }

        long orderId = repository.insert(request);
        DirectBuffer report;
        try {
            report = matching.call("Aeron/matching/NewOrder", (buffer, correlationId, sw8) ->
                NewOrder.encode(buffer, correlationId, orderId, symbolId, request.side(), request.price(),
                    request.qty(), sw8));
        } catch (TimeoutException e) {
            // 超时不代表没有成交，标记为 UNKNOWN 等待对账
            repository.markUnknown(orderId);
            throw e;
        }

        OrderResult result = decode(orderId, request.qty(), report);
        repository.applyExecution(result, request.symbol());
        if (!result.trades().isEmpty()) {
            redis.opsForValue().set("price:last:" + request.symbol(),
                Long.toString(result.trades().getLast().price()));
            result.trades().forEach(trade -> publish(trade, request));
        }
        LOG.info("order {} {} with {} trades", orderId, result.status(), result.trades().size());
        return result;
    }

    public Map<String, Object> get(long id) {
        return repository.find(id);
    }

    private static OrderResult decode(long orderId, long qty, DirectBuffer report) {
        long remaining = report.getLong(ExecutionReport.REMAINING);
        int count = report.getInt(ExecutionReport.TRADE_COUNT);
        List<Trade> trades = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int offset = ExecutionReport.TRADES + i * ExecutionReport.TRADE_LENGTH;
            trades.add(new Trade(report.getLong(offset), report.getLong(offset + 8), report.getLong(offset + 16),
                report.getLong(offset + 24)));
        }
        String status = remaining == 0 ? "FILLED" : remaining < qty ? "PARTIALLY_FILLED" : "NEW";
        return new OrderResult(orderId, status, remaining, trades);
    }

    private void publish(Trade trade, OrderRequest request) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("tradeId", trade.tradeId());
        event.put("symbol", request.symbol());
        event.put("price", trade.price());
        event.put("qty", trade.qty());
        event.put("source", request.source() == null ? "USER" : request.source());
        try {
            kafka.send(TRADES_TOPIC, request.symbol(), json.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
