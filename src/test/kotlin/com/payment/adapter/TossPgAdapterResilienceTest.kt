package com.payment.adapter

import com.payment.port.PgApprovalResult
import com.payment.port.PgQueryResult
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.retry.RetryRegistry
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.client.RestClientTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.http.HttpStatus
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus

@RestClientTest(TossPgAdapter::class)
@ActiveProfiles("dev")
@TestPropertySource(properties = ["pg.api.key=test-api-key"])
class TossPgAdapterResilienceTest {

    @Autowired
    lateinit var tossPgAdapter: TossPgAdapter

    @Autowired
    lateinit var mockServer: MockRestServiceServer

    @Test
    fun `승인 API는 서버 에러가 발생해도 자동 재시도하지 않고 Timeout을 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/key-in")
        ).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        // when
        val result = tossPgAdapter.requestApproval("test-retry-order-123")

        // then
        assertThat(result).isInstanceOf(PgApprovalResult.Timeout::class.java)
        
        val timeoutResult = result as PgApprovalResult.Timeout
        assertThat(timeoutResult.reason).contains("자동 재시도 없이 보정 워커로 위임")

        mockServer.verify()
    }

    @Test
    fun `조회 API는 서버 에러 시 재시도 후 Error를 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.times(3),
            requestTo("https://api.tosspayments.com/v1/payments/orders/test-query-order-123")
        ).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        // when
        val result = tossPgAdapter.checkStatus("test-query-order-123")

        // then
        assertThat(result).isInstanceOf(PgQueryResult.Error::class.java)

        mockServer.verify()
    }

    @TestConfiguration
    class ResilienceTestConfig {
        @Bean
        fun retryRegistry(): RetryRegistry = RetryRegistry.ofDefaults()

        @Bean
        fun circuitBreakerRegistry(): CircuitBreakerRegistry = CircuitBreakerRegistry.ofDefaults()
    }
}
