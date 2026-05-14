package com.payment.infrastructure.logging

import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import java.util.*

@Component
@Order(Ordered.HIGHEST_PRECEDENCE) // 모든 필터 중 가장 먼저 실행되어야 함
class MDCFilter : Filter {
    companion object {
        const val TRACE_ID_KEY = "traceId"
    }

    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        // 1. 하이픈 없는 UUID 생성 (로그 가독성 상)
        val traceId = UUID.randomUUID().toString().replace("-", "")
        
        // 2. MDC에 저장 (ThreadLocal 기반)
        MDC.put(TRACE_ID_KEY, traceId)

        try {
            // 3. 응답 헤더에도 넣어줌 (클라이언트가 장애 문의 시 이 ID를 알려줄 수 있음)
            if (response is HttpServletResponse) {
                response.setHeader("X-Trace-Id", traceId)
            }
            chain.doFilter(request, response)
        } finally {
            // 4. 요청 종료 후 MDC 비우기 (스레드 풀 오염 방지 - 매우 중요!)
            MDC.clear()
        }
    }
}