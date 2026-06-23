package com.payment.adapter

import com.payment.config.PgApiProperties
import com.payment.port.*
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.kotlin.circuitbreaker.executeSuspendFunction
import io.github.resilience4j.kotlin.retry.executeSuspendFunction
import io.github.resilience4j.retry.RetryRegistry
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.body
import java.util.*

@Component
@Profile("prod", "dev")
class TossPgAdapter(
    builder: RestClient.Builder,
    pgApiProperties: PgApiProperties,
    retryRegistry: RetryRegistry,
    circuitBreakerRegistry: CircuitBreakerRegistry
) : PaymentGatewayPort {

    private val restClient: RestClient = builder.build()
    private val log = LoggerFactory.getLogger(javaClass)
    private val apiKey = pgApiProperties.requireKey()
    private val encodedKey = Base64.getEncoder().encodeToString("$apiKey:".toByteArray())

    private val approvalCircuitBreaker = circuitBreakerRegistry.circuitBreaker("pgApproval")
    private val queryRetry = retryRegistry.retry("pgQuery")
    private val queryCircuitBreaker = circuitBreakerRegistry.circuitBreaker("pgQuery")
    private val cancelRetry = retryRegistry.retry("pgCancel")
    private val cancelCircuitBreaker = circuitBreakerRegistry.circuitBreaker("pgCancel")

    override suspend fun requestApproval(orderId: String): PgApprovalResult {
        return try {
            approvalCircuitBreaker.executeSuspendFunction {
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

                response.toApprovalResult()
            }
        } catch (e: ResourceAccessException) {
            log.error("🚨 PG사 승인 요청 타임아웃/네트워크 실패 - orderId: $orderId, reason: ${e.message}")
            PgApprovalResult.Timeout("PG 승인 통신 실패 - 자동 재시도 없이 보정 워커로 위임")
        } catch (e: Exception) {
            log.error("🚨 PG사 승인 요청 최종 실패 - orderId: $orderId, reason: ${e.message}")
            PgApprovalResult.Timeout("PG 승인 통신 실패 - 자동 재시도 없이 보정 워커로 위임")
        }
    }

    override suspend fun checkStatus(orderId: String): PgQueryResult {
        return try {
            queryRetry.executeSuspendFunction {
                queryCircuitBreaker.executeSuspendFunction {
                    try {
                        val response = fetchPaymentByOrderId(orderId)
                        response.toQueryResult()
                    } catch (e: HttpClientErrorException.NotFound) {
                        PgQueryResult.NotFound
                    }
                }
            }
        } catch (e: ResourceAccessException) {
            log.error("🚨 PG사 단건 조회 타임아웃/네트워크 실패 - orderId: $orderId, reason: ${e.message}")
            PgQueryResult.Timeout("조회 타임아웃/네트워크 실패")
        } catch (e: Exception) {
            log.error("🚨 PG사 단건 조회 최종 실패 - orderId: $orderId, reason: ${e.message}")
            PgQueryResult.Error("조회 실패 (Fallback 동작)")
        }
    }

    override suspend fun cancelPayment(orderId: String): PgCancelResult {
        return try {
            cancelRetry.executeSuspendFunction {
                cancelCircuitBreaker.executeSuspendFunction {
                    try {
                        val payment = fetchPaymentByOrderId(orderId)
                        val response = restClient.post()
                            .uri("https://api.tosspayments.com/v1/payments/${payment.paymentKey}/cancel")
                            .header("Authorization", "Basic $encodedKey")
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(mapOf("cancelReason" to "망취소 재시도"))
                            .retrieve()
                            .body<PgCancelResponse>()

                        response.toCancelResult(payment.paymentKey)
                    } catch (e: HttpClientErrorException) {
                        PgCancelResult.Failed("취소 거부: HTTP ${e.statusCode.value()}")
                    }
                }
            }
        } catch (e: ResourceAccessException) {
            log.error("🚨 PG사 망취소 타임아웃/네트워크 실패 - orderId: $orderId, reason: ${e.message}")
            PgCancelResult.Error("취소 타임아웃/네트워크 실패")
        } catch (e: Exception) {
            log.error("🚨 PG사 망취소 최종 실패 - orderId: $orderId, reason: ${e.message}")
            PgCancelResult.Error("취소 실패 (Fallback 동작)")
        }
    }

    private fun fetchPaymentByOrderId(orderId: String): PgConfirmResponse {
        return restClient.get()
            .uri("https://api.tosspayments.com/v1/payments/orders/$orderId")
            .header("Authorization", "Basic $encodedKey")
            .retrieve()
            .body<PgConfirmResponse>()
            ?: throw RestClientException("PG 응답 body가 비어있습니다.")
    }

    private fun PgConfirmResponse?.toApprovalResult(): PgApprovalResult {
        if (this == null || paymentKey.isBlank()) {
            return PgApprovalResult.Failed("PG 승인 응답이 비어있습니다.")
        }

        return when (status.uppercase()) {
            "DONE" -> PgApprovalResult.Success(paymentKey)
            "ABORTED", "EXPIRED", "CANCELED" -> PgApprovalResult.Failed("PG 승인 실패 상태: $status")
            else -> PgApprovalResult.Failed("알 수 없는 PG 승인 상태: $status")
        }
    }

    private fun PgConfirmResponse.toQueryResult(): PgQueryResult {
        return when (status.uppercase()) {
            "DONE" -> PgQueryResult.Success(paymentKey)
            "ABORTED", "EXPIRED", "CANCELED" -> PgQueryResult.Failed("PG 결제 실패 상태: $status")
            else -> PgQueryResult.Error("알 수 없는 PG 결제 상태: $status")
        }
    }

    private fun PgCancelResponse?.toCancelResult(paymentKey: String): PgCancelResult {
        if (this == null) {
            return PgCancelResult.Failed("PG 취소 응답이 비어있습니다.")
        }

        return when (status.uppercase()) {
            "CANCELED" -> PgCancelResult.Success(cancelKey ?: paymentKey)
            "DONE" -> PgCancelResult.Failed("PG 취소 미완료 상태: $status")
            "ABORTED", "EXPIRED" -> PgCancelResult.Failed("PG 취소 실패 상태: $status")
            else -> PgCancelResult.Failed("알 수 없는 PG 취소 상태: $status")
        }
    }
}

data class PgConfirmResponse(val paymentKey: String, val status: String)
data class PgCancelResponse(val paymentKey: String? = null, val status: String, val cancelKey: String? = null)
