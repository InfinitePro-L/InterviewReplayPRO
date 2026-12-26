package com.interviewreplay.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * InterviewReplay 统一网关：
 * 所有前端请求先到 Gateway（默认 8088），按服务名 lb://interview-replay-api 转发到
 * 注册在 Nacos 的 api-service 实例；worker-service 独立部署，只消费 RocketMQ 消息，不暴露给网关。
 */
@SpringBootApplication
public class GatewayApplication {
    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
