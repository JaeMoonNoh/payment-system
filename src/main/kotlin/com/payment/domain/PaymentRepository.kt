package com.payment.domain

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface PaymentRepository : JpaRepository<PaymentTransaction, String> {

    // [행위 1-1 방어] 진행 중인 Active 주문이 있는지 조회
    @Query(
        """
        SELECT t FROM PaymentTransaction t
        WHERE t.userId = :userId
          AND t.cartId = :cartId
          AND t.status IN :statuses
        """
    )
    fun findActiveByUserIdAndCartId(
        userId: Long, 
        cartId: Long, 
        statuses: List<PaymentStatus> = listOf(PaymentStatus.PENDING, PaymentStatus.PROCESSING)
    ): PaymentTransaction?

    // [행위 1-3 방어] 웹훅 레이스 컨디션 방어를 위한 조건부 업데이트
    @Modifying
    @Query(
        """
        UPDATE PaymentTransaction t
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
    fun findZombiesAndLock(@Param("limit") limit: Int): List<PaymentTransaction>

    // 💡 [행위 3 방어] 망취소 대상 논블로킹 선점 쿼리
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
    fun findCancellationsAndLock(@Param("limit") limit: Int): List<PaymentTransaction>

    // clearAutomatically = true: 영속성 컨텍스트(1차 캐시)를 초기화하여 데이터 정합성을 맞춥니다.
    @Modifying(clearAutomatically = true)
    @Query("UPDATE PaymentTransaction p SET p.status = :status WHERE p.orderId IN :orderIds")
    fun updateStatusBulk(
        @Param("orderIds") orderIds: List<String>, 
        @Param("status") status: PaymentStatus
    ): Int
}