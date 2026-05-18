package com.payment.adapter

import com.payment.port.PgApprovalResult
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.client.AutoConfigureMockRestServiceServer
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus

@SpringBootTest
@AutoConfigureMockRestServiceServer
@ActiveProfiles("dev")
class TossPgAdapterResilienceTest {

    @Autowired
    lateinit var tossPgAdapter: TossPgAdapter

    @Autowired
    lateinit var mockServer: MockRestServiceServer

    @Test
    fun `PG사 서버 에러 시 3번 재시도 후 Fallback 메서드가 실행되어 Timeout 객체를 반환한다`() = runBlocking {
        // given
        mockServer.expect(
            ExpectedCount.times(3), 
            requestTo("https://api.tosspayments.com/v1/payments/key-in")
        ).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        // when
        val result = tossPgAdapter.requestApproval("test-retry-order-123")

        // then
        assertThat(result).isInstanceOf(PgApprovalResult.Timeout::class.java)
        
        val timeoutResult = result as PgApprovalResult.Timeout
        assertThat(timeoutResult.reason).contains("PG 통신 실패 (Fallback 동작)")

        mockServer.verify()
    }
}