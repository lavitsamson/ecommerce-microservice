package com.ecommerce.auth_service.controller;

import com.ecommerce.auth_service.dto.AuthResponseDTO;
import com.ecommerce.auth_service.dto.LoginRequestDTO;
import com.ecommerce.auth_service.dto.RegisterRequestDTO;
import com.ecommerce.auth_service.dto.UserResponseDTO;
import com.ecommerce.auth_service.model.User;
import com.ecommerce.auth_service.security.JwtService;
import com.ecommerce.auth_service.service.UserService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;
    private final JwtService jwtService;

    @PostMapping("/register")
    public ResponseEntity<UserResponseDTO> register(@Valid @RequestBody RegisterRequestDTO request) {
        User user = userService.register(request);
        return ResponseEntity.created(URI.create("/api/users/me")).body(UserResponseDTO.from(user));
    }

    @PostMapping("/login")
    public AuthResponseDTO login(@Valid @RequestBody LoginRequestDTO request) {
        User user = userService.authenticate(request.getEmail(), request.getPassword());
        return AuthResponseDTO.bearer(jwtService.generateToken(user), jwtService.getValiditySeconds());
    }

    @GetMapping("/me")
    public UserResponseDTO me(@AuthenticationPrincipal User user) {
        return UserResponseDTO.from(user);
    }
}
