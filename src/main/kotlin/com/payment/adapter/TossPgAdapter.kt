package com.payment.adapter

import com.payment.port.*
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.kotlin.circuitbreaker.executeSuspendFunction
import io.github.resilience4j.kotlin.retry.executeSuspendFunction
import io.github.resilience4j.retry.RetryRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import java.util.*

@Component
@Profile("prod", "dev")
class TossPgAdapter(
    builder: RestClient.Builder,
    @Value("\${pg.api.key}") private val apiKey: String,
    retryRegistry: RetryRegistry,
    circuitBreakerRegistry: CircuitBreakerRegistry
) : PaymentGatewayPort {

    private val restClient: RestClient = builder.build()
    private val log = LoggerFactory.getLogger(javaClass)
    private val encodedKey = Base64.getEncoder().encodeToString("$apiKey:".toByteArray())

    private val retry = retryRegistry.retry("pgApi")
    private val circuitBreaker = circuitBreakerRegistry.circuitBreaker("pgApi")

    override suspend fun requestApproval(orderId: String): PgApprovalResult {
        return try {
            retry.executeSuspendFunction {
                circuitBreaker.executeSuspendFunction {
                    val response = restClient.post()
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
                }
            }
        } catch (e: Exception) {
            log.error("🚨 PG사 승인 요청 최종 실패 - orderId: $orderId, reason: ${e.message}")
            PgApprovalResult.Timeout("PG 통신 실패 (Fallback 동작)")
        }
    }

    override suspend fun checkStatus(orderId: String): PgQueryResult {
        return try {
            retry.executeSuspendFunction {
                circuitBreaker.executeSuspendFunction {
                    val response = restClient.get()
                        .uri("https://api.tosspayments.com/v1/payments/orders/$orderId")
                        .header("Authorization", "Basic $encodedKey")
                        .retrieve()
                        .body<PgConfirmResponse>()
                    
                    PgQueryResult.Success(response?.paymentKey ?: "unknown")
                }
            }
        } catch (e: Exception) {
            log.error("🚨 PG사 단건 조회 최종 실패 - orderId: $orderId, reason: ${e.message}")
            PgQueryResult.Error("조회 실패 (Fallback 동작)")
        }
    }

    override suspend fun cancelPayment(orderId: String): PgCancelResult {
        return try {
            retry.executeSuspendFunction {
                circuitBreaker.executeSuspendFunction {
                    // 실제 취소 API 호출 로직이 들어갈 자리 (여기선 모킹)
                    PgCancelResult.Success("cancel-id")
                }
            }
        } catch (e: Exception) {
            log.error("🚨 PG사 망취소 최종 실패 - orderId: $orderId, reason: ${e.message}")
            PgCancelResult.Error("취소 실패 (Fallback 동작)")
        }
    }
}

data class PgConfirmResponse(val paymentKey: String, val status: String)
