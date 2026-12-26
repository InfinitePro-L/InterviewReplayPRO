package com.interviewreplay.entity.dto;

public record AuthResponse(String token, String tokenType, long expiresInSeconds, UserView user) {
}
