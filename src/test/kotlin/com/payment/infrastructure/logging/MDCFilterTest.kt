package com.payment.infrastructure.logging

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@SpringBootTest
@AutoConfigureMockMvc // 💡 가짜 HTTP 요청을 쏠 수 있게 해주는 마법사
class MDCFilterTest {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `API 요청 시 MDCFilter가 작동하여 응답 헤더에 X-Trace-Id를 반환해야 한다`() {
        // given & when: 결제 승인 API로 가짜 POST 요청을 쏜다.
        mockMvc.perform(
            post("/api/v1/payments/authorize")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"userId": 1, "cartId": 100}""")
        )
        // then: HTTP 상태 코드는 상관없이(에러가 나든 성공하든)
        // 무조건 응답 헤더에 X-Trace-Id가 존재해야 필터가 정상 작동한 것이다!
        .andExpect(header().exists("X-Trace-Id"))
    }
}