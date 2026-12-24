# 交易系统 Demo

```
client ─HTTP─> order-service ─Aeron─> matching-engine (3 节点 Raft)
                │  Redis / MySQL
                └─Kafka(trades)─> strategy-gateway ─Aeron─> strategy-engine (Aeron Cluster)
                     ^               │  MongoDB / Redis
                     └──────HTTP─────┘  有信号时下单
```

## 运行

需要 JDK 21、Maven、Docker。

```bash
mvn package
docker compose up -d --build --wait
curl localhost:8081/api/orders -H 'Content-Type: application/json' \
  -d '{"clientOrderId":"demo-1","symbol":"BTC-USDT","side":"BUY","price":10000,"qty":1,"source":"USER"}'
```

`docker compose down` 会清空全部数据（没有挂卷，订单簿和 MySQL 必须一起清）。

全链路追踪是可选的，在 [`tracing/`](tracing/README.md) 中单独构建和部署，业务代码不包含任何追踪内容。

## 用到生产之前

- demo 中的 `ThreadingMode.SHARED` 和 Backoff 空转策略是为了省 CPU，低延迟部署要改成独占线程和绑核。
- leader 切换期间（默认心跳超时 10 秒）下单会返回 504，订单标记为 `UNKNOWN`。它可能已成交，生产环境需要对账。
- MySQL 提交与 Kafka 发送不是原子的，生产环境应使用 outbox。

## 版本

Aeron 1.52.0、Spring Boot 3.5.14。
