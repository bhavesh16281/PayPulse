package com.bhavesh16281.PayPulse.auth.controller;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.bhavesh16281.PayPulse.auth.dto.RegisterRequest;
import com.bhavesh16281.PayPulse.auth.service.AuthService;
import com.bhavesh16281.PayPulse.auth.dto.UserResponse;
import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@RestController
@RequestMapping("api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@RequestBody @Valid RegisterRequest registerRequest){

        String email = registerRequest.getEmail();
        String password = registerRequest.getPassword();
        String fullName = registerRequest.getFullName();

        UserResponse userResponse = authService.register(email, password, fullName);

        return ResponseEntity.status(201).body(userResponse);

    }

    @PostMapping("/login")
    public String login(){
        return "User logged in successfully";
    }

    @PostMapping("/logout")
    public String logout(){
        return "User logged out successfully";
    }

    @PostMapping("/refresh")
    public String refresh(){
        return "Token refreshed successfully";
    }
    
}
