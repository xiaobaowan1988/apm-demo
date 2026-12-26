#!/usr/bin/env python3
"""端到端验证：下单触发完整链路，再向 OAP 查询同一条 trace 是否覆盖了所有组件。

只依赖标准库。前提：docker compose up 已完成。
"""
import base64
import json
import sys
import time
import urllib.error
import urllib.request
import uuid

ORDERS = "http://localhost:8081/api/orders"
OAP = "http://localhost:12800/graphql"

TRACE_QUERY = """
query ($id: ID!, $d: Duration) { trace: queryTrace(traceId: $id, duration: $d) { spans {
  segmentId spanId parentSpanId serviceCode serviceInstanceName endpointName type peer component layer isError
  startTime endTime refs { parentSegmentId parentSpanId } tags { key value } } } }
"""


def sw8(trace_id):
    """agent 会沿用请求头里的 trace ID，因此脚本不需要服务把它返回来。"""
    fields = [trace_id, "verify-segment", None, "verify", "verify", "verify", "order-service:8081"]
    return {"sw8": "-".join(["1"] + ["0" if f is None else base64.b64encode(f.encode()).decode() for f in fields])}


def post(url, body, headers=None):
    request = urllib.request.Request(url, json.dumps(body).encode(),
                                     {"Content-Type": "application/json", **(headers or {})})
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response)


def order(side, price, qty, source="USER", trace_id=None):
    result = post(ORDERS, {"clientOrderId": str(uuid.uuid4()), "symbol": "BTC-USDT",
                           "side": side, "price": price, "qty": qty, "source": source},
                  sw8(trace_id) if trace_id else None)
    print(f"  {side:4} {qty}@{price} -> {result['status']}, trades={len(result['trades'])}")
    return result


def wait_until_ready():
    for _ in range(60):
        try:
            urllib.request.urlopen(ORDERS + "/0", timeout=2)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return
        except OSError:
            pass
        time.sleep(1)
    sys.exit("order-service is not ready")


def query_spans(trace_id):
    # BanyanDB 存储必须带时间范围，否则查询结果为空
    now = time.time()
    start, end = (time.strftime("%Y-%m-%d %H%M", time.gmtime(t)) for t in (now - 600, now + 60))
    response = post(OAP, {"query": TRACE_QUERY, "variables": {
        "id": trace_id, "d": {"start": start, "end": end, "step": "MINUTE"}}})
    if response.get("errors"):
        sys.exit(f"OAP query failed: {response['errors']}")
    return response["data"]["trace"]["spans"]


LOG_QUERY = """
query ($c: LogQueryCondition) { logs: queryLogs(condition: $c) { errorReason logs { content } } }
"""


def query_logs(trace_id):
    now = time.time()
    start, end = (time.strftime("%Y-%m-%d %H%M", time.gmtime(t)) for t in (now - 600, now + 60))
    response = post(OAP, {"query": LOG_QUERY, "variables": {"c": {
        "relatedTrace": {"traceId": trace_id},
        "queryDuration": {"start": start, "end": end, "step": "MINUTE"},
        "paging": {"pageNum": 1, "pageSize": 100}}}})
    if response.get("errors") or response["data"]["logs"]["errorReason"]:
        sys.exit(f"OAP log query failed: {response}")
    return [log["content"] for log in response["data"]["logs"]["logs"]]


TRADE_EVENT = ('"price":15000', '"qty":5', '"source":"USER"')


def value_checks(logs, order_id):
    def logged(*parts):
        return any(all(part in log for part in parts) for log in logs)

    return {
        "日志：业务日志关联到 trace": logged("OrderService - order", f"order {order_id} FILLED"),
        "日志：HTTP 完整请求与响应": logged("HTTP POST /api/orders in={", "content-type=application/json",
                                           '"side": "BUY", "price": 15000, "qty": 5', "out=200",
                                           f'"orderId":{order_id},', '"status":"FILLED"'),
        "日志：MySQL 参数与影响行数": logged("MySQL INSERT INTO trades", "15000", "affected 1"),
        "日志：MySQL 更新后的值": logged("MySQL UPDATE orders", "affected 1 after=[{", f"id={order_id},",
                                        "remaining=0, status=FILLED"),
        "日志：MySQL 自增主键": logged("LOCAL RESULT", f"GENERATED_KEY={order_id}}}"),
        "日志：MySQL 提交": logged("in=COMMIT"),
        "日志：Redis 写入值": logged("Redis SET", "price:last:BTC-USDT", "15000"),
        "日志：Redis 返回值": logged("Redis INCR", "strategy:signals:BTC-USDT", "out="),
        "日志：Aeron 委托与回报": logged("Aeron SEND", "NewOrder{", f"orderId={order_id},")
                                 and logged("Aeron RECEIVE", "ExecutionReport{", f"orderId={order_id},"),
        "日志：Aeron 行情与信号": logged("Aeron SEND", "TradeTick{") and logged("Aeron RECEIVE", "Signal{"),
        "日志：Kafka 发送的消息": logged("Kafka SEND trades", *TRADE_EVENT),
        "日志：Kafka 收到的消息": logged("Kafka RECEIVE trades", "offset=", *TRADE_EVENT),
        "日志：MongoDB 完整文档": logged("MongoDB update", "trade_ticks", '"price": 15000'),
    }


