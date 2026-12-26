# ---------- agent：官方 agent + 自研插件 ----------
# 启动时把 agent 复制到共享卷，业务容器只读挂载，业务镜像不需要改动
FROM apache/skywalking-java-agent:9.8.0-java21 AS agent

# Spring 6 的 MVC 插件默认不启用，缺少它 HTTP 入口就没有 Controller 级别的 endpoint
RUN cp /skywalking/agent/optional-plugins/apm-springmvc-annotation-6.x-plugin-*.jar /skywalking/agent/plugins/

# value-log-plugin：为 Aeron 传递 trace，给业务日志加上 trace ID 并上报，记录中间件读写和 Aeron 收发的实际值
# protocol-decoder：业务协议的解码类，供它使用
COPY value-log-plugin/target/value-log-plugin.jar protocol-decoder/target/protocol-decoder.jar /skywalking/agent/plugins/
RUN printf '%s\n' \
    '' \
    'plugin.valuelog.enabled=${SW_PLUGIN_VALUELOG_ENABLED:true}' \
    'plugin.valuelog.max_length=${SW_PLUGIN_VALUELOG_MAX_LENGTH:30000}' \
    'plugin.valuelog.max_total_length=${SW_PLUGIN_VALUELOG_MAX_TOTAL_LENGTH:3000000}' \
    'plugin.valuelog.max_rows=${SW_PLUGIN_VALUELOG_MAX_ROWS:10000}' \
    'plugin.valuelog.after_update_rows=${SW_PLUGIN_VALUELOG_AFTER_UPDATE_ROWS:100}' \
    'plugin.valuelog.sensitive_words=${SW_PLUGIN_VALUELOG_SENSITIVE_WORDS:none}' \
    'plugin.valuelog.mask_entire_record=${SW_PLUGIN_VALUELOG_MASK_ENTIRE_RECORD:false}' \
    'plugin.valuelog.http_exclude_headers=${SW_PLUGIN_VALUELOG_HTTP_EXCLUDE_HEADERS:authorization,proxy-authorization,cookie,set-cookie}' \
    'plugin.logback.trace_id=${SW_PLUGIN_LOGBACK_TRACE_ID:true}' \
    'plugin.logback.report=${SW_PLUGIN_LOGBACK_REPORT:true}' \
    'plugin.aeron.trace=${SW_PLUGIN_AERON_TRACE:true}' \
    'plugin.aeron.handoff_classes=${SW_PLUGIN_AERON_HANDOFF_CLASSES:}' \
    'plugin.aeron.timeout_ms=${SW_PLUGIN_AERON_TIMEOUT_MS:10000}' \
    'plugin.valuelog.aeron_decoder=${SW_PLUGIN_VALUELOG_AERON_DECODER:}' \
    >> /skywalking/agent/config/agent.config

ENV JAVA_TOOL_OPTIONS=
CMD ["sh", "-c", "rm -rf /shared/* && cp -r /skywalking/agent/. /shared/"]

# ---------- trace-tailer 和 log-tool ----------
FROM eclipse-temurin:21-jre AS app

ARG MODULE
COPY ${MODULE}/target/app.jar /app/app.jar
WORKDIR /app
# add-opens 是 Aeron/Agrona 在 JDK 17+ 上的要求
ENTRYPOINT ["java", \
    "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED", \
    "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED", \
    "-jar", "/app/app.jar"]
