package com.payment.port

/**
 * PG사(결제대행사) API 통신을 위한 Port 인터페이스.
 *
 * 도메인 로직은 이 인터페이스에만 의존하며, 실제 PG사 구현체는 인프라 레이어에서 제공한다.
 * 테스트에서는 FakePgClient를 주입하여 외부 의존성 없이 행위를 검증한다.
 */
interface PgClient {

    /** [기능 A] PG사 결제 승인 요청 */
    suspend fun requestApproval(orderId: String): PgApprovalResult

    /** [기능 B] PG사 단건 거래 조회 — 상태 보정 워커가 사용 */
    suspend fun queryTransaction(orderId: String): PgQueryResult

    /** [기능 B, C] PG사 망취소 요청 */
    suspend fun cancelTransaction(orderId: String): PgCancelResult
}

/** PG사 승인 API 응답 */
sealed interface PgApprovalResult {
    /** 승인 성공 */
    data class Success(val pgTransactionId: String) : PgApprovalResult

    /** 승인 실패 (PG사가 명시적으로 거절) */
    data class Failed(val reason: String) : PgApprovalResult

    /** 네트워크 타임아웃 — 재시도하지 않고 워커에 위임 */
    data class Timeout(val message: String) : PgApprovalResult
}

/** PG사 단건 조회 API 응답 */
sealed interface PgQueryResult {
    /** 결제 승인 확인됨 */
    data class Success(val pgTransactionId: String) : PgQueryResult

    /** 결제 실패 확인됨 */
    data class Failed(val reason: String) : PgQueryResult

    /** 404 — "지금 이 순간 확인할 수 없다" (가짜 404 가능성) */
    data object NotFound : PgQueryResult

    /** 네트워크 에러 */
    data class Error(val message: String) : PgQueryResult
}

/** PG사 취소 API 응답 */
sealed interface PgCancelResult {
    /** 취소 성공 */
    data class Success(val pgTransactionId: String) : PgCancelResult

    /** 취소 실패 — CANCEL_PENDING으로 격리 후 재시도 */
    data class Failed(val reason: String) : PgCancelResult
}
