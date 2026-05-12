package com.payment.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

@Configuration
class RestClientConfig {

    @Bean
    fun restClient(): RestClient {
        // 💡 자바 21의 가상 스레드와 잘 어울리는 JdkClientHttpRequestFactory 사용
        val factory = JdkClientHttpRequestFactory(
            HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build()
        )
        factory.setReadTimeout(Duration.ofSeconds(5)) // 읽기 타임아웃 5초 제한

        return RestClient.builder()
            .requestFactory(factory)
            .build()
    }
}