package com.payment.adapter

import com.payment.port.PaymentGatewayPort
import com.payment.port.PgApprovalResult
import com.payment.port.PgCancelResult
import com.payment.port.PgQueryResult
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

@Component
@Profile("!prod & !dev")
class DummyPgAdapter : PaymentGatewayPort {
    private val log = LoggerFactory.getLogger(javaClass)

    override suspend fun requestApproval(orderId: String): PgApprovalResult {
        log.info("[DummyPgAdapter] 결제 승인 요청 (orderId: $orderId)")
        delay(100) // 실제 통신처럼 약간의 지연
        return PgApprovalResult.Success("dummy-tx-id")
    }

    override suspend fun checkStatus(orderId: String): PgQueryResult {
        log.info("[DummyPgAdapter] 결제 단건 조회 (orderId: $orderId)")
        delay(100)
        return PgQueryResult.Success("dummy-tx-id")
    }

    override suspend fun cancelPayment(orderId: String): PgCancelResult {
        log.info("[DummyPgAdapter] 망취소 요청 (orderId: $orderId)")
        delay(100)
        return PgCancelResult.Success("dummy-cancel-id")
    }
}