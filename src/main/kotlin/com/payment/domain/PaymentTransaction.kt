package com.payment.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime

@Entity
@Table(name = "payment_transactions")
class PaymentTransaction(
    
    @Id
    @Column(name = "order_id", updatable = false)
    val orderId: String,

    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: Long,

    @Column(name = "cart_id", nullable = false, updatable = false)
    val cartId: Long,

    status: PaymentStatus = PaymentStatus.PENDING,
    retryCount: Int = 0,
    pgQueryCount: Int = 0,
    cancelRetryCount: Int = 0,
    
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: LocalDateTime = LocalDateTime.now()
) {
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    var status: PaymentStatus = status
        protected set 

    @Column(name = "retry_count", nullable = false)
    var retryCount: Int = retryCount
        protected set

    @Column(name = "pg_query_count", nullable = false)
    var pgQueryCount: Int = pgQueryCount
        protected set

    @Column(name = "cancel_retry_count", nullable = false)
    var cancelRetryCount: Int = cancelRetryCount
        protected set

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now()
        protected set

    // ─── 아래부터가 생략되었던 핵심 비즈니스 로직입니다 ───

    // [행위 1] 일반적인 상태 전이
    fun transitTo(target: PaymentStatus) {
        // 💡 멱등성 보장: 이미 목표 상태와 같으면 시간만 갱신하고 무시합니다. (PENDING -> PENDING 등)
        if (this.status == target) {
            this.updatedAt = LocalDateTime.now()
            return
        }
        check(status.canTransitTo(target)) { "상태 전이 불가: $status → $target" }
        this.status = target
        this.updatedAt = LocalDateTime.now()
    }

    // [행위 2-2] 워커 선점 실패 (Poison Pill)
    fun markAsFailedByWorker() {
        this.retryCount++
        if (this.retryCount >= 5) {
            transitTo(PaymentStatus.MANUAL_INTERVENTION)
        } else {
            // 💡 임계치 미달이면 다음 워커가 잡을 수 있도록 대기열로 돌려보냄
            transitTo(PaymentStatus.PENDING) 
        }
    }

    // [행위 2-3] 가짜 404 수신 시 처리
    fun recordFake404() {
        this.pgQueryCount++
        if (this.pgQueryCount >= 5) {
            transitTo(PaymentStatus.MANUAL_INTERVENTION)
        } else {
            // 💡 404도 일시적 오류이므로 대기열로 돌려보냄
            transitTo(PaymentStatus.PENDING) 
        }
    }

    // [행위 3-1] 망취소 실패 시 처리
    fun markAsCancelFailed() {
        check(this.status == PaymentStatus.CANCEL_PENDING) { "망취소 재시도는 CANCEL_PENDING 상태에서만 가능합니다." }
        
        this.cancelRetryCount++
        if (this.cancelRetryCount >= 5) {
            transitTo(PaymentStatus.MANUAL_REFUND_REQUIRED)
        } else {
            // 시간 갱신을 위해 재귀호출
            transitTo(PaymentStatus.CANCEL_PENDING)
        }
    }
}