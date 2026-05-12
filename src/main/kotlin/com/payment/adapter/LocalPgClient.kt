package com.payment.adapter

import com.payment.port.PgApprovalResult
import com.payment.port.PgCancelResult
import com.payment.port.PgClient
import com.payment.port.PgQueryResult
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.util.UUID

@Component
@Profile("!prod") // 💡 운영 환경이 아닐 때만 작동하도록 보호
class LocalPgClient : PgClient {
    private val log = LoggerFactory.getLogger(javaClass)

    override suspend fun requestApproval(orderId: String): PgApprovalResult {
        log.info("[LocalPgClient] 결제 승인 요청 (orderId: $orderId)")
        delay(100) // 실제 통신처럼 약간의 지연
        return PgApprovalResult.Success(UUID.randomUUID().toString())
    }

    override suspend fun checkStatus(orderId: String): PgQueryResult {
        log.info("[LocalPgClient] 결제 단건 조회 (orderId: $orderId)")
        return PgQueryResult.Success(UUID.randomUUID().toString())
    }

    override suspend fun cancelPayment(orderId: String): PgCancelResult {
        log.info("[LocalPgClient] 망취소 요청 (orderId: $orderId)")
        return PgCancelResult.Success(UUID.randomUUID().toString())
    }
}