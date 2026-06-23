package com.payment.port

import com.payment.domain.PaymentStatus
import com.payment.domain.PaymentTransaction

/**
 * 도메인 계층이 영속성 인프라에 요구하는 계약(Port).
 * 구현체(Adapter)는 infrastructure 패키지에 위치합니다.
 */
interface PaymentRepositoryPort {
    fun save(transaction: PaymentTransaction): PaymentTransaction
    fun saveAndFlush(transaction: PaymentTransaction): PaymentTransaction
    fun saveIfStatus(
        transaction: PaymentTransaction,
        expectedStatus: PaymentStatus,
    ): Int

    fun findById(orderId: String): PaymentTransaction?
    fun findActiveByUserIdAndCartId(
        userId: Long,
        cartId: Long,
        statuses: List<PaymentStatus> = PaymentStatus.DUPLICATE_PAYMENT_BLOCKING_STATUSES
    ): PaymentTransaction?

    fun updateStatusWithCondition(
        orderId: String,
        expectedStatus: PaymentStatus,
        newStatus: PaymentStatus,
    ): Int

    fun findZombiesAndLock(limit: Int): List<PaymentTransaction>
    fun findCancellationsAndLock(limit: Int): List<PaymentTransaction>

    fun updateStatusBulk(
        orderIds: List<String>,
        status: PaymentStatus
    ): Int

    fun updateStatusBulkWithCondition(
        orderIds: List<String>,
        expectedStatus: PaymentStatus,
        newStatus: PaymentStatus,
    ): Int

    fun deleteAll()
}
