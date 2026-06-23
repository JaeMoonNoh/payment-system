package com.payment.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.payment.domain.AuthorizationResult
import com.payment.domain.PaymentService
import com.payment.domain.WebhookStatusSynchronizer
import com.payment.util.WebhookSignatureValidator
import jakarta.validation.Valid
import jakarta.validation.Validator
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import kotlinx.coroutines.slf4j.MDCContext // 💡 필수 임포트
import kotlinx.coroutines.withContext      // 💡 필수 임포트
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController(
    private val paymentService: PaymentService,
    private val webhookSynchronizer: WebhookStatusSynchronizer,
    private val signatureValidator: WebhookSignatureValidator,
    private val objectMapper: ObjectMapper,
    private val beanValidator: Validator,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/authorize")
    suspend fun authorize(
        @Valid @RequestBody request: PaymentRequest
    ): ResponseEntity<PaymentResponse> = withContext(MDCContext()) { // 💡 전체 로직을 MDCContext로 감쌉니다.
        
        log.info("결제 승인 요청 수신 - userId: ${request.userId}, cartId: ${request.cartId}")

        val result = paymentService.authorize(
            userId = request.userId,
            cartId = request.cartId
        )

        when (result) {
            is AuthorizationResult.Approved -> 
                ResponseEntity.ok(PaymentResponse(result.orderId, "SUCCESS"))

            is AuthorizationResult.Declined -> 
                ResponseEntity.badRequest().body(PaymentResponse(result.orderId, "FAILED", result.reason))

            is AuthorizationResult.PendingRetry -> 
                ResponseEntity.status(HttpStatus.ACCEPTED).body(PaymentResponse(result.orderId, "PENDING"))

            is AuthorizationResult.Conflict -> 
                ResponseEntity.status(HttpStatus.CONFLICT).body(PaymentResponse(result.existingOrderId, "CONFLICT", "이미 진행 중인 결제가 있습니다."))
        }
    }

    @PostMapping("/webhook")
    suspend fun handleWebhook(
        @RequestHeader("X-PG-Signature") signature: String,
        @RequestHeader("X-PG-Timestamp") timestamp: String,
        @RequestBody payload: String 
    ): ResponseEntity<Unit> = withContext(MDCContext()) { // 💡 웹훅 처리도 Trace-ID가 끊기지 않게 감쌉니다.
        
        log.info("웹훅 수신됨")

        if (!signatureValidator.isValid(payload, signature, timestamp)) {
            log.warn("🚨 웹훅 서명 검증 실패")
            return@withContext ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        }

        log.info("✅ 웹훅 시그니처 검증 통과!")
        
        val webhookData = try {
            objectMapper.readValue<WebhookPayload>(payload)
        } catch (e: Exception) {
            log.error("🚨 웹훅 페이로드 파싱 실패", e)
            return@withContext ResponseEntity.badRequest().build()
        }

        val violations = beanValidator.validate(webhookData)
        if (violations.isNotEmpty()) {
            val invalidFields = violations.map { it.propertyPath.toString() }
            log.warn("웹훅 페이로드 검증 실패: fields={}", invalidFields)
            return@withContext ResponseEntity.badRequest().build()
        }

        try {
            val synced = webhookSynchronizer.sync(webhookData.orderId, webhookData.status)
            if (!synced) {
                log.warn("알 수 없는 웹훅 상태 수신: orderId=${webhookData.orderId}, status=${webhookData.status}")
                return@withContext ResponseEntity.badRequest().build()
            }
            log.info("✅ 웹훅 데이터 동기화 완료: orderId=${webhookData.orderId}")
            ResponseEntity.ok().build()
        } catch (e: Exception) {
            log.error("🚨 웹훅 상태 업데이트 중 에러 발생", e)
            ResponseEntity.internalServerError().build()
        }
    }
}

data class WebhookPayload(
    @field:NotBlank
    val orderId: String,

    @field:NotBlank
    val status: String,
)

data class PaymentRequest(
    @field:Positive
    val userId: Long,

    @field:Positive
    val cartId: Long,
)

data class PaymentResponse(val orderId: String, val status: String, val message: String? = null)
