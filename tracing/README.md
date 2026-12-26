# SkyWalking 全链路追踪

一条 trace 贯穿 HTTP、Redis、MySQL、Kafka、MongoDB，以及基于 Aeron Cluster 的撮合引擎和策略引擎。

```
client ─HTTP─> order-service ─Aeron─> matching-engine (3 节点 Raft)
                │  Redis / MySQL
                └─Kafka(trades)─> strategy-gateway ─Aeron─> strategy-engine (Aeron Cluster)
                     ^               │  MongoDB / Redis
                     └──────HTTP─────┘  有信号时下单

两个引擎的 Raft 日志 ─(Aeron Archive 回放)─> trace-tailer ─HTTP─> SkyWalking OAP
```

本目录是独立的 Maven 工程，业务代码、依赖、配置和镜像里都没有追踪内容，也不需要为它做改动。

| 模块 | 作用 | 部署位置 |
|---|---|---|
| `value-log-plugin` | agent 插件：Aeron 追踪、业务日志、中间件读写的实际值 | agent 的 `plugins/` |
| `protocol-decoder` | 业务协议的解码类 | agent 的 `plugins/`，也打包进下面两个工具 |
| `trace-tailer` | 旁路读取引擎日志，生成 span | 独立进程，每个集群一个 |
| `log-tool` | 查询和重放引擎的历史输入 | 命令行工具 |
| `cluster-log` | 读取 Raft 日志和消息末尾的 `sw8` | 上面两个工具的公共代码 |

## 运行

需要 JDK 21、Maven、Docker（建议分配 8G 以上内存）。首次构建会从 Apache 归档下载 SkyWalking agent（46 MB）到 `.agent/`。
在业务仓库的根目录执行：

```bash
mvn install                      # 业务的 jar 装到本地 Maven 仓库，供 tracing 引用
mvn -f tracing package
export COMPOSE_FILE=docker-compose.yml:tracing/docker-compose.yml    # 之后的 docker compose 命令都依赖它
docker compose up -d --build --wait    # 等到服务就绪，4 核机器约需 3 分钟
python3 tracing/verify.py        # 下单，并检查 trace 是否覆盖所有组件
```

SkyWalking UI：<http://localhost:8080>。服务日志里的 `[TID:...]` 可以直接拿去搜索。
只跑业务、不带追踪时，不设置 `COMPOSE_FILE` 即可；切换前先执行 `docker compose down`。

## 与业务的联系

业务不知道追踪的存在，但追踪依赖业务的下面几点，**业务改动后需要同步检查**：

| 业务中的内容 | 追踪中的使用者 | 不一致时的后果 |
|---|---|---|
| 消息格式 `Protocol` | `protocol-decoder`、`trace-tailer`、`log-tool`，需要重新编译 | span 匹配不到回报，值日志显示错误 |
| 类名 `ClusterGateway$Request` | compose 中的 `SW_PLUGIN_AERON_HANDOFF_CLASSES` | 没有 Aeron span，业务不受影响 |
| 解码时忽略消息末尾多出的字节 | 附加的 `sw8` | **引擎可能拒绝消息，上线前必须确认** |
| 集群时钟使用纳秒 | `trace-tailer` 的 span 时间 | 引擎 span 的时间错误 |
| Archive 端口 9001 | `cluster-log` 的 `ClusterLog` | tailer 和 log-tool 连不上 |
| 撮合代码和快照记录格式 | `log-tool` 的重放和 `--book` | 重放结果不可信 |

业务和 Aeron 的版本在 `pom.xml` 的 `business.version`、`aeron.version` 中指定。
搬到单独的仓库时，把业务 jar 发布到公司的 Maven 仓库，并调整 `docker-compose.yml` 中的构建路径。

## 接入已有服务

服务镜像不需要改动。`agent` 容器启动时把 agent 和插件复制到共享卷，服务以只读方式挂载，并设置：

