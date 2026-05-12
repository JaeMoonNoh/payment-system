package com.payment.domain

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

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
}