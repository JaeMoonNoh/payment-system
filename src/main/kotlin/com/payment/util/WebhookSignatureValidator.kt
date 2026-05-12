package com.payment.util

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Component
class WebhookSignatureValidator(
    // 💡 application.yml에 저장해둔 PG사 시크릿 키를 대칭키로 사용합니다.
    @Value("\${pg.api.key}") private val secretKey: String
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun isValid(payload: String, signature: String): Boolean {
        return try {
            // 1. HMAC-SHA256 알고리즘 초기화
            val mac = Mac.getInstance("HmacSHA256")
            val secretKeySpec = SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256")
            mac.init(secretKeySpec)
            
            // 2. 전달받은 Body(payload)를 우리 키로 직접 암호화
            val hash = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
            val expectedSignature = Base64.getEncoder().encodeToString(hash)
            
            // 3. 헤더로 넘어온 서명과 우리가 직접 만든 서명이 일치하는지 비교
            val isValid = expectedSignature == signature
            
            if (!isValid) {
                log.warn("🚨 웹훅 시그니처 검증 실패! (해킹 시도 의심) - 넘어온 서명: $signature")
            }
            
            isValid
        } catch (e: Exception) {
            log.error("시그니처 검증 중 에러 발생", e)
            false
        }
    }
}