- `JAVA_TOOL_OPTIONS=-javaagent:/skywalking/agent/skywalking-agent.jar`
- `SW_AGENT_NAME`、`SW_AGENT_COLLECTOR_BACKEND_SERVICES`
- `SW_LOGGING_DIR` 指向容器内可写的目录，因为 agent 目录是只读的

在 Kubernetes 中，对应的做法是用 init container 复制到 `emptyDir`。

## 各组件怎么接入

| 组件 | 方式 |
|---|---|
| Spring MVC 6 | agent 可选插件，需要拷进 `plugins/`（见 `docker/Dockerfile`） |
| MySQL、Redis (Lettuce)、MongoDB、Kafka、HttpClient 5 | agent 自带插件，零代码 |
| Aeron 客户端（业务服务） | **没有官方插件**，用自研的 `value-log-plugin`，业务代码零改动，见下 |
| 撮合、策略引擎 | 不挂 agent、没有追踪代码，由 `trace-tailer` 旁路生成 span，见下 |
| 业务日志 (Logback) | 自研的 `value-log-plugin`，输出 trace ID 并上报 OAP，见下 |

## 业务日志：agent 插件

插件拦截 `Logger.callAppenders`，不需要修改服务的 Logback 配置，也不需要 `apm-toolkit-logback`：

- 有 trace 的日志，消息前会加上 `[TID:...]`，所有使用格式化后消息的 appender 都会输出它，包括异步 appender。没有 trace 的日志不变。
- 通过级别过滤的日志会上报 OAP，在 UI 的 trace 详情里可以查看，异常堆栈也包含在内。上报的内容**不做脱敏**。

| 环境变量 | 说明 |
|---|---|
| `SW_PLUGIN_LOGBACK_TRACE_ID` | 是否加 `[TID:...]`，默认 `true` |
| `SW_PLUGIN_LOGBACK_REPORT` | 是否上报，默认 `true` |

只支持 Logback，不支持 Log4j2。依赖日志内容精确匹配的告警规则，要考虑多出来的前缀。
如果服务已经用了 `apm-toolkit-logback` 的 `GRPCLogClientAppender`，要关掉其中一个，否则会重复上报。

## 业务服务的 Aeron 追踪：agent 插件

插件拦截 `AeronCluster.offer` 和收到回报的入口，为每次调用创建 Exit span，并把 `sw8` 附加到消息末尾：

```
[业务消息，一个字节不变][sw8][short 长度][int 标记]
```

读取方从末尾识别标记，因此插件和 `trace-tailer` 都不需要了解业务协议；没有 trace 的消息不附加任何内容。

| 环境变量 | 说明 |
|---|---|
| `SW_PLUGIN_AERON_TRACE` | 是否追踪，默认 `true` |
| `SW_PLUGIN_AERON_HANDOFF_CLASSES` | 由其他线程代为发送时，填请求对象的类名，逗号分隔 |
| `SW_PLUGIN_AERON_TIMEOUT_MS` | 等待回报的上限，默认 10000 |
| `SW_PLUGIN_VALUELOG_AERON_DECODER` | 解码类，用来匹配请求和回报。不配置时 span 只到发送成功为止 |

**业务线程直接调用 `offer`** 时不需要配置。**交给另一个线程发送**时，插件要知道哪个对象在线程间传递，并要求它：

1. 在业务线程上创建；
2. 构造参数里包含之后传给 `offer` 的那个 `DirectBuffer` 对象。

本 demo 中是 `com.example.apm.common.ClusterGateway$Request`（compose 文件里 `$` 要写成 `$$`）。
如果业务是在发送线程上才编码，或者经过环形缓冲区拷贝，就不满足这两个条件，此时没有 Aeron span，消息照常发送。

- 接收方必须允许消息末尾有多余字节。会校验总长度、或在一条消息里打包多笔业务的协议不能直接使用。
- 每条带 trace 的消息会多一次拷贝，并增加约 300 字节，它们也会写入 Raft 日志。放不下时按原样发送，不附加。
- 超过等待上限仍没有回报时，span 会带上 `cluster.result=no reply`；一直没能发出的是 `not sent`，并标记为错误。
  在此之前，所在服务的这段 trace 不会上报。
