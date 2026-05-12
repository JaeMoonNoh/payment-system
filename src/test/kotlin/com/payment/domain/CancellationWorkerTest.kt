package com.payment.domain

import com.payment.port.PgCancelResult
import com.payment.support.FakePgClient
import com.payment.support.IntegrationTest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.time.LocalDateTime
import kotlin.test.assertEquals

/**
 * Phase 4: 망취소 재시도 워커(Cancellation Worker) TDD 검증
 */
class CancellationWorkerTest : IntegrationTest() {

    @TestConfiguration
    class Config {
        @Bean
        fun pgClient() = FakePgClient()
    }

    // 💡 아직 CancellationWorker를 안 만들었으니 빨간 줄이 뜨는 게 정상입니다!
    @Autowired
    lateinit var cancellationWorker: CancellationWorker

    @Autowired
    lateinit var paymentRepository: PaymentRepository

    @Autowired
    lateinit var fakePgClient: FakePgClient

    @BeforeEach
    fun setUp() {
        paymentRepository.deleteAll()
        fakePgClient.reset()
    }

    @Test
    fun `망취소 대기열의 데이터를 PG사에 취소 요청하여 CANCELED로 상태를 변경한다`() = runBlocking {
        // given: 과거(5분 전)에 CANCEL_PENDING 상태로 멈춰버린 결제 건 생성
        val cancelTargetTx = PaymentTransaction(
            orderId = "cancel-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.CANCEL_PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5)
        )
        paymentRepository.save(cancelTargetTx)

        // PG사가 정상적으로 취소 성공 응답을 줌
        fakePgClient.setDefaultCancelResult(PgCancelResult.Success("cancel-ok-123"))

        // when: 망취소 워커 실행
        cancellationWorker.processCancellations()

        // then: 도메인 상태가 CANCELED(취소 완료)로 변경되어야 함
        val resultTx = paymentRepository.findById("cancel-1").get()
        assertEquals(PaymentStatus.CANCELED, resultTx.status)
    }

    @Test
    fun `PG사 취소 요청이 실패(타임아웃 등)하면 카운터만 증가하고 다시 CANCEL_PENDING으로 돌아온다`() = runBlocking {
        // given
        val cancelTargetTx = PaymentTransaction(
            orderId = "cancel-2",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.CANCEL_PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5)
        )
        paymentRepository.save(cancelTargetTx)

        // PG사 네트워크 오류 발생
        fakePgClient.setDefaultCancelResult(PgCancelResult.Error("Network Timeout"))

        // when
        cancellationWorker.processCancellations()

        // then: 상태는 유지, 카운터만 증가
        val resultTx = paymentRepository.findById("cancel-2").get()
        assertEquals(PaymentStatus.CANCEL_PENDING, resultTx.status)
        assertEquals(1, resultTx.cancelRetryCount)
    }
}