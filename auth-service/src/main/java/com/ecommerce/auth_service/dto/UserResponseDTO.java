package com.ecommerce.auth_service.dto;

import com.ecommerce.auth_service.model.User;

public record UserResponseDTO(Long id, String name, String email, String role) {

    public static UserResponseDTO from(User user) {
        return new UserResponseDTO(user.getId(), user.getName(), user.getEmail(), user.getRole().name());
    }
}
