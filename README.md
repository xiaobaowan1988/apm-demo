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

需要 JDK 21、Maven、Docker（建议分配 8G 以上内存）。首次构建会从 Apache 归档下载 SkyWalking agent（46 MB）到 `.agent/`。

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

## 记录读写的实际值

span 里没有 Redis 的值、查询结果和 MongoDB 文档。`value-log-plugin/` 是一个自研的 SkyWalking agent 插件，
在调用发生时把它们写成关联到 trace 的日志，每次调用都写，不只是出错时。在 UI 的 trace 详情里可以查看关联日志。

**业务服务不需要任何改动**：把 `value-log-plugin.jar` 放进 agent 的 `plugins/` 目录并重启（见 `docker/Dockerfile`）。
不依赖 Spring，也不依赖服务的日志框架；日志经 agent 通道直接上报 OAP，不会出现在服务自己的控制台里。

| 组件 | 记录内容 | 拦截点 |
|---|---|---|
| MySQL (Connector/J) | 代入参数后的 SQL、影响行数、自增主键、业务读取到的行、COMMIT/ROLLBACK | `executeInternal`、`NativeSession.execSQL`、`ResultSetImpl` |
| Redis (Lettuce) | 命令、参数（含写入的值）、返回值 | `RedisChannelHandler.dispatch` |
| MongoDB | 完整的命令文档和响应（查询结果在响应里） | `MongoClientSettings.getCommandListeners` |
| Aeron Cluster 客户端 | 发往集群的消息、收到的响应、往返耗时 | `AeronCluster.offer`、`onFragment` |

| `agent.config` | 环境变量 | 默认值 |
|---|---|---|
| `plugin.valuelog.enabled` | `SW_PLUGIN_VALUELOG_ENABLED` | `true` |
| `plugin.valuelog.max_length` | `SW_PLUGIN_VALUELOG_MAX_LENGTH` | `2048` 字符 |
| `plugin.valuelog.max_rows` | `SW_PLUGIN_VALUELOG_MAX_ROWS` | `20` 行 |
| `plugin.valuelog.sensitive_words` | `SW_PLUGIN_VALUELOG_SENSITIVE_WORDS` | `password,passwd,secret,token` |
| `plugin.valuelog.aeron_decoder` | `SW_PLUGIN_VALUELOG_AERON_DECODER` | 空，输出十六进制 |

环境变量由 `docker/Dockerfile` 追加的配置行提供；直接使用官方 agent 时要自己追加这几行。

- **拦截点不能和自带插件重叠**：两个插件拦截同一个方法时只有一个生效，另一个会静默失效。
  因此这里选用了更底层的内部方法，升级 agent 或驱动后要重跑 `scripts/verify.py`。
  已验证的版本：Connector/J 9.7.0、Lettuce 6.6.0、MongoDB driver 5.5.2。
- **Aeron 消息是二进制的**，需要提供一个解码类，包含 `describe`、`sw8`、`correlationId` 三个静态方法，
  参考 `ProtocolDecoder`。不配置或加载失败时输出十六进制，并且无法关联 trace。
  只覆盖 `offer(buffer, offset, length)`，用 `tryClaim` 或 `offer(DirectBufferVector[])` 发送的不会被记录。
- **脱敏靠关键词**：语句、key 或内容里出现敏感词，整条的值都替换为 `***`。没有写列名的
  `INSERT INTO t VALUES (?, ?)` 识别不出来；手机号、证件号等需要自行补充关键词。
- `UPDATE ... SET x = x - ?` 只有参数和影响行数，更新后的值要查 binlog。
- 未被采样的请求也会写日志，但没有 trace ID 可以关联。
- 有额外开销，数据量随调用量线性增长。它不是审计记录：agent 缓冲区满时会丢弃。

## 查询引擎的历史输入

引擎进程没有做值日志拦截，以免影响撮合线程。Aeron Cluster 已经把全部输入按顺序写进了 Archive，
`LogTool` 从任一节点读取，并在本地重放，得到当时的回报和订单簿：

```bash
docker compose run --rm log-tool 172.30.88.12 --order-id 4 --book
docker compose run --rm log-tool 172.30.88.12 --trace-id <traceId>
docker compose run --rm log-tool 172.30.88.12 --position 2048
docker compose run --rm log-tool 172.30.88.21          # 策略集群，只列出输入，不重放
```

- 它不加入集群，但会占用目标节点的磁盘和网络，生产上应指向 follower 或备份节点。
- 每次都从头重放，日志很长时会慢。日志开头被清理后会直接报错，不支持从快照开始。
- 重放用的是当前代码。撮合规则改过之后，要用当时版本的 jar 才能得到当时的结果。

## 用到生产之前

- **采样**：在入口服务设置 `SW_AGENT_SAMPLE`（每 3 秒最多 N 条）。未采样的请求不带 `sw8`，引擎侧会直接跳过。
- **关闭参数采集**：compose 里为了演示打开了 SQL、Redis、MongoDB 的参数记录，会把业务数据写进追踪系统。
- demo 中的 `ThreadingMode.SHARED` 和 Backoff 空转策略是为了省 CPU，低延迟部署要改成独占线程和绑核。
- 这里追踪的是客户端视角的调用。MySQL、Redis、MongoDB、Kafka 服务端自身的指标，需要另外用 exporter + OpenTelemetry Collector 接入 OAP。

## 版本

SkyWalking OAP/UI 10.4.0、BanyanDB 0.10.2（必须与 OAP 匹配）、Java agent 9.8.0、Aeron 1.52.0、Spring Boot 3.5.14。
