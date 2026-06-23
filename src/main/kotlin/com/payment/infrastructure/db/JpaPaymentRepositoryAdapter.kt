package com.payment.infrastructure.db

import com.payment.domain.PaymentStatus
import com.payment.domain.PaymentTransaction
import com.payment.port.PaymentRepositoryPort
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Repository

/**
 * 도메인 포트(PaymentRepositoryPort)의 실제 구현체.
 * Entity ↔ Domain 변환을 내부에서 처리하여 도메인 계층의 JPA 무관성을 보장합니다.
 */
@Repository
class JpaPaymentRepositoryAdapter(
    private val jpaRepository: JpaPaymentRepository
) : PaymentRepositoryPort {

    override fun save(transaction: PaymentTransaction): PaymentTransaction {
        val entity = PaymentTransactionEntity.fromDomain(transaction)
        return jpaRepository.save(entity).toDomain()
    }

    override fun saveAndFlush(transaction: PaymentTransaction): PaymentTransaction {
        val entity = PaymentTransactionEntity.fromDomain(transaction)
        return jpaRepository.saveAndFlush(entity).toDomain()
    }

    override fun saveIfStatus(
        transaction: PaymentTransaction,
        expectedStatus: PaymentStatus,
    ): Int {
        return jpaRepository.updateMutableFieldsWithCondition(
            orderId = transaction.orderId,
            expectedStatus = expectedStatus,
            newStatus = transaction.status,
            retryCount = transaction.retryCount,
            pgQueryCount = transaction.pgQueryCount,
            cancelRetryCount = transaction.cancelRetryCount,
            updatedAt = transaction.updatedAt,
        )
    }

    override fun findById(orderId: String): PaymentTransaction? {
        return jpaRepository.findByIdOrNull(orderId)?.toDomain()
    }

    override fun findActiveByUserIdAndCartId(
        userId: Long,
        cartId: Long,
        statuses: List<PaymentStatus>
    ): PaymentTransaction? {
        return jpaRepository.findActiveByUserIdAndCartId(userId, cartId, statuses)?.toDomain()
    }

    override fun updateStatusWithCondition(
        orderId: String,
        expectedStatus: PaymentStatus,
        newStatus: PaymentStatus,
    ): Int {
        return jpaRepository.updateStatusWithCondition(orderId, expectedStatus, newStatus)
    }

    override fun findZombiesAndLock(limit: Int): List<PaymentTransaction> {
        return jpaRepository.findZombiesAndLock(limit).map { it.toDomain() }
    }

    override fun findCancellationsAndLock(limit: Int): List<PaymentTransaction> {
        return jpaRepository.findCancellationsAndLock(limit).map { it.toDomain() }
    }

    override fun updateStatusBulk(orderIds: List<String>, status: PaymentStatus): Int {
        return jpaRepository.updateStatusBulk(orderIds, status)
    }

    override fun updateStatusBulkWithCondition(
        orderIds: List<String>,
        expectedStatus: PaymentStatus,
        newStatus: PaymentStatus,
    ): Int {
        return jpaRepository.updateStatusBulkWithCondition(orderIds, expectedStatus, newStatus)
    }

    override fun deleteAll() {
        jpaRepository.deleteAll()
    }
}
