package com.payment.infrastructure.logging

import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertFalse

class MDCFilterTest {

    @Test
    fun `API 요청 시 MDCFilter가 작동하여 응답 헤더에 X-Trace-Id를 반환해야 한다`() {
        val filter = MDCFilter()
        val request = MockHttpServletRequest("POST", "/api/v1/payments/authorize")
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(request, response, chain)

        val traceId = response.getHeader("X-Trace-Id")
        assertFalse(traceId.isNullOrBlank())
    }
}
