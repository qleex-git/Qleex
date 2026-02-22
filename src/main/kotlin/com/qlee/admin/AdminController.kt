package com.qlee.admin

import com.qlee.common.response.ApiResponse
import com.qlee.users.dto.UserDto
import com.qlee.users.repository.UserRepository
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/admin")
class AdminController(
    private val userRepository: UserRepository,
) {
    @GetMapping("/users")
    fun listUsers(): ResponseEntity<ApiResponse<List<UserDto>>> {
        val users = userRepository.findAll().map { UserDto.from(it) }
        return ResponseEntity.ok(ApiResponse.success(users))
    }
}
