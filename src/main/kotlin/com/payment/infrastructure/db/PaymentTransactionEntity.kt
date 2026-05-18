package com.payment.infrastructure.db

import com.payment.domain.PaymentStatus
import com.payment.domain.PaymentTransaction
import jakarta.persistence.*
import java.time.LocalDateTime

@Entity
@Table(name = "payment_transactions")
class PaymentTransactionEntity(
    @Id
    @Column(name = "order_id", updatable = false)
    val orderId: String,

    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: Long,

    @Column(name = "cart_id", nullable = false, updatable = false)
    val cartId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    var status: PaymentStatus,

    @Column(name = "retry_count", nullable = false)
    var retryCount: Int,

    @Column(name = "pg_query_count", nullable = false)
    var pgQueryCount: Int,

    @Column(name = "cancel_retry_count", nullable = false)
    var cancelRetryCount: Int,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: LocalDateTime,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime
) {
    // 💡 Entity → Domain 변환
    fun toDomain(): PaymentTransaction {
        return PaymentTransaction(
            orderId = this.orderId,
            userId = this.userId,
            cartId = this.cartId,
            status = this.status,
            retryCount = this.retryCount,
            pgQueryCount = this.pgQueryCount,
            cancelRetryCount = this.cancelRetryCount,
            createdAt = this.createdAt,
            updatedAt = this.updatedAt
        )
    }

    companion object {
        // 💡 Domain → Entity 변환
        fun fromDomain(domain: PaymentTransaction): PaymentTransactionEntity {
            return PaymentTransactionEntity(
                orderId = domain.orderId,
                userId = domain.userId,
                cartId = domain.cartId,
                status = domain.status,
                retryCount = domain.retryCount,
                pgQueryCount = domain.pgQueryCount,
                cancelRetryCount = domain.cancelRetryCount,
                createdAt = domain.createdAt,
                updatedAt = domain.updatedAt
            )
        }
    }
}
