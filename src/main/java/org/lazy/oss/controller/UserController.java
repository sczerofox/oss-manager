package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.data.dto.ChangePasswordRequest;
import org.lazy.oss.data.dto.CreateUserRequest;
import org.lazy.oss.data.dto.LoginRequest;
import org.lazy.oss.service.UserService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/** 账号创建、信息读取、登录和口令修改；HTTP 接口由 AuthFilter 统一校验令牌。 */
@RestController
@RequestMapping("/api/user")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public ApiResponse profile() {
        return ApiResponse.ok(userService.profile());
    }

    @PostMapping("/login")
    public ApiResponse login(@RequestBody LoginRequest request) {
        return ApiResponse.ok(userService.login(request.username(), request.password()));
    }

    @PostMapping({"/create", "/add"})
    public ApiResponse create(@RequestBody CreateUserRequest request) {
        return ApiResponse.ok(userService.create(request.username(), request.password()));
    }

    @RequestMapping(value = {"/password", "/update"}, method = {RequestMethod.POST, RequestMethod.PUT})
    public ApiResponse changePassword(@RequestBody ChangePasswordRequest request) {
        return ApiResponse.ok(userService.changePassword(
                request.username(), request.oldPassword(), request.newPassword()));
    }

    @PostMapping("/token/renew")
    public ApiResponse renew(@RequestBody LoginRequest request) {
        return ApiResponse.ok(userService.renew(request.username(), request.password()));
    }
}
