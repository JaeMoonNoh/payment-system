package com.payment.domain

import com.payment.config.WorkerProperties
import com.payment.port.PgCancelResult
import com.payment.support.FakePaymentAlertPort
import com.payment.support.FakePaymentGatewayPort
import com.payment.support.FakePaymentRepository
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import kotlin.test.assertEquals

/**
 * Phase 4: 망취소 재시도 워커(Cancellation Worker) 순수 단위 테스트
 */
class CancellationWorkerUnitTest {

    private lateinit var cancellationWorker: CancellationWorker
    private lateinit var processor: CancellationProcessor
    private lateinit var fakeRepository: FakePaymentRepository
    private lateinit var fakeGateway: FakePaymentGatewayPort
    private lateinit var fakeAlertPort: FakePaymentAlertPort

    @BeforeEach
    fun setUp() {
        fakeRepository = FakePaymentRepository()
        fakeGateway = FakePaymentGatewayPort()
        fakeAlertPort = FakePaymentAlertPort()
        
        processor = CancellationProcessor(fakeRepository, fakeAlertPort)
        val properties = WorkerProperties(batchSize = 100, pollingDelayMs = 10000)
        cancellationWorker = CancellationWorker(processor, fakeGateway, properties)
    }

    @Test
    fun `망취소 대기열의 데이터를 PG사에 취소 요청하여 CANCELED로 상태를 변경한다`() = runBlocking {
        // given: 과거(5분 전)에 CANCEL_PENDING 상태로 멈춰버린 결제 건 생성
        val cancelTargetTx = PaymentTransaction(
            orderId = "cancel-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.CANCEL_PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(cancelTargetTx)

        // PG사가 정상적으로 취소 성공 응답을 줌
        fakeGateway.setDefaultCancelResult(PgCancelResult.Success("cancel-ok-123"))

        // when: 망취소 워커 실행
        cancellationWorker.processCancellations()

        // then: 도메인 상태가 CANCELED(취소 완료)로 변경되어야 함
        val resultTx = fakeRepository.findById("cancel-1")!!
        assertEquals(PaymentStatus.CANCELED, resultTx.status)
        assertEquals(0, resultTx.cancelRetryCount)
        assertEquals(0, fakeAlertPort.manualRefundRequiredAlerts.size)
    }

    @Test
    fun `망취소 API 호출 시점에는 활성 트랜잭션이 없어야 한다`() = runBlocking {
        // given
        val cancelTargetTx = PaymentTransaction(
            orderId = "cancel-boundary-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.CANCEL_PENDING,
        )
        fakeRepository.save(cancelTargetTx)

        fakeGateway.setDefaultCancelResult(PgCancelResult.Success("cancel-ok-123"))

        // when
        cancellationWorker.processCancellations()

        // then
        assertEquals(false, fakeGateway.wasTransactionActiveDuringLastCall)
    }

    @Test
    fun `PG사 취소 요청이 실패(타임아웃 등)하면 카운터만 증가하고 다시 CANCEL_PENDING으로 돌아온다`() = runBlocking {
        // given
        val cancelTargetTx = PaymentTransaction(
            orderId = "cancel-2",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.CANCEL_PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(cancelTargetTx)

        // PG사 네트워크 오류 발생
        fakeGateway.setDefaultCancelResult(PgCancelResult.Error("Network Timeout"))

        // when
        cancellationWorker.processCancellations()

        // then: 상태는 유지, 카운터만 증가
        val resultTx = fakeRepository.findById("cancel-2")!!
        assertEquals(PaymentStatus.CANCEL_PENDING, resultTx.status)
        assertEquals(1, resultTx.cancelRetryCount)
        assertEquals(0, fakeAlertPort.manualRefundRequiredAlerts.size)
    }

    @Test
    fun `망취소 실패가 5회에 도달하면 MANUAL_REFUND_REQUIRED 알림을 발송한다`() = runBlocking {
        // given
        val cancelTargetTx = PaymentTransaction(
            orderId = "cancel-3",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.CANCEL_PENDING,
            cancelRetryCount = 4,
        )
        fakeRepository.save(cancelTargetTx)

        fakeGateway.setDefaultCancelResult(PgCancelResult.Error("Network Timeout"))

        // when
        cancellationWorker.processCancellations()

        // then
        val resultTx = fakeRepository.findById("cancel-3")!!
        assertEquals(PaymentStatus.MANUAL_REFUND_REQUIRED, resultTx.status)
        assertEquals(5, resultTx.cancelRetryCount)
        assertEquals(1, fakeAlertPort.manualRefundRequiredAlerts.size)
        assertEquals("cancel-3", fakeAlertPort.manualRefundRequiredAlerts.single().orderId)
    }

    @Test
    fun `취소 처리 중 이미 수동 환불 상태가 된 건은 취소 성공 결과로 덮어쓰지 않는다`() {
        // given
        val tx = PaymentTransaction(
            orderId = "cancel-race-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.MANUAL_REFUND_REQUIRED,
        )
        fakeRepository.save(tx)

        // when
        processor.processGatheredResults(listOf("cancel-race-1" to PgCancelResult.Success("late-cancel")))

        // then
        val result = fakeRepository.findById("cancel-race-1")!!
        assertEquals(PaymentStatus.MANUAL_REFUND_REQUIRED, result.status)
    }

    @Test
    fun `취소 처리 중 이미 CANCELED가 된 건은 실패 결과로 cancelRetryCount를 증가시키지 않는다`() {
        // given
        val tx = PaymentTransaction(
            orderId = "cancel-race-2",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.CANCELED,
        )
        fakeRepository.save(tx)

        // when
        processor.processGatheredResults(listOf("cancel-race-2" to PgCancelResult.Error("late-error")))

        // then
        val result = fakeRepository.findById("cancel-race-2")!!
        assertEquals(PaymentStatus.CANCELED, result.status)
        assertEquals(0, result.cancelRetryCount)
    }
}
