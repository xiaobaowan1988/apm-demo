# SkyWalking 全链路追踪 Demo（交易系统）

一条 trace 贯穿 HTTP、Redis、MySQL、Kafka、MongoDB，以及基于 Aeron Cluster 的撮合引擎和策略引擎。

```
client ─HTTP─> order-service ─Aeron─> matching-engine (3 节点 Raft)
                │  Redis / MySQL
                └─Kafka(trades)─> strategy-gateway ─Aeron─> strategy-engine (Aeron Cluster)
                     ^               │  MongoDB / Redis
                     └──────HTTP─────┘  有信号时下单
```

## 运行

需要 JDK 21、Maven、Docker（建议分配 8G 以上内存）。

```bash
mvn package
docker compose up -d --build --wait    # 等到服务就绪，4 核机器约需 2~3 分钟
python3 scripts/verify.py     # 下单，并检查 trace 是否覆盖所有组件
```

SkyWalking UI：<http://localhost:8080>。下单接口的响应头 `X-Trace-Id` 和日志里的 `[TID:...]` 都可以直接拿去搜索。
`docker compose down` 会清空全部数据（没有挂卷，订单簿和 MySQL 必须一起清）。

## 各组件怎么接入

| 组件 | 方式 |
|---|---|
| Spring MVC 6 | agent 可选插件，需要拷进 `plugins/`（见 `docker/Dockerfile`） |
| MySQL、Redis (Lettuce)、MongoDB、Kafka、HttpClient 5 | agent 自带插件，零代码 |
| Aeron / Aeron Cluster | **没有官方插件**，用 `apm-toolkit-trace` 手工埋点，见下 |
| 日志 | `apm-toolkit-logback-1.x`，输出 trace ID 并上报 OAP |

## Aeron Cluster 埋点的设计

代码在 `common/`：`ClusterGateway`（客户端）、`AbstractEngine` 和 `EngineTracer`（集群侧）。

1. **传播**：`sw8` 上下文作为变长尾部附在 ingress 消息里。换成 SBE 时加一个 var data 字段即可。
2. **不影响确定性**：`sw8` 会进入 Raft 日志，但业务逻辑从不读取它；挂钟时间也只用于追踪。
3. **不进热路径**：状态机线程只把数据拷进无锁环形缓冲区，满了就丢弃；span 由独立线程创建。
4. **不重复**：只有 leader 记录。follower 执行同一条日志、节点重启重放日志时都不产生 span。

### 需要知道的限制

- **SkyWalking 的时间精度是毫秒**。引擎 span 的长度没有参考价值，要看 tag：
  `process.us`（状态机处理耗时）和 `consensus.us`（leader 写入日志到状态机收到，依赖同机时钟）。
  追踪适合定位单笔慢请求；P99.9 之类的延迟分布应另用 HdrHistogram。
- 节点被 kill 时，最后一两秒尚未上报的 span 会丢失。
- leader 切换期间（默认心跳超时 10 秒）下单会返回 504，订单标记为 `UNKNOWN`。它可能已成交，生产环境需要对账。
- MySQL 提交与 Kafka 发送不是原子的，生产环境应使用 outbox。

## 用到生产之前

- **采样**：在入口服务设置 `SW_AGENT_SAMPLE`（每 3 秒最多 N 条）。未采样的请求不带 `sw8`，引擎侧会直接跳过。
- **关闭参数采集**：compose 里为了演示打开了 SQL、Redis、MongoDB 的参数记录，会把业务数据写进追踪系统。
- demo 中的 `ThreadingMode.SHARED` 和 Backoff 空转策略是为了省 CPU，低延迟部署要改成独占线程和绑核。
- 这里追踪的是客户端视角的调用。MySQL、Redis、MongoDB、Kafka 服务端自身的指标，需要另外用 exporter + OpenTelemetry Collector 接入 OAP。

## 版本

SkyWalking OAP/UI 10.4.0、BanyanDB 0.10.2（必须与 OAP 匹配）、Java agent 9.8.0、Aeron 1.52.0、Spring Boot 3.5.14。