def print_tree(spans):
    children, roots = {}, []
    ids = {(s["segmentId"], s["spanId"]) for s in spans}
    for s in spans:
        parent = (s["segmentId"], s["parentSpanId"])
        if s["parentSpanId"] == -1 and s["refs"]:
            parent = (s["refs"][0]["parentSegmentId"], s["refs"][0]["parentSpanId"])
        (children.setdefault(parent, []) if parent in ids else roots).append(s)

    def walk(s, depth):
        tags = {t["key"]: t["value"] for t in s["tags"]}
        extra = " ".join(f"{k}={tags[k]}" for k in ("cluster.log_position", "message") if k in tags)
        print(f"  {'  ' * depth}{s['endpointName']}  [{s['serviceCode']} {s['type']} {s['component']} "
              f"{s['endTime'] - s['startTime']}ms] {extra}{' ERROR' if s['isError'] else ''}")
        for child in sorted(children.get((s["segmentId"], s["spanId"]), []), key=lambda c: c["startTime"]):
            walk(child, depth + 1)

    for root in roots:
        walk(root, 0)
    return len(roots)


def engine_times_are_plausible(spans):
    """引擎 span 是事后生成的，确认它用的是写入日志的时间。跨主机部署时会受时钟偏差影响。"""
    by_id = {(s["segmentId"], s["spanId"]): s for s in spans}
    engine_spans = [s for s in spans if s["serviceCode"].endswith("-engine")]
    for s in engine_spans:
        parent = by_id.get((s["refs"][0]["parentSegmentId"], s["refs"][0]["parentSpanId"]))
        if not parent or not parent["startTime"] <= s["startTime"] <= parent["endTime"]:
            return False
    return bool(engine_spans)


def checks(spans):
    def has(service, component, kind=None):
        return any(s["serviceCode"] == service and component.lower() in s["component"].lower()
                   and kind in (None, s["type"]) for s in spans)

    def engine(service):
        return [s for s in spans if s["serviceCode"] == service]

    return {
        "HTTP 入口 (order-service)": has("order-service", "SpringMVC") or has("order-service", "Tomcat"),
        "Redis (order-service)": has("order-service", "Lettuce"),
        "MySQL (order-service)": has("order-service", "mysql"),
        # 自研插件若与自带插件拦截同一个方法，后者的 span 会消失
        "MySQL 事务提交 span 没有被挤掉": sum("Connection/commit" in s["endpointName"] for s in spans) == 2,
        "Kafka 生产 (order-service)": has("order-service", "kafka", "Exit"),
        "撮合引擎 (matching-engine)": bool(engine("matching-engine")),
        "Kafka 消费 (strategy-gateway)": has("strategy-gateway", "kafka", "Entry"),
        "MongoDB (strategy-gateway)": has("strategy-gateway", "mongodb"),
        "Redis (strategy-gateway)": has("strategy-gateway", "Lettuce"),
        "策略引擎 (strategy-engine)": bool(engine("strategy-engine")),
        "策略单回到撮合（共 2 笔委托）": len(engine("matching-engine")) == 2,
        "引擎 span 的时间落在客户端调用之内": engine_times_are_plausible(spans),
        "没有错误 span": not any(s["isError"] for s in spans),
    }


def main():
    wait_until_ready()
    print("下单：")
    # 先成交一笔建立均线（标记为 STRATEGY，不触发信号），再以 +50% 的价格成交触发信号
    order("SELL", 10_000, 1)
    order("BUY", 10_000, 1, source="STRATEGY")
    order("SELL", 15_000, 5)
    trace_id = uuid.uuid4().hex
    trigger = order("BUY", 15_000, 5, trace_id=trace_id)
    if not trigger["trades"]:
        sys.exit("trigger order did not trade")

    read_trace_id = uuid.uuid4().hex
    urllib.request.urlopen(urllib.request.Request(f"{ORDERS}/{trigger['orderId']}", headers=sw8(read_trace_id)),
                           timeout=20).close()
    result, spans = {}, []
    deadline = time.time() + 50
    while time.time() < deadline:
        spans = query_spans(trace_id)
        logs = query_logs(trace_id)
        read_logs = query_logs(read_trace_id)
        result = {**checks(spans), **value_checks(logs, trigger["orderId"]),
                  "日志：MySQL 查询返回的行": any("SELECT" in log and "status=FILLED" in log for log in read_logs)}
        if all(result.values()):
            break
        time.sleep(3)
    # 吃掉策略挂出的 SELL 5@15000，让订单簿恢复为空，脚本可以重复运行
    order("BUY", 15_000, 5, source="STRATEGY")
    if not spans:
        sys.exit("trace not found in OAP")

    print(f"\ntrace {trace_id}（{len(spans)} spans）：")
    result["所有 span 属于同一棵树"] = print_tree(spans) == 1
    print(f"\n日志（{len(logs)} 条）：")
    for log in logs + read_logs:
        print(f"  {log.strip()[:240]}")
    print()
    for name, ok in result.items():
        print(f"  {'PASS' if ok else 'FAIL'}  {name}")
    sys.exit(0 if all(result.values()) else 1)


if __name__ == "__main__":
    main()
