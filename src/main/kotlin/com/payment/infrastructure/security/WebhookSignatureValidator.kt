package com.payment.infrastructure.security

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Component
class WebhookSignatureValidator(
    @Value("\${pg.webhook.secret:default-secret-key-for-local-dev}") 
    private val secretKey: String
) {
    /**
     * PG사에서 보낸 payload와 Header의 Signature가 일치하는지 검증합니다.
     */
    fun validate(payload: String, receivedSignature: String) {
        val algorithm = "HmacSHA256"
        val secretKeySpec = SecretKeySpec(secretKey.toByteArray(), algorithm)
        val mac = Mac.getInstance(algorithm).apply {
            init(secretKeySpec)
        }
        
        val calculatedHash = mac.doFinal(payload.toByteArray())
        val calculatedSignature = calculatedHash.joinToString("") { "%02x".format(it) }

        // Timing Attack 방지를 위해 MessageDigest.isEqual 사용
        if (!MessageDigest.isEqual(calculatedSignature.toByteArray(), receivedSignature.toByteArray())) {
            throw SecurityException("웹훅 시그니처 검증 실패: 유효하지 않은 요청입니다.")
        }
    }
}