- 只支持 `offer(buffer, offset, length)`，不支持 `tryClaim` 和 `offer(DirectBufferVector[])`。

## 引擎的追踪：旁路读日志

引擎进程不挂 agent，没有追踪代码和依赖，不连接 OAP。唯一的影响是**收到的消息末尾多了一段追踪数据**，
引擎从不读取它，但必须能容忍它存在。

`trace-tailer/` 是独立进程，每个集群一个：

1. 从节点的 Archive 增量读取 Raft 日志，解析末尾的 `sw8`，通过 HTTP 把 span 上报给 OAP。
2. span 的时间取自日志，即 leader 写入这条消息的时间，与何时读取无关。
3. 只读取**多数节点都已落盘**的部分，避免把切主时会被回滚的消息当成已执行。
4. 上报成功后才保存断点。引擎节点、OAP 或 tailer 自身故障只会造成延迟，恢复后接着读。

| 环境变量 | 说明 |
|---|---|
| `CLUSTER_HOSTS` | 集群全部节点，逗号分隔 |
| `TAILER_SERVICE` | SkyWalking 中显示的服务名 |
| `OAP_ADDRESS` | 如 `http://oap:12800` |
| `TAILER_START` | 没有断点时从哪里开始：`latest`（默认）或 `earliest` |
| `TAILER_CHECKPOINT` | 断点文件路径，生产上要放在持久化的卷里 |
| `TAILER_INTERVAL_MS` | 读取间隔，默认 1000 |

### 需要知道的限制

- **看不到引擎的处理耗时**，日志里没有。引擎 span 的长度总是 0，它只说明这条消息在何时进入日志。
  往返耗时看客户端的 `Aeron/...` Exit span；引擎内部的延迟应在引擎里用 HdrHistogram 之类的工具统计。
- **看不到引擎的输出**。回报在业务侧的 `Aeron RECEIVE` 日志里，也可以用 `LogTool` 重放得到。
- span 时间来自 leader 的时钟，与业务服务不在同一台机器时要做时钟同步。
- 断点文件丢失且 `TAILER_START=earliest` 时，历史 span 会重复，OAP 不会去重。用 `latest` 则会跳过中间的部分。
- 回放会占用目标节点的 Archive、磁盘和网络。日志清理得比 tailer 读取更快时，被清理部分的 span 会丢失，并输出错误日志。
- tailer 自带一个 MediaDriver，空闲时在测试机上也会占用约 0.4 个核，不要和 leader 部署在同一台机器上。
- OAP 不可用时，业务服务的 agent 默认会停止创建 trace，这期间的消息不带 `sw8`，引擎侧也就没有 span。

## 记录读写的实际值

span 里没有 Redis 的值、查询结果和 MongoDB 文档。`value-log-plugin/` 是一个自研的 SkyWalking agent 插件，
在调用发生时把它们连同完整的 HTTP 请求和响应写成关联到 trace 的日志，每次调用都写，不只是出错时。在 UI 的 trace 详情里可以查看关联日志。

**业务服务不需要任何改动**：把 `value-log-plugin.jar` 放进 agent 的 `plugins/` 目录并重启（见 `docker/Dockerfile`）。
不依赖 Spring，也不依赖服务的日志框架；日志经 agent 通道直接上报 OAP，不会出现在服务自己的控制台里。

