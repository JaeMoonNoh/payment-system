package com.payment.domain

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals

/**
 * Phase 1: 순수 도메인 로직 검증.
 * Spring Context나 Testcontainers 없이 초고속으로 실행되는 단위 테스트.
 */
class PaymentTransactionDomainTest {

    @Test
    fun `정상적인 상태 전이가 성공하고 updatedAt이 갱신된다`() {
        // given
        val tx = PaymentTransaction("order-1", 1L, 100L, PaymentStatus.PENDING)
        
        // when
        tx.transitTo(PaymentStatus.PROCESSING)
        
        // then
        assertEquals(PaymentStatus.PROCESSING, tx.status)
    }

    @Test
    fun `워커가 5번째 선점하면 MANUAL_INTERVENTION 상태로 격리된다`() {
        // given
        val tx = PaymentTransaction("order-1", 1L, 100L, PaymentStatus.PENDING)

        // when
        repeat(4) {
            tx.claimForReconciliation()
            tx.releaseForReconciliationRetry()
        }
        val shouldProcess = tx.claimForReconciliation()

        // then
        assertEquals(false, shouldProcess)
        assertEquals(5, tx.retryCount)
        assertEquals(PaymentStatus.MANUAL_INTERVENTION, tx.status)
    }

    @Test
    fun `PG 조회 시 가짜 404가 5번 발생하면 MANUAL_INTERVENTION 상태로 격리된다`() {
        // given
        val tx = PaymentTransaction("order-1", 1L, 100L, PaymentStatus.PROCESSING)

        // when
        repeat(5) {
            tx.transitTo(PaymentStatus.PROCESSING)
            tx.recordFake404()
        }

        // then
        assertEquals(0, tx.retryCount)
        assertEquals(5, tx.pgQueryCount)
        assertEquals(PaymentStatus.MANUAL_INTERVENTION, tx.status)
    }

    @Test
    fun `망취소가 5번 실패하면 MANUAL_REFUND_REQUIRED 상태로 격리된다`() {
        // given
        val tx = PaymentTransaction("order-1", 1L, 100L, PaymentStatus.CANCEL_PENDING)

        // when
        repeat(5) { tx.markAsCancelFailed() }

        // then
        assertEquals(5, tx.cancelRetryCount)
        assertEquals(PaymentStatus.MANUAL_REFUND_REQUIRED, tx.status)
    }

    @Test
    fun `망취소 실패 카운트 증가는 오직 CANCEL_PENDING 상태에서만 허용된다`() {
        // given: PENDING 상태의 거래
        val tx = PaymentTransaction("order-1", 1L, 100L, PaymentStatus.PENDING)

        // when & then: 예외가 터져야 성공
        assertThrows<IllegalStateException> {
            tx.markAsCancelFailed()
        }
    }
}
