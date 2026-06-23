package com.payment.support

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

// 💡 1. test 프로필을 강제로 활성화합니다.
@ActiveProfiles("test")
// 💡 2. application.yml의 그 어떤 설정보다 최우선으로 적용되도록 강제합니다.
@SpringBootTest(properties = [
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create"
])
@Testcontainers(disabledWithoutDocker = true)
abstract class IntegrationTest {

    companion object {
        @JvmStatic
        @Container
        val postgres = PostgreSQLContainer<Nothing>("postgres:15-alpine").apply {
            withDatabaseName("payment")
            withUsername("payment")
            withPassword("payment")
        }

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            // DB 접속 정보는 컨테이너가 뜰 때마다 포트가 바뀌므로 동적으로 주입
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }
}
