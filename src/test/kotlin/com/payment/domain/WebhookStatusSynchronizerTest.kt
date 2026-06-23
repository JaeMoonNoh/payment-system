package com.payment.domain

import com.payment.support.FakePaymentRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebhookStatusSynchronizerTest {

    private lateinit var fakeRepository: FakePaymentRepository
    private lateinit var synchronizer: WebhookStatusSynchronizer

    @BeforeEach
    fun setUp() {
        fakeRepository = FakePaymentRepository()
        synchronizer = WebhookStatusSynchronizer(fakeRepository)
    }

    @Test
    fun `PENDING 상태 결제는 웹훅 SUCCESS로 성공 처리된다`() {
        // given
        fakeRepository.save(payment(status = PaymentStatus.PENDING))

        // when
        val synced = synchronizer.sync("webhook-order-1", "DONE")

        // then
        assertTrue(synced)
        assertEquals(PaymentStatus.SUCCESS, fakeRepository.findById("webhook-order-1")!!.status)
    }

    @Test
    fun `PROCESSING 상태 결제도 웹훅 SUCCESS로 성공 처리된다`() {
        // given
        fakeRepository.save(payment(status = PaymentStatus.PROCESSING))

        // when
        val synced = synchronizer.sync("webhook-order-1", "DONE")

        // then
        assertTrue(synced)
        assertEquals(PaymentStatus.SUCCESS, fakeRepository.findById("webhook-order-1")!!.status)
    }

    @Test
    fun `알 수 없는 웹훅 status는 거절하고 상태를 변경하지 않는다`() {
        // given
        fakeRepository.save(payment(status = PaymentStatus.PENDING))

        // when
        val synced = synchronizer.sync("webhook-order-1", "UNKNOWN_STATUS")

        // then
        assertFalse(synced)
        assertEquals(PaymentStatus.PENDING, fakeRepository.findById("webhook-order-1")!!.status)
    }

    @Test
    fun `이미 SUCCESS 처리된 주문의 중복 웹훅은 상태를 역행시키지 않는다`() {
        // given
        fakeRepository.save(payment(status = PaymentStatus.SUCCESS))

        // when
        val synced = synchronizer.sync("webhook-order-1", "FAILED")

        // then
        assertTrue(synced)
        assertEquals(PaymentStatus.SUCCESS, fakeRepository.findById("webhook-order-1")!!.status)
    }

    private fun payment(status: PaymentStatus): PaymentTransaction =
        PaymentTransaction(
            orderId = "webhook-order-1",
            userId = 1L,
            cartId = 100L,
            status = status,
        )
}
