package com.example.apm.order;

import com.example.apm.common.ClusterGateway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class OrderApplication {

    @Bean
    ClusterGateway matchingGateway(@Value("${matching.hosts}") String hosts,
                                   @Value("${egress.host}") String egressHost,
                                   @Value("${matching.timeout-ms}") long timeoutMs) {
        return new ClusterGateway(hosts, egressHost, timeoutMs);
    }

    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }
}
