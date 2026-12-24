FROM eclipse-temurin:21-jre

ARG MODULE
COPY ${MODULE}/target/app.jar /app/app.jar
WORKDIR /app
# add-opens 是 Aeron/Agrona 在 JDK 17+ 上的要求
ENTRYPOINT ["java", \
    "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED", \
    "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED", \
    "-jar", "/app/app.jar"]
