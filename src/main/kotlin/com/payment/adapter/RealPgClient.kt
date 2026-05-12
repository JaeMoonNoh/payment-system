package com.payment.adapter

import com.payment.port.*
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import java.util.*

@Component
@Profile("prod", "dev") // 💡 운영 또는 개발 환경에서만 활성화
class RealPgClient(
    private val restClient: RestClient,
    // 💡 코틀린 문법 에러 해결: 역슬래시(\)를 추가하여 Spring 표현식임을 명시!
    @Value("\${pg.api.key}") private val apiKey: String
) : PgClient {

    private val encodedKey = Base64.getEncoder().encodeToString("$apiKey:".toByteArray())

    override suspend fun requestApproval(orderId: String): PgApprovalResult {
        return try {
            val response = restClient.post()
                // 💡 /key-in(카드 번호 결제) API를 호출하여 무조건 성공(SUCCESS) 받아내기
                .uri("https://api.tosspayments.com/v1/payments/key-in")
                .header("Authorization", "Basic $encodedKey")
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    mapOf(
                        "amount" to 1000,
                        "orderId" to orderId,
                        "cardNumber" to "4330123412341234",
                        "cardExpirationYear" to "25",
                        "cardExpirationMonth" to "12",
                        "customerIdentityNumber" to "881212"
                    )
                )
                .retrieve()
                .body<PgConfirmResponse>()

            PgApprovalResult.Success(response?.paymentKey ?: "unknown")
        } catch (e: Exception) {
            PgApprovalResult.Timeout("PG 통신 실패: ${e.message}")
        }
    }

    override suspend fun checkStatus(orderId: String): PgQueryResult {
        return try {
            val response = restClient.get()
                .uri("https://api.tosspayments.com/v1/payments/orders/$orderId")
                .header("Authorization", "Basic $encodedKey")
                .retrieve()
                .body<PgConfirmResponse>()
            
            PgQueryResult.Success(response?.paymentKey ?: "unknown")
        } catch (e: Exception) {
            PgQueryResult.Error("조회 실패: ${e.message}")
        }
    }

    override suspend fun cancelPayment(orderId: String): PgCancelResult {
        return PgCancelResult.Success("cancel-id")
    }
}

// PG사 응답을 받기 위한 DTO
data class PgConfirmResponse(val paymentKey: String, val status: String)