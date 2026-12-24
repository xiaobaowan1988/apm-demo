# ---------- 业务服务 ----------
# 镜像自带 agent，并通过 JAVA_TOOL_OPTIONS 挂载 -javaagent:/skywalking/agent/skywalking-agent.jar
FROM apache/skywalking-java-agent:9.8.0-java21 AS traced

# Spring 6 的 MVC 插件默认不启用，缺少它 HTTP 入口就没有 Controller 级别的 endpoint
RUN cp /skywalking/agent/optional-plugins/apm-springmvc-annotation-6.x-plugin-*.jar /skywalking/agent/plugins/

# 自研插件：为 Aeron 传递 trace，给业务日志加上 trace ID 并上报，并记录 MySQL、Redis、MongoDB 读写和 Aeron 收发的实际值，业务服务无需任何改动
COPY value-log-plugin/target/value-log-plugin.jar /skywalking/agent/plugins/
RUN printf '%s\n' \
    '' \
    'plugin.valuelog.enabled=${SW_PLUGIN_VALUELOG_ENABLED:true}' \
    'plugin.valuelog.max_length=${SW_PLUGIN_VALUELOG_MAX_LENGTH:2048}' \
    'plugin.valuelog.max_rows=${SW_PLUGIN_VALUELOG_MAX_ROWS:20}' \
    'plugin.valuelog.sensitive_words=${SW_PLUGIN_VALUELOG_SENSITIVE_WORDS:password,passwd,secret,token}' \
    'plugin.logback.trace_id=${SW_PLUGIN_LOGBACK_TRACE_ID:true}' \
    'plugin.logback.report=${SW_PLUGIN_LOGBACK_REPORT:true}' \
    'plugin.aeron.trace=${SW_PLUGIN_AERON_TRACE:true}' \
    'plugin.aeron.handoff_classes=${SW_PLUGIN_AERON_HANDOFF_CLASSES:}' \
    'plugin.aeron.timeout_ms=${SW_PLUGIN_AERON_TIMEOUT_MS:10000}' \
    'plugin.valuelog.aeron_decoder=${SW_PLUGIN_VALUELOG_AERON_DECODER:}' \
    >> /skywalking/agent/config/agent.config

ARG MODULE
COPY ${MODULE}/target/app.jar /app/app.jar
WORKDIR /app
# add-opens 是 Aeron/Agrona 在 JDK 17+ 上的要求
ENTRYPOINT ["java", \
    "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED", \
    "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED", \
    "-jar", "/app/app.jar"]

# ---------- 引擎和 trace-tailer：没有 agent ----------
FROM eclipse-temurin:21-jre AS plain

ARG MODULE
COPY ${MODULE}/target/app.jar /app/app.jar
WORKDIR /app
# add-opens 是 Aeron/Agrona 在 JDK 17+ 上的要求
ENTRYPOINT ["java", \
    "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED", \
    "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED", \
    "-jar", "/app/app.jar"]
