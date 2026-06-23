package com.payment.domain

import com.payment.port.PaymentRepositoryPort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 웹훅 상태 동기화 전용 서비스.
 * PG사 웹훅으로 수신한 상태 문자열을 도메인 상태로 변환하고 멱등적으로 반영합니다.
 */
@Service
class WebhookStatusSynchronizer(
    private val paymentRepository: PaymentRepositoryPort,
) {
    @Transactional
    fun sync(orderId: String, newStatusString: String): Boolean {
        val newStatus = resolveStatus(newStatusString) ?: return false

        val pendingRows = paymentRepository.updateStatusWithCondition(
            orderId = orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = newStatus
        )

        if (pendingRows > 0) return true

        paymentRepository.updateStatusWithCondition(
            orderId = orderId,
            expectedStatus = PaymentStatus.PROCESSING,
            newStatus = newStatus
        )

        return true
    }

    /**
     * PG사 상태 문자열 → 도메인 상태 변환.
     * 알 수 없는 상태값은 null 반환하여 무시합니다.
     */
    private fun resolveStatus(rawStatus: String): PaymentStatus? {
        return when (rawStatus.uppercase()) {
            "SUCCESS", "DONE" -> PaymentStatus.SUCCESS
            "FAILED", "CANCELED" -> PaymentStatus.FAILED
            else -> null
        }
    }
}
