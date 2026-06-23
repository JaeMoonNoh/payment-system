package com.payment.util

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Component
class WebhookSignatureValidator(
    // 💡 application.yml에 저장해둔 PG사 시크릿 키를 대칭키로 사용합니다.
    @Value("\${pg.api.key}") private val secretKey: String
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val allowedClockSkew = Duration.ofMinutes(5)

    fun isValid(payload: String, signature: String, timestamp: String): Boolean {
        return try {
            val signedAt = Instant.ofEpochSecond(timestamp.toLong())
            val now = Instant.now()
            val age = Duration.between(signedAt, now).abs()
            if (age > allowedClockSkew) {
                log.warn("웹훅 timestamp 허용 범위 초과")
                return false
            }

            val mac = Mac.getInstance("HmacSHA256")
            val secretKeySpec = SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256")
            mac.init(secretKeySpec)

            val signedPayload = "$timestamp.$payload"
            val expectedSignature = mac.doFinal(signedPayload.toByteArray(Charsets.UTF_8))
            val actualSignature = Base64.getDecoder().decode(signature)
            val isValid = MessageDigest.isEqual(expectedSignature, actualSignature)

            if (!isValid) log.warn("웹훅 시그니처 검증 실패")

            isValid
        } catch (e: Exception) {
            log.error("시그니처 검증 중 에러 발생", e)
            false
        }
    }
}
