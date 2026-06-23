package com.payment.domain

import java.time.LocalDateTime

/**
 * 순수 도메인 모델 — JPA/Spring 등 프레임워크 의존성 없음.
 * 모든 상태 전이 규칙과 비즈니스 불변식이 이 클래스 내부에 캡슐화됩니다.
 */
class PaymentTransaction(
    val orderId: String,
    val userId: Long,
    val cartId: Long,
    status: PaymentStatus = PaymentStatus.PENDING,
    retryCount: Int = 0,
    pgQueryCount: Int = 0,
    cancelRetryCount: Int = 0,
    val createdAt: LocalDateTime = LocalDateTime.now(),
    updatedAt: LocalDateTime = LocalDateTime.now()
) {
    var status: PaymentStatus = status
        protected set 

    var retryCount: Int = retryCount
        protected set

    var pgQueryCount: Int = pgQueryCount
        protected set

    var cancelRetryCount: Int = cancelRetryCount
        protected set

    var updatedAt: LocalDateTime = updatedAt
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

    // [행위 2-2] 워커 선점 횟수 기록 (Poison Pill)
    fun claimForReconciliation(): Boolean {
        check(this.status == PaymentStatus.PENDING || this.status == PaymentStatus.PROCESSING) {
            "보정 워커 선점은 PENDING 또는 PROCESSING 상태에서만 가능합니다."
        }

        this.retryCount++
        transitTo(PaymentStatus.PROCESSING)

        if (this.retryCount >= 5) {
            transitTo(PaymentStatus.MANUAL_INTERVENTION)
            return false
        }

        return true
    }

    // [행위 2-2] PG 조회 실패 후 다음 보정 사이클로 복귀
    fun releaseForReconciliationRetry() {
        check(this.status == PaymentStatus.PROCESSING) {
            "보정 재시도 복귀는 PROCESSING 상태에서만 가능합니다."
        }

        transitTo(PaymentStatus.PENDING)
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
