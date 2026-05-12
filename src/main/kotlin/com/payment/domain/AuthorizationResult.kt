package com.payment.domain

/**
 * 결제 승인 프로세스의 결과.
 *
 * when 표현식으로 분기하여 모든 케이스를 컴파일 타임에 강제한다.
 */
sealed interface AuthorizationResult {

    /** 결제 승인 성공 */
    data class Approved(val orderId: String) : AuthorizationResult

    /** PG사가 결제를 거절 */
    data class Declined(val orderId: String, val reason: String) : AuthorizationResult

    /** PG 타임아웃 — PENDING 유지, 워커가 후속 처리 */
    data class PendingRetry(val orderId: String) : AuthorizationResult

    /** 이미 진행 중인 결제 존재 */
    data class Conflict(val existingOrderId: String) : AuthorizationResult
}
