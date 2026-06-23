package com.payment.adapter

import com.payment.config.PgApiProperties
import com.payment.port.PgApprovalResult
import com.payment.port.PgCancelResult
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
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess

@RestClientTest(TossPgAdapter::class)
@ActiveProfiles("dev")
@TestPropertySource(properties = ["pg.api.key=test-api-key"])
class TossPgAdapterResilienceTest {

    @Autowired
    lateinit var tossPgAdapter: TossPgAdapter

    @Autowired
    lateinit var mockServer: MockRestServiceServer

    @Test
    fun `승인 API 응답 status가 DONE이면 Success를 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/key-in")
        ).andRespond(
            withSuccess("""{"paymentKey":"payment-key-1","status":"DONE"}""", MediaType.APPLICATION_JSON)
        )

        // when
        val result = tossPgAdapter.requestApproval("approval-order-1")

        // then
        assertThat(result).isEqualTo(PgApprovalResult.Success("payment-key-1"))
        mockServer.verify()
    }

    @Test
    fun `승인 API 응답 status가 실패 계열이면 Failed를 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/key-in")
        ).andRespond(
            withSuccess("""{"paymentKey":"payment-key-2","status":"ABORTED"}""", MediaType.APPLICATION_JSON)
        )

        // when
        val result = tossPgAdapter.requestApproval("approval-order-2")

        // then
        assertThat(result).isInstanceOf(PgApprovalResult.Failed::class.java)
        mockServer.verify()
    }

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
    fun `조회 API 응답 status가 DONE이면 Success를 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/orders/query-order-done")
        ).andRespond(
            withSuccess("""{"paymentKey":"payment-key-3","status":"DONE"}""", MediaType.APPLICATION_JSON)
        )

        // when
        val result = tossPgAdapter.checkStatus("query-order-done")

        // then
        assertThat(result).isEqualTo(PgQueryResult.Success("payment-key-3"))
        mockServer.verify()
    }

    @Test
    fun `조회 API 응답 status가 실패 계열이면 Failed를 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/orders/query-order-failed")
        ).andRespond(
            withSuccess("""{"paymentKey":"payment-key-4","status":"CANCELED"}""", MediaType.APPLICATION_JSON)
        )

        // when
        val result = tossPgAdapter.checkStatus("query-order-failed")

        // then
        assertThat(result).isInstanceOf(PgQueryResult.Failed::class.java)
        mockServer.verify()
    }

    @Test
    fun `조회 API가 404를 반환하면 NotFound로 매핑하고 재시도하지 않는다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/orders/query-order-404")
        ).andRespond(withStatus(HttpStatus.NOT_FOUND))

        // when
        val result = tossPgAdapter.checkStatus("query-order-404")

        // then
        assertThat(result).isSameAs(PgQueryResult.NotFound)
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

    @Test
    fun `취소 API는 orderId로 paymentKey를 조회한 뒤 Toss 취소 API를 호출한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/orders/cancel-order-1")
        ).andRespond(
            withSuccess("""{"paymentKey":"payment-key-cancel","status":"DONE"}""", MediaType.APPLICATION_JSON)
        )

        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/payment-key-cancel/cancel")
        ).andRespond(
            withSuccess("""{"paymentKey":"payment-key-cancel","status":"CANCELED","cancelKey":"cancel-key-1"}""", MediaType.APPLICATION_JSON)
        )

        // when
        val result = tossPgAdapter.cancelPayment("cancel-order-1")

        // then
        assertThat(result).isEqualTo(PgCancelResult.Success("cancel-key-1"))
        mockServer.verify()
    }

    @Test
    fun `취소 API가 4xx를 반환하면 Failed를 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/orders/cancel-order-2")
        ).andRespond(
            withSuccess("""{"paymentKey":"payment-key-cancel-2","status":"DONE"}""", MediaType.APPLICATION_JSON)
        )

        mockServer.expect(
            ExpectedCount.once(),
            requestTo("https://api.tosspayments.com/v1/payments/payment-key-cancel-2/cancel")
        ).andRespond(withStatus(HttpStatus.BAD_REQUEST))

        // when
        val result = tossPgAdapter.cancelPayment("cancel-order-2")

        // then
        assertThat(result).isInstanceOf(PgCancelResult.Failed::class.java)
        mockServer.verify()
    }

    @TestConfiguration
    class ResilienceTestConfig {
        @Bean
        fun retryRegistry(): RetryRegistry = RetryRegistry.ofDefaults()

        @Bean
        fun circuitBreakerRegistry(): CircuitBreakerRegistry = CircuitBreakerRegistry.ofDefaults()

        @Bean
        fun pgApiProperties(): PgApiProperties =
            PgApiProperties().apply { key = "test-api-key" }
    }
}
