# 镜像自带 agent，并通过 JAVA_TOOL_OPTIONS 挂载 -javaagent:/skywalking/agent/skywalking-agent.jar
FROM apache/skywalking-java-agent:9.8.0-java21

# Spring 6 的 MVC 插件默认不启用，缺少它 HTTP 入口就没有 Controller 级别的 endpoint
RUN cp /skywalking/agent/optional-plugins/apm-springmvc-annotation-6.x-plugin-*.jar /skywalking/agent/plugins/

ARG MODULE
COPY ${MODULE}/target/app.jar /app/app.jar
WORKDIR /app
# add-opens 是 Aeron/Agrona 在 JDK 17+ 上的要求
ENTRYPOINT ["java", \
    "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED", \
    "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED", \
    "-jar", "/app/app.jar"]
