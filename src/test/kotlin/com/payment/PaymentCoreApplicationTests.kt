package com.payment

import com.payment.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import com.payment.support.FakePgClient

class PaymentCoreApplicationTests : IntegrationTest() {

    @TestConfiguration
    class Config {
        @Bean
        fun pgClient() = FakePgClient()
    }

    @Autowired
    lateinit var context: ApplicationContext

    @Test
    fun `애플리케이션 컨텍스트가 정상 로딩된다`() {
        check(context.containsBean("paymentService")) {
            "PaymentService 빈이 로딩되어야 한다"
        }
    }
}
