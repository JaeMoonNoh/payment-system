package com.payment.domain

import com.payment.port.PaymentRepositoryPort
import com.payment.port.PgApprovalResult
import com.payment.support.FakePaymentGatewayPort
import com.payment.support.IntegrationTest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Phase 2: 결제 승인(기능 A) 비즈니스 행위 검증.
 *
 * Classicist TDD:
 * - 실제 PostgreSQL (Testcontainers)
 * - 내부 협력자(Repository, Service) 실제 사용
 * - 외부 경계(PG API)만 FakePaymentGatewayPort로 대체
 */
class PaymentAuthorizationTest : IntegrationTest() {

    @Autowired
    lateinit var paymentService: PaymentService

    @Autowired
    lateinit var paymentRepository: PaymentRepositoryPort

    @Autowired
    lateinit var resultApplier: PaymentResultApplier

    @Autowired
    lateinit var transactionCreator: PaymentTransactionCreator

    @Autowired
    lateinit var fakePaymentGatewayPort: FakePaymentGatewayPort

    @BeforeEach
    fun setUp() {
        paymentRepository.deleteAll()
        fakePaymentGatewayPort.reset()
    }

    // ══════════════════════════════════════════
    // 행위 1-1: 중복 결제 원천 차단 (이중 결제 방지)
    // ══════════════════════════════════════════

    @Test
    fun `동일 userId + cartId로 PENDING 건이 있으면 Conflict를 반환한다`() = runBlocking {
        // given: 첫 번째 결제가 PENDING으로 생성됨 (PG 타임아웃으로 PENDING 유지)
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Timeout("PG 응답 지연"))
        paymentService.authorize(userId = 1L, cartId = 100L)

        // when: 동일 유저+장바구니로 재시도
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then: 이중 결제 차단
        assertIs<AuthorizationResult.Conflict>(result)
    }

    @Test
    fun `다른 userId면 동일 cartId라도 결제가 허용된다`() = runBlocking {
        // given
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))
        paymentService.authorize(userId = 1L, cartId = 100L)

        // when: 다른 유저
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-2"))
        val result = paymentService.authorize(userId = 2L, cartId = 100L)

        // then: 다른 유저이므로 정상 처리
        assertIs<AuthorizationResult.Approved>(result)
    }

    @Test
    fun `이전 결제가 SUCCESS면 동일 userId + cartId로 새 결제가 가능하다`() = runBlocking {
        // given: 첫 결제 성공
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))
        val first = paymentService.authorize(userId = 1L, cartId = 100L)
        assertIs<AuthorizationResult.Approved>(first)

        // when: 같은 유저+장바구니로 새 결제
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-2"))
        val second = paymentService.authorize(userId = 1L, cartId = 100L)

        // then: 이전 건은 SUCCESS(터미널)이므로 새 결제 허용
        assertIs<AuthorizationResult.Approved>(second)
        assertNotEquals(
            (first as AuthorizationResult.Approved).orderId,
            (second as AuthorizationResult.Approved).orderId,
        )
    }

    // ══════════════════════════════════════════
    // 행위 1-2: 외부 통신 중 DB 커넥션 비점유
    // ══════════════════════════════════════════

    @Test
    fun `PG 승인 API 호출 시점에 활성 트랜잭션이 없어야 한다`() = runBlocking {
        // given: FakePaymentGatewayPort가 호출 시점의 TX 상태를 기록
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))

        // when
        paymentService.authorize(userId = 1L, cartId = 100L)

        // then: PG 호출 시점에 활성 TX가 없어야 함
        assertTrue(
            !fakePaymentGatewayPort.wasTransactionActiveDuringLastCall,
            "PG 호출 시점에 DB 트랜잭션이 활성 상태면 커넥션 풀 고갈 위험",
        )
    }

    // ══════════════════════════════════════════
    // 행위 1-3: PG 응답 결과의 멱등적 반영 (Webhook Race)
    // ══════════════════════════════════════════

    @Test
    fun `PG 승인 성공 시 상태가 SUCCESS로 변경된다`() = runBlocking {
        // given
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Success("pg-tx-1"))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Approved>(result)
        val saved = paymentRepository.findById(result.orderId)!!
        assertEquals(PaymentStatus.SUCCESS, saved.status)
    }

    @Test
    fun `PG 승인 실패 시 상태가 FAILED로 변경된다`() = runBlocking {
        // given
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Failed("잔액 부족"))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then
        assertIs<AuthorizationResult.Declined>(result)
        val saved = paymentRepository.findById(result.orderId)!!
        assertEquals(PaymentStatus.FAILED, saved.status)
    }

    @Test
    fun `PG 타임아웃 시 PENDING을 유지하고 PendingRetry를 반환한다`() = runBlocking {
        // given
        fakePaymentGatewayPort.setDefaultApprovalResult(PgApprovalResult.Timeout("3초 초과"))

        // when
        val result = paymentService.authorize(userId = 1L, cartId = 100L)

        // then: PENDING 유지 (워커가 후속 처리)
        assertIs<AuthorizationResult.PendingRetry>(result)
        val saved = paymentRepository.findById(result.orderId)!!
        assertEquals(PaymentStatus.PENDING, saved.status)
    }

    @Test
    fun `웹훅이 먼저 SUCCESS를 반영한 경우에도 결제 성공 응답을 반환한다`() = runBlocking {
        // given: PENDING 생성
        val pendingTx = transactionCreator.createPending(userId = 1L, cartId = 100L)!!

        // 웹훅이 먼저 SUCCESS로 변경 (시뮬레이션)
        paymentRepository.updateStatusWithCondition(
            orderId = pendingTx.orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = PaymentStatus.SUCCESS,
        )

        // when: TX 2 실행 — 0 rows affected
        val result = resultApplier.apply(
            pendingTx.orderId,
            PgApprovalResult.Success("pg-tx-1"),
        )

        // then: 웹훅이 먼저 처리했지만, 결제 성공 응답을 반환해야 함
        assertIs<AuthorizationResult.Approved>(result)
    }

    @Test
    fun `웹훅이 먼저 FAILED를 반영한 경우 결제 실패 응답을 반환한다`() = runBlocking {
        // given
        val pendingTx = transactionCreator.createPending(userId = 1L, cartId = 100L)!!

        // 웹훅이 FAILED로 먼저 변경
        paymentRepository.updateStatusWithCondition(
            orderId = pendingTx.orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = PaymentStatus.FAILED,
        )

        // when: TX 2 실행
        val result = resultApplier.apply(
            pendingTx.orderId,
            PgApprovalResult.Success("pg-tx-1"),
        )

        // then: 웹훅의 FAILED 상태를 존중
        assertIs<AuthorizationResult.Declined>(result)
    }
}