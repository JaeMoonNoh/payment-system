package com.payment.domain

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.test.assertEquals

/**
 * Phase 1: 상태 전이 규칙(State Machine) 검증.
 *
 * 아키텍처 문서의 상태 다이어그램을 테스트 코드로 1:1 매핑한다.
 * 허용된 전이만 성공하고, 그 외 전이는 예외를 던져야 한다.
 */
class PaymentStatusTransitionTest {

    // ── PENDING에서의 전이 ──

    @Test
    fun `PENDING → PROCESSING 전이 성공 — 워커 선점`() {
        val tx = createWithStatus(PaymentStatus.PENDING)

        tx.transitTo(PaymentStatus.PROCESSING)

        assertEquals(PaymentStatus.PROCESSING, tx.status)
    }

    @Test
    fun `PENDING → SUCCESS 전이 성공 — 웹훅 선처리`() {
        val tx = createWithStatus(PaymentStatus.PENDING)

        tx.transitTo(PaymentStatus.SUCCESS)

        assertEquals(PaymentStatus.SUCCESS, tx.status)
    }

    @Test
    fun `PENDING → FAILED 전이 성공 — 웹훅 선처리`() {
        val tx = createWithStatus(PaymentStatus.PENDING)

        tx.transitTo(PaymentStatus.FAILED)

        assertEquals(PaymentStatus.FAILED, tx.status)
    }

    // ── PROCESSING에서의 전이 ──

    @Test
    fun `PROCESSING → PENDING 전이 성공 — 워커 크래시 후 자가 치유`() {
        val tx = createWithStatus(PaymentStatus.PROCESSING)

        tx.transitTo(PaymentStatus.PENDING)

        assertEquals(PaymentStatus.PENDING, tx.status)
    }

    @Test
    fun `PROCESSING → SUCCESS 전이 성공 — PG 승인 확인`() {
        val tx = createWithStatus(PaymentStatus.PROCESSING)

        tx.transitTo(PaymentStatus.SUCCESS)

        assertEquals(PaymentStatus.SUCCESS, tx.status)
    }

    @Test
    fun `PROCESSING → FAILED 전이 성공 — PG 실패 확인`() {
        val tx = createWithStatus(PaymentStatus.PROCESSING)

        tx.transitTo(PaymentStatus.FAILED)

        assertEquals(PaymentStatus.FAILED, tx.status)
    }

    @Test
    fun `PROCESSING → CANCEL_PENDING 전이 성공 — 망취소 실패로 격리`() {
        val tx = createWithStatus(PaymentStatus.PROCESSING)

        tx.transitTo(PaymentStatus.CANCEL_PENDING)

        assertEquals(PaymentStatus.CANCEL_PENDING, tx.status)
    }

    @Test
    fun `PROCESSING → MANUAL_INTERVENTION 전이 성공 — Poison Pill`() {
        val tx = createWithStatus(PaymentStatus.PROCESSING)

        tx.transitTo(PaymentStatus.MANUAL_INTERVENTION)

        assertEquals(PaymentStatus.MANUAL_INTERVENTION, tx.status)
    }

    // ── CANCEL_PENDING에서의 전이 ──

    @Test
    fun `CANCEL_PENDING → CANCELED 전이 성공 — 취소 완료`() {
        val tx = createWithStatus(PaymentStatus.CANCEL_PENDING)

        tx.transitTo(PaymentStatus.CANCELED)

        assertEquals(PaymentStatus.CANCELED, tx.status)
    }

    @Test
    fun `CANCEL_PENDING → MANUAL_REFUND_REQUIRED 전이 성공 — 취소 재시도 한계 초과`() {
        val tx = createWithStatus(PaymentStatus.CANCEL_PENDING)

        tx.transitTo(PaymentStatus.MANUAL_REFUND_REQUIRED)

        assertEquals(PaymentStatus.MANUAL_REFUND_REQUIRED, tx.status)
    }

    // ── 터미널 상태에서의 전이 불가 ──

    @ParameterizedTest(name = "터미널 상태 {0}에서 어떤 전이도 불가")
    @EnumSource(
        value = PaymentStatus::class,
        names = ["SUCCESS", "FAILED", "CANCELED", "MANUAL_INTERVENTION", "MANUAL_REFUND_REQUIRED"],
    )
    fun `터미널 상태에서는 어떤 상태로도 전이할 수 없다`(terminalStatus: PaymentStatus) {
        val tx = createWithStatus(terminalStatus)

        PaymentStatus.entries.forEach { target ->
            // 💡 이 줄을 추가합니다! (자기 자신으로의 전이는 멱등성 덕분에 에러가 나지 않으므로 테스트 예외 처리)
            if (terminalStatus == target) return@forEach

            assertThrows<IllegalStateException> {
                tx.transitTo(target)
            }
        }
    }

    // ── 허용되지 않은 전이 ──

    @Test
    fun `PENDING → CANCEL_PENDING 전이 불가 — 결제되지 않은 건은 취소 격리 불가`() {
        val tx = createWithStatus(PaymentStatus.PENDING)

        assertThrows<IllegalStateException> {
            tx.transitTo(PaymentStatus.CANCEL_PENDING)
        }
    }

    @Test
    fun `PENDING → CANCELED 전이 불가`() {
        val tx = createWithStatus(PaymentStatus.PENDING)

        assertThrows<IllegalStateException> {
            tx.transitTo(PaymentStatus.CANCELED)
        }
    }

    @Test
    fun `PROCESSING → CANCELED 전이 불가 — 반드시 CANCEL_PENDING을 거쳐야 함`() {
        val tx = createWithStatus(PaymentStatus.PROCESSING)

        assertThrows<IllegalStateException> {
            tx.transitTo(PaymentStatus.CANCELED)
        }
    }

    // ── 헬퍼 ──

    private fun createWithStatus(status: PaymentStatus): PaymentTransaction =
        PaymentTransaction(orderId = "order-1", userId = 1L, cartId = 100L, status = status)
}
