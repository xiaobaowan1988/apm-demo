package com.example.apm.strategygateway;

import com.example.apm.common.ClusterGateway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

@SpringBootApplication
public class StrategyGatewayApplication {

    @Bean
    ClusterGateway strategyEngineGateway(@Value("${strategy.hosts}") String hosts,
                                         @Value("${egress.host}") String egressHost,
                                         @Value("${strategy.timeout-ms}") long timeoutMs) {
        return new ClusterGateway(hosts, egressHost, timeoutMs);
    }

    /** classpath 上有 Apache HttpClient 5，RestClient 会使用它，对应 agent 的 httpclient-5.x 插件。 */
    @Bean
    RestClient orderClient(RestClient.Builder builder, @Value("${order-service.url}") String url) {
        return builder.baseUrl(url).build();
    }

    public static void main(String[] args) {
        SpringApplication.run(StrategyGatewayApplication.class, args);
    }
}
