package com.payment.domain

import com.payment.port.PgApprovalResult
import com.payment.support.FakePaymentGatewayPort
import com.payment.support.FakePaymentRepository
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/**
 * 순수 단위 테스트 — Spring Context/DB 없이 Fake 객체만으로 비즈니스 로직을 검증합니다.
 *
 * Classicist TDD:
 * - 외부 경계(PG API): FakePaymentGatewayPort
 * - 영속성 경계(DB): FakePaymentRepository
 * - 나머지 도메인 협력자: 실제 객체 직접 생성 (new)
 */
class PaymentAuthorizationUnitTest {

    private lateinit var fakeRepository: FakePaymentRepository
    private lateinit var fakeGateway: FakePaymentGatewayPort
    private lateinit var paymentService: PaymentService
    private lateinit var transactionCreator: PaymentTransactionCreator
    private lateinit var resultApplier: PaymentResultApplier

    @BeforeEach
    fun setUp() {
        fakeRepository = FakePaymentRepository()
        fakeGateway = FakePaymentGatewayPort()

        transactionCreator = PaymentTransactionCreator(fakeRepository)
        resultApplier = PaymentResultApplier(fakeRepository)
        paymentService = PaymentService(transactionCreator, resultApplier, fakeGateway)
    }

    // ══════════════════════════════════════════
    // 행위 1-1: 중복 결제 원천 차단 (이중 결제 방지)
    // ══════════════════════════════════════════

    @Test
    fun `동일 userId + cartId로 PENDING 건이 있으면 Conflict를 반환한다`() = runBlocking {
        // given
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Timeout("PG 응답 지연"))
        paymentService.authorize(userId = 1L, cartId = 100L)

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Conflict>(result)
    }

    @ParameterizedTest(name = "{0} 상태의 기존 결제 건이 있으면 중복 결제를 차단한다")
    @EnumSource(
        value = PaymentStatus::class,
        names = ["PENDING", "PROCESSING", "CANCEL_PENDING", "MANUAL_INTERVENTION", "MANUAL_REFUND_REQUIRED"],
    )
    fun `정합성이 확정되지 않은 상태는 중복 결제를 차단한다`(blockingStatus: PaymentStatus) = runBlocking {
        // given
        fakeRepository.save(existingPayment(status = blockingStatus))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Conflict>(result)
        assertEquals("existing-order-$blockingStatus", result.existingOrderId)
    }

    @ParameterizedTest(name = "{0} 상태의 기존 결제 건은 새 결제를 허용한다")
    @EnumSource(
        value = PaymentStatus::class,
        names = ["SUCCESS", "FAILED", "CANCELED"],
    )
    fun `정합성이 확정된 상태는 새 결제를 허용한다`(settledStatus: PaymentStatus) = runBlocking {
        // given
        fakeRepository.save(existingPayment(status = settledStatus))
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-new"))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Approved>(result)
        assertNotEquals("existing-order-$settledStatus", result.orderId)
    }

    @Test
    fun `다른 userId면 동일 cartId라도 결제가 허용된다`() = runBlocking {
        // given
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))
        paymentService.authorize(userId = 1L, cartId = 100L)

        // when
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-2"))
        val result = paymentService.authorize(userId = 2L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Approved>(result)
    }

    @Test
    fun `이전 결제가 SUCCESS면 동일 userId + cartId로 새 결제가 가능하다`() = runBlocking {
        // given
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))
        val first = paymentService.authorize(userId = 1L, cartId = 100L)
        assertIs<AuthorizationResult.Approved>(first)

        // when
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-2"))
        val second = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Approved>(second)
        assertNotEquals(
            (first as AuthorizationResult.Approved).orderId,
            (second as AuthorizationResult.Approved).orderId,
        )
    }

    // ══════════════════════════════════════════
    // 행위 1-3: PG 응답 결과의 멱등적 반영
    // ══════════════════════════════════════════

    @Test
    fun `PG 승인 성공 시 상태가 SUCCESS로 변경된다`() = runBlocking {
        // given
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Approved>(result)
        val saved = fakeRepository.findById(result.orderId)!!
        assertEquals(PaymentStatus.SUCCESS, saved.status)
    }

    @Test
    fun `PG 승인 실패 시 상태가 FAILED로 변경된다`() = runBlocking {
        // given
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Failed("잔액 부족"))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Declined>(result)
        val saved = fakeRepository.findById(result.orderId)!!
        assertEquals(PaymentStatus.FAILED, saved.status)
    }

    @Test
    fun `PG 타임아웃 시 PENDING을 유지하고 PendingRetry를 반환한다`() = runBlocking {
        // given
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Timeout("3초 초과"))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.PendingRetry>(result)
        val saved = fakeRepository.findById(result.orderId)!!
        assertEquals(PaymentStatus.PENDING, saved.status)
    }

    @Test
    fun `PG 승인 API 호출 시점에는 활성 트랜잭션이 없어야 한다`() = runBlocking {
        // given
        fakeGateway.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))

        // when
        paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertEquals(false, fakeGateway.wasTransactionActiveDuringLastCall)
    }

    // ══════════════════════════════════════════
    // 행위 1-3: 웹훅 레이스 컨디션 방어
    // ══════════════════════════════════════════

    @Test
    fun `웹훅이 먼저 SUCCESS를 반영한 경우에도 결제 성공 응답을 반환한다`() = runBlocking {
        // given
        val pendingResult = transactionCreator.createPending(userId = 1L, cartId = 100L)
        val pendingTx = (pendingResult as CreatePendingResult.Created).transaction

        // 웹훅이 먼저 SUCCESS로 변경
        fakeRepository.updateStatusWithCondition(
            orderId = pendingTx.orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = PaymentStatus.SUCCESS,
        )

        // when
        val result = resultApplier.apply(pendingTx.orderId, PgApprovalResult.Success("pg-tx-1"))

        // then
        assertIs<AuthorizationResult.Approved>(result)
    }

    @Test
    fun `웹훅이 먼저 FAILED를 반영한 경우 결제 실패 응답을 반환한다`() = runBlocking {
        // given
        val pendingResult = transactionCreator.createPending(userId = 1L, cartId = 100L)
        val pendingTx = (pendingResult as CreatePendingResult.Created).transaction

        // 웹훅이 FAILED로 먼저 변경
        fakeRepository.updateStatusWithCondition(
            orderId = pendingTx.orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = PaymentStatus.FAILED,
        )

        // when
        val result = resultApplier.apply(pendingTx.orderId, PgApprovalResult.Success("pg-tx-1"))

        // then
        assertIs<AuthorizationResult.Declined>(result)
    }

    private fun existingPayment(status: PaymentStatus): PaymentTransaction =
        PaymentTransaction(
            orderId = "existing-order-$status",
            userId = 1L,
            cartId = 100L,
            status = status,
        )
}
