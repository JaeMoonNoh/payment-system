package com.payment.domain

import com.payment.port.PgQueryResult
import com.payment.support.FakePgClient
import com.payment.support.IntegrationTest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.time.LocalDateTime // 💡 LocalDateTime 임포트 추가
import kotlin.test.assertEquals

class ReconciliationWorkerTest : IntegrationTest() {

    @TestConfiguration
    class Config {
        @Bean
        fun pgClient() = FakePgClient()
    }

    @Autowired
    lateinit var reconciliationWorker: ReconciliationWorker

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
    fun `PG사 단건 조회 결과가 SUCCESS면 내부 상태도 SUCCESS로 동기화한다`() = runBlocking {
        // given: 💡 시간을 5분 전(과거)으로 조작하여 진짜 좀비처럼 만듭니다!
        val zombieTx = PaymentTransaction(
            orderId = "zombie-1",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5) 
        )
        paymentRepository.save(zombieTx)

        fakePgClient.setDefaultQueryResult(PgQueryResult.Success("pg-tx-123"))

        // when
        reconciliationWorker.healZombies()

        // then
        val healedTx = paymentRepository.findById("zombie-1").get()
        assertEquals(PaymentStatus.SUCCESS, healedTx.status)
    }

    @Test
    fun `PG사 응답이 가짜 404일 경우 실패 처리하지 않고 pgQueryCount만 1 증가시킨다`() = runBlocking {
        // given: 💡 여기도 시간을 5분 전으로 조작합니다!
        val zombieTx = PaymentTransaction(
            orderId = "zombie-2",
            userId = 1L,
            cartId = 100L,
            status = PaymentStatus.PENDING,
            createdAt = LocalDateTime.now().minusMinutes(5)
        )
        paymentRepository.save(zombieTx)

        fakePgClient.setDefaultQueryResult(PgQueryResult.NotFound)

        // when
        reconciliationWorker.healZombies()

        // then
        val healedTx = paymentRepository.findById("zombie-2").get()
        assertEquals(PaymentStatus.PENDING, healedTx.status) 
        assertEquals(1, healedTx.pgQueryCount) 
    }
}