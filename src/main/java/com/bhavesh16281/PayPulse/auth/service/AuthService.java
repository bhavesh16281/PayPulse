package com.bhavesh16281.PayPulse.auth.service;
import com.bhavesh16281.PayPulse.auth.dto.UserResponse;

public interface AuthService {
    
    UserResponse register(String email, String password, String fullName);
    
}
