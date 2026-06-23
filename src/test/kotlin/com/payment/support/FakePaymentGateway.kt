package com.payment.support

import com.payment.port.PgApprovalResult
import com.payment.port.PgCancelResult // 💡 취소 결과 임포트
import com.payment.port.PaymentGatewayPort
import com.payment.port.PgQueryResult
import kotlinx.coroutines.delay
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager

@Component
@Primary
class FakePaymentGatewayPort : PaymentGatewayPort {

    var wasTransactionActiveDuringLastCall = false
    var approvalCallCount = 0
    var queryCallCount = 0
    var cancelCallCount = 0

    private var defaultApprovalResult: PgApprovalResult = PgApprovalResult.Success("default-pg-tx")
    private var defaultQueryResult: PgQueryResult = PgQueryResult.Success("default-pg-tx")
    private var defaultCancelResult: PgCancelResult = PgCancelResult.Success("default-cancel-tx") // 💡 취소 기본값

    fun setDefaultApprovalResult(result: PgApprovalResult) { this.defaultApprovalResult = result }
    fun setDefaultQueryResult(result: PgQueryResult) { this.defaultQueryResult = result }
    fun setDefaultCancelResult(result: PgCancelResult) { this.defaultCancelResult = result } // 💡 취소 모킹

    fun reset() {
        wasTransactionActiveDuringLastCall = false
        approvalCallCount = 0
        queryCallCount = 0
        cancelCallCount = 0
        defaultApprovalResult = PgApprovalResult.Success("default-pg-tx")
        defaultQueryResult = PgQueryResult.Success("default-pg-tx")
        defaultCancelResult = PgCancelResult.Success("default-cancel-tx")
    }

    override suspend fun requestApproval(orderId: String): PgApprovalResult {
        approvalCallCount++
        recordTransactionState()
        delay(10)
        return defaultApprovalResult
    }

    override suspend fun checkStatus(orderId: String): PgQueryResult {
        queryCallCount++
        recordTransactionState()
        delay(10) 
        return defaultQueryResult
    }

    // 💡 [기능 C] 망취소 모킹 추가
    override suspend fun cancelPayment(orderId: String): PgCancelResult {
        cancelCallCount++
        recordTransactionState()
        delay(10)
        return defaultCancelResult
    }

    private fun recordTransactionState() {
        wasTransactionActiveDuringLastCall = TransactionSynchronizationManager.isActualTransactionActive()
    }
}
