package com.payment.domain

import com.payment.port.PgApprovalResult
import com.payment.port.PgClient
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class PaymentTransactionCreator(
    private val paymentRepository: PaymentRepository,
) {
    @Transactional
    fun createPending(userId: Long, cartId: Long): PaymentTransaction? {
        val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId)
        if (activeOrder != null) return null

        return try {
            val transaction = PaymentTransaction(
                orderId = UUID.randomUUID().toString(),
                userId = userId,
                cartId = cartId,
            )
            paymentRepository.save(transaction)
        } catch (e: DataIntegrityViolationException) {
            null // TOCTOU 방어: 유니크 인덱스 충돌 시 500이 아닌 Conflict 처리를 위해 null 반환
        }
    }
}

@Service
class PaymentResultApplier(
    private val paymentRepository: PaymentRepository,
) {
    @Transactional
    fun apply(orderId: String, pgResult: PgApprovalResult): AuthorizationResult {
        val newStatus = when (pgResult) {
            is PgApprovalResult.Success -> PaymentStatus.SUCCESS
            is PgApprovalResult.Failed -> PaymentStatus.FAILED
            is PgApprovalResult.Timeout -> return AuthorizationResult.PendingRetry(orderId)
        }

        // 레이스 컨디션 방어 업데이트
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

@Service
class PaymentService(
    private val transactionCreator: PaymentTransactionCreator,
    private val resultApplier: PaymentResultApplier,
    private val paymentRepository: PaymentRepository,
    private val pgClient: PgClient,
) {
    // 💡 Controller부터 여기로 이어질 suspend 함수 (코루틴)
    suspend fun authorize(userId: Long, cartId: Long): AuthorizationResult {
        
        // ── TX 1: 이중 결제 확인 + PENDING 생성 ──
        val transaction = transactionCreator.createPending(userId, cartId)
            ?: return findActiveConflict(userId, cartId)

        // ── No TX Area: PG사 승인 API 호출 (suspend로 스레드 논블로킹) ──
        val pgResult = pgClient.requestApproval(transaction.orderId)

        // ── TX 2: PG 응답에 따른 상태 반영 ──
        return resultApplier.apply(transaction.orderId, pgResult)
    }

    private fun findActiveConflict(userId: Long, cartId: Long): AuthorizationResult {
        val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId)
        return AuthorizationResult.Conflict(activeOrder?.orderId ?: "unknown")
    }
}