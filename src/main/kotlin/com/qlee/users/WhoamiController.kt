package com.qlee.users

import com.qlee.common.response.ApiResponse
import com.qlee.users.dto.UserDto
import com.qlee.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/app")
class WhoamiController {

    @GetMapping("/me")
    fun me(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<UserDto>> =
        ResponseEntity.ok(ApiResponse.success(UserDto.from(user)))
}
