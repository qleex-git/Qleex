package com.qlee.support

import com.qlee.common.response.ApiResponse
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/support")
class SupportController {

    @GetMapping("/tickets")
    fun listTickets(): ResponseEntity<ApiResponse<List<Any>>> {
        // TODO: реализовать тикеты
        return ResponseEntity.ok(ApiResponse.success(emptyList<Any>()))
    }
}
