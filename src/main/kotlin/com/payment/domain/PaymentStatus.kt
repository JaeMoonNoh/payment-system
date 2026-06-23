package com.payment.domain

/**
 * 아키텍처 문서의 상태 다이어그램(State Machine)을 코드로 1:1 매핑.
 */
enum class PaymentStatus {

    PENDING,
    PROCESSING,
    SUCCESS,
    FAILED,
    CANCEL_PENDING,
    CANCELED,
    MANUAL_INTERVENTION,
    MANUAL_REFUND_REQUIRED;

    fun blocksDuplicatePayment(): Boolean =
        this in DUPLICATE_PAYMENT_BLOCKING_STATUSES

    fun canTransitTo(target: PaymentStatus): Boolean =
        target in allowedTransitions

    private val allowedTransitions: Set<PaymentStatus>
        get() = when (this) {
            PENDING -> setOf(PROCESSING, SUCCESS, FAILED)
            PROCESSING -> setOf(PENDING, SUCCESS, FAILED, CANCEL_PENDING, MANUAL_INTERVENTION)
            CANCEL_PENDING -> setOf(CANCELED, MANUAL_REFUND_REQUIRED)
            // 터미널 상태에서는 어떤 상태로도 전이 불가
            SUCCESS, FAILED, CANCELED, MANUAL_INTERVENTION, MANUAL_REFUND_REQUIRED -> emptySet()
        }

    companion object {
        val DUPLICATE_PAYMENT_BLOCKING_STATUSES: List<PaymentStatus> = listOf(
            PENDING,
            PROCESSING,
            CANCEL_PENDING,
            MANUAL_INTERVENTION,
            MANUAL_REFUND_REQUIRED,
        )
    }
}
