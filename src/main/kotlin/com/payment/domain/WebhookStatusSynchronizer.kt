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
    fun sync(orderId: String, newStatusString: String) {
        val newStatus = resolveStatus(newStatusString) ?: return

        // 멱등적 업데이트: PENDING일 때만 변경하여 이미 처리된 건을 덮어쓰지 않음
        paymentRepository.updateStatusWithCondition(
            orderId = orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = newStatus
        )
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
