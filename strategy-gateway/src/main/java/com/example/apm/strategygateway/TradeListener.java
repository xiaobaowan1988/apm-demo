package com.example.apm.strategygateway;

import com.example.apm.common.ClusterGateway;
import com.example.apm.common.Protocol.Signal;
import com.example.apm.common.Protocol.TradeTick;
import com.example.apm.common.Side;
import com.example.apm.common.Symbols;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.agrona.DirectBuffer;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/** 策略链路：Kafka 成交 -> MongoDB 行情 -> Aeron 策略引擎 -> (有信号) MongoDB + Redis -> HTTP 下单。 */
@Component
public class TradeListener {
    private static final Logger LOG = LoggerFactory.getLogger(TradeListener.class);
    private static final String STRATEGY = "STRATEGY";

    private final MongoTemplate mongo;
    private final StringRedisTemplate redis;
    private final ClusterGateway strategy;
    private final RestClient orders;
    private final ObjectMapper json;

    public TradeListener(MongoTemplate mongo, StringRedisTemplate redis, ClusterGateway strategy,
                         RestClient orders, ObjectMapper json) {
        this.mongo = mongo;
        this.redis = redis;
        this.strategy = strategy;
        this.orders = orders;
        this.json = json;
    }

    @KafkaListener(topics = "trades", groupId = "strategy-gateway")
    public void onTrade(String message) throws JsonProcessingException, TimeoutException {
        JsonNode trade = json.readTree(message);
        long tradeId = trade.get("tradeId").asLong();
        String symbol = trade.get("symbol").asText();
        mongo.save(Document.parse(message).append("_id", tradeId), "trade_ticks");

        DirectBuffer reply = strategy.call("Aeron/strategy/TradeTick", (buffer, correlationId, sw8) ->
            TradeTick.encode(buffer, correlationId, tradeId, Symbols.idOf(symbol), trade.get("price").asLong(),
                trade.get("qty").asLong(), STRATEGY.equals(trade.get("source").asText()), sw8));
        long qty = reply.getLong(Signal.QTY);
        if (qty > 0) {
            placeOrder(tradeId, symbol, Side.of(reply.getByte(Signal.SIDE)), reply.getLong(Signal.PRICE), qty);
        }
    }

    private void placeOrder(long tradeId, String symbol, Side side, long price, long qty) {
        redis.opsForValue().increment("strategy:signals:" + symbol);
        Map<String, Object> order = new LinkedHashMap<>();
        // 用 tradeId 派生，Kafka 重复投递时由订单服务的幂等检查拦截
        order.put("clientOrderId", "strategy-" + tradeId);
        order.put("symbol", symbol);
        order.put("side", side.name());
        order.put("price", price);
        order.put("qty", qty);
        order.put("source", STRATEGY);
        mongo.save(new Document(order).append("_id", tradeId), "signals");

        String result = orders.post().uri("/api/orders").contentType(MediaType.APPLICATION_JSON).body(order)
            .retrieve().body(String.class);
        LOG.info("signal from trade {} placed: {}", tradeId, result);
    }
}
