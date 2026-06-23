package com.payment.infrastructure.db

import com.payment.domain.PaymentStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDateTime

/**
 * Spring Data JPA 전용 리포지토리.
 * 도메인 계층은 이 인터페이스를 직접 참조하지 않습니다.
 */
interface JpaPaymentRepository : JpaRepository<PaymentTransactionEntity, String> {

    @Query(
        """
        SELECT t FROM PaymentTransactionEntity t
        WHERE t.userId = :userId
          AND t.cartId = :cartId
          AND t.status IN :statuses
        """
    )
    fun findActiveByUserIdAndCartId(
        userId: Long,
        cartId: Long,
        statuses: List<PaymentStatus>
    ): PaymentTransactionEntity?

    @Modifying
    @Query(
        """
        UPDATE PaymentTransactionEntity t
        SET t.status = :newStatus, t.updatedAt = CURRENT_TIMESTAMP
        WHERE t.orderId = :orderId
          AND t.status = :expectedStatus
        """
    )
    fun updateStatusWithCondition(
        orderId: String,
        expectedStatus: PaymentStatus,
        newStatus: PaymentStatus,
    ): Int

    @Modifying(clearAutomatically = true)
    @Query(
        """
        UPDATE PaymentTransactionEntity t
        SET t.status = :newStatus,
            t.retryCount = :retryCount,
            t.pgQueryCount = :pgQueryCount,
            t.cancelRetryCount = :cancelRetryCount,
            t.updatedAt = :updatedAt
        WHERE t.orderId = :orderId
          AND t.status = :expectedStatus
        """
    )
    fun updateMutableFieldsWithCondition(
        @Param("orderId") orderId: String,
        @Param("expectedStatus") expectedStatus: PaymentStatus,
        @Param("newStatus") newStatus: PaymentStatus,
        @Param("retryCount") retryCount: Int,
        @Param("pgQueryCount") pgQueryCount: Int,
        @Param("cancelRetryCount") cancelRetryCount: Int,
        @Param("updatedAt") updatedAt: LocalDateTime,
    ): Int

    @Query(
        value = """
            SELECT * FROM payment_transactions
            WHERE (status = 'PENDING' AND created_at < NOW() - INTERVAL '3 minutes')
               OR (status = 'PROCESSING' AND updated_at < NOW() - INTERVAL '10 minutes')
            ORDER BY created_at ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true
    )
    fun findZombiesAndLock(@Param("limit") limit: Int): List<PaymentTransactionEntity>

    @Query(
        value = """
            SELECT * FROM payment_transactions
            WHERE status = 'CANCEL_PENDING'
            ORDER BY updated_at ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true
    )
    fun findCancellationsAndLock(@Param("limit") limit: Int): List<PaymentTransactionEntity>

    @Modifying(clearAutomatically = true)
    @Query("UPDATE PaymentTransactionEntity p SET p.status = :status WHERE p.orderId IN :orderIds")
    fun updateStatusBulk(
        @Param("orderIds") orderIds: List<String>,
        @Param("status") status: PaymentStatus
    ): Int

    @Modifying(clearAutomatically = true)
    @Query(
        """
        UPDATE PaymentTransactionEntity p
        SET p.status = :newStatus, p.updatedAt = CURRENT_TIMESTAMP
        WHERE p.orderId IN :orderIds
          AND p.status = :expectedStatus
        """
    )
    fun updateStatusBulkWithCondition(
        @Param("orderIds") orderIds: List<String>,
        @Param("expectedStatus") expectedStatus: PaymentStatus,
        @Param("newStatus") newStatus: PaymentStatus,
    ): Int
}
