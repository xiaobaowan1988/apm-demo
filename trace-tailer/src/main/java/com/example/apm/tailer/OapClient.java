package com.example.apm.tailer;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * 通过 HTTP 直接上报 segment。不使用 agent：agent 创建的 span 只能取当前时间，
 * 而这里需要写入日志中的历史时间。
 */
final class OapClient {
    private static final int BATCH_SIZE = 500;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    private final URI uri;

    OapClient(String address) {
        this.uri = URI.create(address + "/v3/segments");
    }

    void send(List<EngineSegment> segments) throws IOException, InterruptedException {
        for (int i = 0; i < segments.size(); i += BATCH_SIZE) {
            byte[] body = json.writeValueAsBytes(segments.subList(i, Math.min(i + BATCH_SIZE, segments.size())));
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("OAP returned " + response.statusCode() + ": " + response.body());
            }
        }
    }
}
