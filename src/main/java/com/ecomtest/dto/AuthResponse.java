package com.ecomtest.dto;

import com.ecomtest.entity.User;
import com.ecomtest.entity.UserRole;

public class AuthResponse {

    private final Long id;
    private final String email;
    private final UserRole role;

    public AuthResponse(Long id, String email, UserRole role) {
        this.id = id;
        this.email = email;
        this.role = role;
    }

    public static AuthResponse from(User user) {
        return new AuthResponse(user.getId(), user.getEmail(), user.getRole());
    }

    public Long getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public UserRole getRole() {
        return role;
    }
}
