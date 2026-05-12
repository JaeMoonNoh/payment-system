package com.payment.domain

import java.time.LocalDateTime

/**
 * DB 종속성이 1도 없는 순수 도메인 객체 (POJO).
 * 모든 필드는 외부에서 직접 변경할 수 없으며(private set), 오직 의미 있는 행위(메서드)를 통해서만 변경된다.
 */
class PaymentTransaction(
    val orderId: String,
    val userId: Long,
    val cartId: Long,
    // 괄호 안에서는 var/val을 빼고 생성용 파라미터로만 받습니다.
    status: PaymentStatus = PaymentStatus.PENDING,
    retryCount: Int = 0,
    pgQueryCount: Int = 0,
    cancelRetryCount: Int = 0,
    val createdAt: LocalDateTime = LocalDateTime.now()
) {
    // 💡 실제 프로퍼티 선언과 private set은 클래스 바디 안에서 수행합니다.
    var status: PaymentStatus = status
        private set

    var retryCount: Int = retryCount
        private set

    var pgQueryCount: Int = pgQueryCount
        private set

    var cancelRetryCount: Int = cancelRetryCount
        private set

    var updatedAt: LocalDateTime = LocalDateTime.now()
        private set

    // [행위 1] 일반적인 상태 전이
    fun transitTo(target: PaymentStatus) {
        check(status.canTransitTo(target)) { "상태 전이 불가: $status → $target" }
        this.status = target
        this.updatedAt = LocalDateTime.now()
    }

    // [행위 2-2] 워커 선점 실패 (Poison Pill)
    fun markAsFailedByWorker() {
        this.retryCount++
        this.updatedAt = LocalDateTime.now()
        if (this.retryCount >= 5) {
            transitTo(PaymentStatus.MANUAL_INTERVENTION)
        }
    }

    // [행위 2-3] 가짜 404 수신 시 처리
    fun recordFake404() {
        this.pgQueryCount++
        this.updatedAt = LocalDateTime.now()
        if (this.pgQueryCount >= 5) {
            transitTo(PaymentStatus.MANUAL_INTERVENTION)
        }
    }

    // [행위 3-1] 망취소 실패 시 처리
    fun markAsCancelFailed() {
        // 이 행위는 CANCEL_PENDING 상태에서만 일어나야 함
        check(this.status == PaymentStatus.CANCEL_PENDING) { "망취소 재시도는 CANCEL_PENDING 상태에서만 가능합니다." }
        
        this.cancelRetryCount++
        this.updatedAt = LocalDateTime.now()
        if (this.cancelRetryCount >= 5) {
            transitTo(PaymentStatus.MANUAL_REFUND_REQUIRED)
        }
    }
}