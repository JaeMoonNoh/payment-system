package com.payment.util

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class WebhookSignatureValidatorTest {

    // 테스트용 가짜 시크릿 키
    private val testSecretKey = "test_sk_mock_secret_key_12345"
    private val validator = WebhookSignatureValidator(testSecretKey)

    @Test
    fun `정상적인 페이로드와 올바른 서명이 주어지면 true를 반환한다`() {
        // given: 토스페이먼츠가 보낼 법한 웹훅 페이로드
        val payload = """{"orderId": "ORD-123", "status": "DONE"}"""
        
        // 올바른 서명 생성 (토스 서버가 한다고 가정)
        val validSignature = generateMockSignature(payload, testSecretKey)

        // when
        val isValid = validator.isValid(payload, validSignature)

        // then: 검증 통과
        assertTrue(isValid, "올바른 서명은 통과해야 합니다.")
    }

    @Test
    fun `해커가 페이로드를 조작하면 서명이 일치하지 않아 false를 반환한다`() {
        // given: 원래 결제 금액은 1000원인데, 해커가 0원으로 조작해서 보냄
        val originalPayload = """{"orderId": "ORD-123", "amount": 1000}"""
        val validSignature = generateMockSignature(originalPayload, testSecretKey)

        // 해커가 조작한 페이로드 (서명은 훔쳐온 원래 서명을 그대로 씀)
        val hackedPayload = """{"orderId": "ORD-123", "amount": 0}"""

        // when
        val isValid = validator.isValid(hackedPayload, validSignature)

        // then: 검증 실패 (방어 성공!)
        assertFalse(isValid, "페이로드가 1글자라도 변경되면 서명이 깨져서 실패해야 합니다.")
    }

    @Test
    fun `해커가 임의의 서명을 만들어 보내면 false를 반환한다`() {
        // given
        val payload = """{"orderId": "ORD-123", "status": "DONE"}"""
        val fakeSignature = "SGFja2VyU2lnbmF0dXJlRmFrZTEyMw==" // 아무 베이스64 문자열

        // when
        val isValid = validator.isValid(payload, fakeSignature)

        // then: 검증 실패 (방어 성공!)
        assertFalse(isValid, "잘못된 서명은 거절되어야 합니다.")
    }

    // 테스트를 위한 서명 생성 도우미 함수 (토스페이먼츠 역할을 대신함)
    private fun generateMockSignature(payload: String, secretKey: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return Base64.getEncoder().encodeToString(mac.doFinal(payload.toByteArray(Charsets.UTF_8)))
    }
}