| 组件 | 记录内容 | 拦截点 |
|---|---|---|
| HTTP 入口 (Tomcat) | 查询参数、请求头、请求体、状态码、响应头、响应体 | `StandardContextValve.invoke`、`coyote.Request.doRead`、`coyote.Response.doWrite`、`connector.Request.recycle` |
| MySQL (Connector/J) | 代入参数后的 SQL、影响行数、**UPDATE 之后的行**、自增主键、业务读取到的行、COMMIT/ROLLBACK | `executeInternal`、`NativeSession.execSQL`、`ResultSetImpl` |
| Redis (Lettuce) | 命令、参数（含写入的值）、返回值 | `RedisChannelHandler.dispatch` |
| MongoDB | 完整的命令文档和响应（查询结果在响应里） | `MongoClientSettings.getCommandListeners` |
| Kafka | 两端的 topic、key、value、业务 headers，消费端还有分区和 offset | `KafkaProducer.partition`、`ConsumerInterceptors.onConsume` |
| Aeron Cluster 客户端 | 发往集群的消息、收到的响应、往返耗时 | `AeronCluster.offer`、`onFragment` |

| `agent.config` | 环境变量 | 默认值 |
|---|---|---|
| `plugin.valuelog.enabled` | `SW_PLUGIN_VALUELOG_ENABLED` | `true` |
| `plugin.valuelog.max_length` | `SW_PLUGIN_VALUELOG_MAX_LENGTH` | `30000` 字符，单条日志的长度，超过时拆成多条 |
| `plugin.valuelog.max_total_length` | `SW_PLUGIN_VALUELOG_MAX_TOTAL_LENGTH` | `3000000` 字符，一次调用的输入、输出各自的上限，超过才截断，`0` 不限 |
| `plugin.valuelog.max_rows` | `SW_PLUGIN_VALUELOG_MAX_ROWS` | `10000` 行，每个结果集的上限，`0` 不限 |
| `plugin.valuelog.after_update_rows` | `SW_PLUGIN_VALUELOG_AFTER_UPDATE_ROWS` | `100`，影响行数超过它时不查更新后的值，`0` 关闭 |
| `plugin.valuelog.http_exclude_headers` | `SW_PLUGIN_VALUELOG_HTTP_EXCLUDE_HEADERS` | `authorization,proxy-authorization,cookie,set-cookie`，这些 HTTP 头只记录名称，`none` 全部记录 |
| `plugin.valuelog.sensitive_words` | `SW_PLUGIN_VALUELOG_SENSITIVE_WORDS` | `none`，不脱敏。需要时设为逗号分隔的词，如 `password,secret,token` |
| `plugin.valuelog.mask_entire_record` | `SW_PLUGIN_VALUELOG_MASK_ENTIRE_RECORD` | `false`，`true` 时出现敏感词就遮盖整条记录 |
| `plugin.valuelog.aeron_decoder` | `SW_PLUGIN_VALUELOG_AERON_DECODER` | 空，输出十六进制 |

环境变量由 `docker/Dockerfile` 追加的配置行提供；直接使用官方 agent 时要自己追加这几行。

- **拦截点不能和自带插件重叠**：两个插件拦截同一个方法时只有一个生效，另一个会静默失效。
  因此这里选用了更底层的内部方法，升级 agent 或驱动后要重跑 `verify.py`。
  已验证的版本：Tomcat 10.1.54 和 9.0.100、Connector/J 9.7.0、kafka-clients 3.9.2、Lettuce 6.6.0、MongoDB driver 5.5.2。
- **Aeron 消息是二进制的**，需要提供一个解码类（单独打成 jar 放进 `plugins/`，或放在业务 classpath 上），包含 `describe`、`correlationId` 两个静态方法，
  参考 `ProtocolDecoder`。不配置或加载失败时输出十六进制，并且回报无法关联 trace。
  只覆盖 `offer(buffer, offset, length)`，用 `tryClaim` 或 `offer(DirectBufferVector[])` 发送的不会被记录。
