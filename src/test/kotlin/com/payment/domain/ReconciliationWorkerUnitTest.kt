package com.payment.domain

import com.payment.config.WorkerProperties
import com.payment.port.PgQueryResult
import com.payment.support.FakePaymentAlertPort
import com.payment.support.FakePaymentGatewayPort
import com.payment.support.FakePaymentRepository
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import kotlin.test.assertEquals

class ReconciliationWorkerUnitTest {

    private lateinit var reconciliationWorker: ReconciliationWorker
    private lateinit var processor: ReconciliationProcessor
    private lateinit var fakeRepository: FakePaymentRepository
    private lateinit var fakeGateway: FakePaymentGatewayPort
    private lateinit var fakeAlertPort: FakePaymentAlertPort

    @BeforeEach
    fun setUp() {
        fakeRepository = FakePaymentRepository()
        fakeGateway = FakePaymentGatewayPort()
        fakeAlertPort = FakePaymentAlertPort()
        
        processor = ReconciliationProcessor(fakeRepository, fakeAlertPort)
        val properties = WorkerProperties(batchSize = 100, pollingDelayMs = 10000)
        reconciliationWorker = ReconciliationWorker(processor, fakeGateway, properties)
    }

    @Test
    fun `PG사 단건 조회 결과가 SUCCESS면 내부 상태도 SUCCESS로 동기화한다`() = runBlocking {
        // given: 시간을 5분 전(과거)으로 조작하여 진짜 좀비처럼 만듭니다!
        val zombieTx = PaymentTransaction(
            orderId = "zombie-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(zombieTx)

        fakeGateway.setDefaultQueryResult(PgQueryResult.Success("pg-tx-123"))

        // when
        reconciliationWorker.healZombies()

        // then
        val healedTx = fakeRepository.findById("zombie-1")!!
        assertEquals(PaymentStatus.SUCCESS, healedTx.status)
        assertEquals(1, healedTx.retryCount)
    }

    @Test
    fun `PG 단건 조회 호출 시점에는 활성 트랜잭션이 없어야 한다`() = runBlocking {
        // given
        val zombieTx = PaymentTransaction(
            orderId = "tx-boundary-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(zombieTx)

        fakeGateway.setDefaultQueryResult(PgQueryResult.Success("pg-tx-123"))

        // when
        reconciliationWorker.healZombies()

        // then
        assertEquals(false, fakeGateway.wasTransactionActiveDuringLastCall)
    }

    @Test
    fun `PG사 응답이 가짜 404일 경우 실패 처리하지 않고 pgQueryCount만 1 증가시킨다`() = runBlocking {
        // given: 여기도 시간을 5분 전으로 조작합니다!
        val zombieTx = PaymentTransaction(
            orderId = "zombie-2",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(zombieTx)

        fakeGateway.setDefaultQueryResult(PgQueryResult.NotFound)

        // when
        reconciliationWorker.healZombies()

        // then
        val healedTx = fakeRepository.findById("zombie-2")!!
        assertEquals(PaymentStatus.PENDING, healedTx.status) 
        assertEquals(1, healedTx.retryCount)
        assertEquals(1, healedTx.pgQueryCount) 
    }

    @Test
    fun `PG사 조회 타임아웃은 retryCount를 추가 증가시키지 않고 PENDING으로 복귀시킨다`() = runBlocking {
        // given
        val zombieTx = PaymentTransaction(
            orderId = "zombie-3",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(zombieTx)

        fakeGateway.setDefaultQueryResult(PgQueryResult.Timeout("PG timeout"))

        // when
        reconciliationWorker.healZombies()

        // then
        val healedTx = fakeRepository.findById("zombie-3")!!
        assertEquals(PaymentStatus.PENDING, healedTx.status)
        assertEquals(1, healedTx.retryCount)
        assertEquals(0, healedTx.pgQueryCount)
    }

    @Test
    fun `워커 선점 횟수가 5회에 도달하면 PG 조회 없이 MANUAL_INTERVENTION으로 격리한다`() = runBlocking {
        // given
        val poisonPillTx = PaymentTransaction(
            orderId = "zombie-4",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            retryCount = 4,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(poisonPillTx)

        // when
        reconciliationWorker.healZombies()

        // then
        val healedTx = fakeRepository.findById("zombie-4")!!
        assertEquals(PaymentStatus.MANUAL_INTERVENTION, healedTx.status)
        assertEquals(5, healedTx.retryCount)
        assertEquals(0, fakeGateway.queryCallCount)
        assertEquals(1, fakeAlertPort.manualInterventionAlerts.size)
        assertEquals("zombie-4", fakeAlertPort.manualInterventionAlerts.single().orderId)
    }

    @Test
    fun `PG 조회 404가 5회에 도달하면 MANUAL_INTERVENTION 알림을 발송한다`() = runBlocking {
        // given
        val tx = PaymentTransaction(
            orderId = "zombie-5",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            pgQueryCount = 4,
            createdAt = LocalDateTime.now().minusMinutes(5),
            updatedAt = LocalDateTime.now().minusMinutes(5)
        )
        fakeRepository.save(tx)

        fakeGateway.setDefaultQueryResult(PgQueryResult.NotFound)

        // when
        reconciliationWorker.healZombies()

        // then
        val result = fakeRepository.findById("zombie-5")!!
        assertEquals(PaymentStatus.MANUAL_INTERVENTION, result.status)
        assertEquals(5, result.pgQueryCount)
        assertEquals(1, fakeAlertPort.manualInterventionAlerts.size)
        assertEquals("zombie-5", fakeAlertPort.manualInterventionAlerts.single().orderId)
    }

    @Test
    fun `PG 조회 중 이미 SUCCESS 처리된 건은 워커 실패 결과로 덮어쓰지 않는다`() {
        // given
        val tx = PaymentTransaction(
            orderId = "race-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PROCESSING,
        )
        fakeRepository.save(tx)

        fakeRepository.updateStatusWithCondition(
            orderId = "race-1",
            expectedStatus = PaymentStatus.PROCESSING,
            newStatus = PaymentStatus.SUCCESS,
        )

        // when
        processor.processGatheredResults(listOf("race-1" to PgQueryResult.Failed("late failed result")))

        // then
        val result = fakeRepository.findById("race-1")!!
        assertEquals(PaymentStatus.SUCCESS, result.status)
    }

    @Test
    fun `PG 조회 중 이미 SUCCESS 처리된 건은 404 결과로 pgQueryCount를 증가시키지 않는다`() {
        // given
        val tx = PaymentTransaction(
            orderId = "race-2",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PROCESSING,
        )
        fakeRepository.save(tx)

        fakeRepository.updateStatusWithCondition(
            orderId = "race-2",
            expectedStatus = PaymentStatus.PROCESSING,
            newStatus = PaymentStatus.SUCCESS,
        )

        // when
        processor.processGatheredResults(listOf("race-2" to PgQueryResult.NotFound))

        // then
        val result = fakeRepository.findById("race-2")!!
        assertEquals(PaymentStatus.SUCCESS, result.status)
        assertEquals(0, result.pgQueryCount)
    }
}
