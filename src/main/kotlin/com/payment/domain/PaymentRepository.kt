package com.payment.domain

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

/**
 * 결제 트랜잭션 저장소.
 *
 * 각 쿼리 메서드는 특정 비즈니스 행위로부터 도출되었다.
 */
interface PaymentRepository : JpaRepository<PaymentTransaction, String> {

    /**
     * 이중 결제 차단 조회 (행위 1-1).
     *
     * 동일 유저+장바구니에 대해 진행 중인(Active) 건이 있는지 확인한다.
     * Active 상태: PENDING, PROCESSING (아직 최종 결과가 나지 않은 건)
     */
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

    /**
     * 상태 조건부 업데이트 (행위 1-3, 웹훅 Race Condition 방어).
     *
     * WHERE status = expectedStatus 조건으로 업데이트하여,
     * 웹훅이 먼저 상태를 변경한 경우 0 rows affected를 반환한다.
     *
     * @return 업데이트된 행 수 (0이면 이미 다른 곳에서 처리됨)
     */
    @Modifying
    @Query(
        """
        UPDATE PaymentTransaction t
        SET t.status = :newStatus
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
