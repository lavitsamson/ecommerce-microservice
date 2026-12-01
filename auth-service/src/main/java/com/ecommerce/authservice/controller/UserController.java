package com.ecommerce.authservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import com.ecommerce.authservice.dto.AuthResponseDTO;
import com.ecommerce.authservice.dto.LoginRequestDTO;
import com.ecommerce.authservice.dto.RegisterRequestDTO;
import com.ecommerce.authservice.dto.UserResponseDTO;
import com.ecommerce.authservice.model.User;
import com.ecommerce.authservice.security.JwtService;
import com.ecommerce.authservice.service.UserService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@Tag(name = "Users", description = "Registration, login and the current user")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;
    private final JwtService jwtService;

    @SecurityRequirements // no token needed
    @Operation(summary = "Register a customer account",
            description = "Password at least 8 characters. 400 invalid fields, 409 email already registered (any case).",
            responses = @ApiResponse(responseCode = "201", description = "Registered; Location: /api/users/me"))
    @PostMapping("/register")
    public ResponseEntity<UserResponseDTO> register(@Valid @RequestBody RegisterRequestDTO request) {
        User user = userService.register(request);
        return ResponseEntity.created(URI.create("/api/users/me")).body(UserResponseDTO.from(user));
    }

    @SecurityRequirements // no token needed
    @Operation(summary = "Log in and get a JWT",
            description = "401 wrong email or password. After 5 failed attempts the account is locked for 15 minutes (429).")
    @PostMapping("/login")
    public AuthResponseDTO login(@Valid @RequestBody LoginRequestDTO request) {
        User user = userService.authenticate(request.getEmail(), request.getPassword());
        return AuthResponseDTO.bearer(jwtService.generateToken(user), jwtService.getValiditySeconds());
    }

    @Operation(summary = "The current user (from the token)")
    @GetMapping("/me")
    public UserResponseDTO me(@AuthenticationPrincipal User user) {
        return UserResponseDTO.from(user);
    }
}