- **更新后的值是另外查出来的**：每个 `UPDATE` 成功后，在同一个连接上按原来的 `WHERE` 执行一次 `SELECT *`（最长 200ms），
  因此**每个 UPDATE 多一次数据库往返**，延迟敏感的服务可以设 `after_update_rows=0` 关闭。
  - 事务中行锁还在，值是准确的。自动提交时标为 `after(autocommit)`，读到的可能是其他事务随后写入的值。
  - 条件里含有被更新的列时（如乐观锁的 `version = ?`）会去掉该条件再查，行数对不上就不输出。
  - 批量更新在整批执行完之后才查，多次更新同一行时看到的都是最终值。
  - 多表更新、`WHERE` 含函数或子查询、带 `LIMIT`、没有 `WHERE`、语句产生了警告等情况不查，输出 `after=<not captured: 原因>`。
  - `DELETE` 和 `INSERT ... ON DUPLICATE KEY UPDATE` 不查。
  - 会改变 `ROW_COUNT()`、`FOUND_ROWS()` 的结果，业务在 `UPDATE` 之后用 SQL 调用它们时要关闭。
- **长内容拆成多条日志**，标记为 `[序号/总数 #编号]`，同一次调用的编号相同，按序号拼接就是完整内容。
  查询结果边读边写，标记为 `rows 1-1000, continued`，最后一条给出总行数。
- **Kafka 消息**：`SEND` 只表示交给了生产者，是否写入成功看 `Kafka/Producer/Callback` span。
  `RECEIVE` 在业务处理之前写入，用消息自带的 `sw8` 关联到生产者的 trace。
  消费端配置了多个拦截器时，记录的是拦截器处理之前的内容。
- **HTTP 请求**：在请求结束时写一条日志，格式错误、参数不合法而没有进入业务代码的请求也有。
  - 只记录服务收到的请求，不记录服务向外发出的请求；对方也装了本插件时，由对方记录。
  - 图片、压缩包、`multipart/form-data` 等非文本内容只记录大小和类型。
  - 业务没有读取的请求体记为 `<not read by application>`，例如 `Content-Type` 不支持时。
  - 只支持 Tomcat。连 HTTP 协议本身都不合法的请求在 Tomcat 解析时就被拒绝，不会记录。
  - 请求体和响应体在请求结束前保存在内存里，每个最多 `max_total_length` 字节。
- **默认不脱敏**，密码、令牌等会明文写进追踪系统，能访问 SkyWalking 的人都看得到。
  例外是 `Authorization`、`Cookie` 等登录凭证头，默认只记录名称。自定义的凭证头（如 `X-Api-Key`）要自行加入 `http_exclude_headers`，
  请求体里的密码、登录接口返回的令牌仍会明文记录。
- 设置敏感词后，**只遮盖敏感字段的值**，同一条记录里的其他字段照常显示。覆盖 SQL 的列、JSON/`toString()`/查询串/XML 的字段、
  Redis 的 key 和 hash 字段、Kafka 的 topic/key/header。SQL 中认不出对应哪个值时遮盖全部字面量。
  识别不出来的情况：没有写列名的 `INSERT INTO t VALUES (?, ?)`、不带字段名的值（如 JSON 数组、备注文字）；
  手机号、证件号等需要自行补充关键词。
- 敏感词只对本插件有效：打开 `SW_JDBC_TRACE_SQL_PARAMETERS` 等官方插件的参数开关后，它们写进 span 的参数不脱敏。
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
- 重放用的是构建时 `business.version` 对应的引擎 jar。撮合规则改过之后，要用当时的版本重新构建，才能得到当时的结果。

## 用到生产之前

- **采样**：在入口服务设置 `SW_AGENT_SAMPLE`（每 3 秒最多 N 条）。未采样的请求不带 `sw8`，tailer 会直接跳过。
- **关闭参数采集**：compose 里为了演示打开了 SQL、Redis、MongoDB 的参数记录，会把业务数据写进追踪系统。
- 这里追踪的是客户端视角的调用。MySQL、Redis、MongoDB、Kafka 服务端自身的指标，需要另外用 exporter + OpenTelemetry Collector 接入 OAP。

## 版本

SkyWalking OAP/UI 10.4.0、BanyanDB 0.10.2（必须与 OAP 匹配）、Java agent 9.8.0、Aeron 1.52.0、Spring Boot 3.5.14。
