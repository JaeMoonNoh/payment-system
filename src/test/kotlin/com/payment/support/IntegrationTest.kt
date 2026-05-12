package com.payment.support

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer

@SpringBootTest
abstract class IntegrationTest {

    companion object {
        // 💡 1. <Nothing> 제네릭 추가 완료
        // 💡 2. import 경로 정상화 완료
        @JvmStatic
        val postgres = PostgreSQLContainer<Nothing>("postgres:15-alpine").apply {
            withDatabaseName("payment")
            withUsername("payment")
            withPassword("payment")
            start() // 테스트 시작 전 컨테이너 띄우기
        }

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            // 💡 3. 띄워진 컨테이너의 접속 정보를 스프링 부트 설정에 덮어쓰기
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }
}