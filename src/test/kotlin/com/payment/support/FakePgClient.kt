package com.payment.support

import com.payment.port.PgApprovalResult
import com.payment.port.PgCancelResult
import com.payment.port.PgClient
import com.payment.port.PgQueryResult
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 테스트 전용 Fake PG 클라이언트.
 *
 * Classicist TDD에서 외부 시스템 경계만 Fake로 대체한다.
 * Mock이 아닌 Fake — 사전 설정된 응답을 반환하는 인메모리 구현체.
 *
 * 추가로, 호출 시점의 TX 활성 상태를 기록하여
 * 행위 1-2 (PG 호출 시 DB 커넥션 비점유) 검증에 활용한다.
 */
class FakePgClient : PgClient {

    private val approvalResults = mutableMapOf<String, PgApprovalResult>()
    private val queryResults = mutableMapOf<String, PgQueryResult>()
    private val cancelResults = mutableMapOf<String, PgCancelResult>()

    private var defaultApprovalResult: PgApprovalResult? = null

    /** PG 호출 시점에 DB 트랜잭션이 활성 상태였는지 기록 */
    var wasTransactionActiveDuringLastCall = false
        private set

    // ── 응답 설정 ──

    fun approvalResultFor(orderId: String, result: PgApprovalResult) {
        approvalResults[orderId] = result
    }

    fun setDefaultApprovalResult(result: PgApprovalResult) {
        defaultApprovalResult = result
    }

    fun queryResultFor(orderId: String, result: PgQueryResult) {
        queryResults[orderId] = result
    }

    fun cancelResultFor(orderId: String, result: PgCancelResult) {
        cancelResults[orderId] = result
    }

    fun reset() {
        approvalResults.clear()
        queryResults.clear()
        cancelResults.clear()
        defaultApprovalResult = null
        wasTransactionActiveDuringLastCall = false
    }

    // ── PgClient 구현 ──

    override suspend fun requestApproval(orderId: String): PgApprovalResult {
        wasTransactionActiveDuringLastCall = TransactionSynchronizationManager.isActualTransactionActive()

        return approvalResults[orderId]
            ?: defaultApprovalResult
            ?: error("FakePgClient: approvalResult not configured for orderId=$orderId")
    }

    override suspend fun queryTransaction(orderId: String): PgQueryResult =
        queryResults[orderId]
            ?: error("FakePgClient: queryResult not configured for orderId=$orderId")

    override suspend fun cancelTransaction(orderId: String): PgCancelResult =
        cancelResults[orderId]
            ?: error("FakePgClient: cancelResult not configured for orderId=$orderId")
}
