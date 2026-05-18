package com.payment.port

// [기능 A] 결제 승인 응답 스펙
sealed class PgApprovalResult {
    data class Success(val pgTxId: String) : PgApprovalResult()
    data class Failed(val reason: String) : PgApprovalResult()
    data class Timeout(val reason: String) : PgApprovalResult()
}

// [기능 B] 단건 조회 응답 스펙
sealed class PgQueryResult {
    data class Success(val pgTxId: String) : PgQueryResult()
    data class Failed(val reason: String) : PgQueryResult()
    object NotFound : PgQueryResult()
    data class Timeout(val reason: String) : PgQueryResult()
    data class Error(val reason: String) : PgQueryResult()
}

// 💡 [기능 C] 망취소 응답 스펙 (새로 추가됨)
sealed class PgCancelResult {
    data class Success(val cancelTxId: String) : PgCancelResult()
    data class Failed(val reason: String) : PgCancelResult()
    data class Error(val reason: String) : PgCancelResult()
}

// 💡 다중 PG사 및 인프라 격리를 위한 도메인 포트
interface PaymentGatewayPort {
    // 기능 A: 결제 승인 요청
    suspend fun requestApproval(orderId: String): PgApprovalResult

    // 기능 B: 단건 조회 확인
    suspend fun checkStatus(orderId: String): PgQueryResult

    // 기능 C: 결제 취소 (망취소)
    suspend fun cancelPayment(orderId: String): PgCancelResult
}
