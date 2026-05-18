package com.payment.domain

import com.payment.config.WorkerProperties
import com.payment.port.PgQueryResult
import com.payment.support.FakePaymentGatewayPort
import com.payment.support.FakePaymentRepository
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import kotlin.test.assertEquals

class ReconciliationWorkerUnitTest {

    private lateinit var reconciliationWorker: ReconciliationWorker
    private lateinit var fakeRepository: FakePaymentRepository
    private lateinit var fakeGateway: FakePaymentGatewayPort

    @BeforeEach
    fun setUp() {
        fakeRepository = FakePaymentRepository()
        fakeGateway = FakePaymentGatewayPort()
        
        val processor = ReconciliationProcessor(fakeRepository)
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
        assertEquals(1, healedTx.pgQueryCount) 
    }
}
