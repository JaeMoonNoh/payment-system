package com.payment.domain

import com.payment.port.PgApprovalResult
import com.payment.port.PgClient
import kotlinx.coroutines.runBlocking
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.dao.DataIntegrityViolationException
import java.util.UUID

/**
 * 결제 승인 TX 1: PENDING 생성 담당.
 *
 * Self-invocation 문제를 피하기 위해 TX 경계별로 빈을 분리한다.
 * 이 구조는 의도적이다 — 외부 PG 통신이 TX를 점유하지 않도록
 * TX 경계를 물리적으로 분리하는 설계.
 */
@Service
class PaymentTransactionCreator(
    private val paymentRepository: PaymentRepository,
) {
    @Transactional
    fun createPending(userId: Long, cartId: Long): PaymentTransaction? {
        // 1. 상태 조회
        val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId)
        if (activeOrder != null) return null

        // 2. 객체 생성 후 저장 (try-catch로 TOCTOU 방어)
        return try {
            val transaction = PaymentTransaction(
                orderId = UUID.randomUUID().toString(),
                userId = userId,
                cartId = cartId,
            )
            paymentRepository.save(transaction)
        } catch (e: DataIntegrityViolationException) {
            null // 유니크 인덱스 충돌 시 null 반환하여 Conflict 처리
        }
    }
}

/**
 * 결제 승인 TX 2: PG 결과 반영 담당.
 */
@Service
class PaymentResultApplier(
    private val paymentRepository: PaymentRepository,
) {
    /**
     * TX 2: PG 응답을 DB에 반영한다.
     *
     * 행위 1-3: 웹훅이 먼저 상태를 변경했다면 0 rows affected → 재조회.
     */
    @Transactional
    fun apply(orderId: String, pgResult: PgApprovalResult): AuthorizationResult {
        val newStatus = when (pgResult) {
            is PgApprovalResult.Success -> PaymentStatus.SUCCESS
            is PgApprovalResult.Failed -> PaymentStatus.FAILED
            is PgApprovalResult.Timeout -> return AuthorizationResult.PendingRetry(orderId)
        }

        val rowsAffected = paymentRepository.updateStatusWithCondition(
            orderId = orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = newStatus,
        )

        if (rowsAffected == 0) {
            return handleWebhookRace(orderId)
        }

        return when (newStatus) {
            PaymentStatus.SUCCESS -> AuthorizationResult.Approved(orderId)
            PaymentStatus.FAILED -> AuthorizationResult.Declined(orderId, (pgResult as PgApprovalResult.Failed).reason)
            else -> error("예상치 못한 상태: $newStatus")
        }
    }

    private fun handleWebhookRace(orderId: String): AuthorizationResult {
        val current = paymentRepository.findById(orderId).orElse(null)
            ?: error("결제 건이 존재하지 않음: $orderId")

        return when (current.status) {
            PaymentStatus.SUCCESS -> AuthorizationResult.Approved(orderId)
            PaymentStatus.FAILED -> AuthorizationResult.Declined(orderId, "웹훅에 의해 실패 처리됨")
            else -> error("웹훅 Race 후 예상치 못한 상태: ${current.status}")
        }
    }
}

/**
 * 결제 승인 서비스 (기능 A).
 *
 * TX 경계를 물리적으로 분리하여 외부 PG 통신이
 * DB 커넥션 풀을 점유하지 않도록 설계한다.
 *
 * 흐름: TX 1 (PENDING 생성) → No TX (PG 호출) → TX 2 (결과 반영)
 *
 * 이 메서드 자체는 @Transactional이 아니다.
 */
@Service
class PaymentService(
    private val transactionCreator: PaymentTransactionCreator,
    private val resultApplier: PaymentResultApplier,
    private val paymentRepository: PaymentRepository,
    private val pgClient: PgClient,
) {
    // 💡 Controller부터 Service까지 suspend로 연결하여 runBlocking 제거!
    suspend fun authorize(userId: Long, cartId: Long): AuthorizationResult {
        
        // ── TX 1: 이중 결제 확인 + PENDING 생성 (TOCTOU 방어 적용됨) ──
        val transaction = transactionCreator.createPending(userId, cartId)
            ?: return findActiveConflict(userId, cartId)

        // ── No TX Area: PG사 승인 API 호출 (suspend 네이티브 활용) ──
        val pgResult = pgClient.requestApproval(transaction.orderId)

        // ── TX 2: PG 응답에 따른 상태 반영 ──
        return resultApplier.apply(transaction.orderId, pgResult)
    }

    private fun findActiveConflict(userId: Long, cartId: Long): AuthorizationResult {
        // 💡 JPQL IN 절 파라미터 바인딩 수정 적용
        val activeStatuses = listOf(PaymentStatus.PENDING, PaymentStatus.PROCESSING)
        val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId, activeStatuses)
        
        return AuthorizationResult.Conflict(activeOrder?.orderId ?: "unknown")
    }
}
