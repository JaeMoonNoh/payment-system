package com.payment.domain

import com.payment.port.PaymentRepositoryPort
import com.payment.port.PgApprovalResult
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class PaymentResultApplier(
    private val paymentRepository: PaymentRepositoryPort,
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
        val current = paymentRepository.findById(orderId)
            ?: error("결제 건이 존재하지 않음: $orderId")

        return when (current.status) {
            PaymentStatus.SUCCESS -> AuthorizationResult.Approved(orderId)
            PaymentStatus.FAILED -> AuthorizationResult.Declined(orderId, "웹훅에 의해 실패 처리됨")
            else -> error("웹훅 Race 후 예상치 못한 상태: ${current.status}")
        }
    }
}
