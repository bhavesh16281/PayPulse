package com.bhavesh16281.PayPulse.auth.controller;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.bhavesh16281.PayPulse.auth.dto.RegisterRequest;
import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@RestController
@RequestMapping("api/v1/auth")
public class AuthController {

    @PostMapping("/register")
    public String register(@RequestBody @Valid RegisterRequest registerRequest){
        System.out.println(registerRequest.getFullName());
        System.out.println(registerRequest.getEmail());
        System.out.println(registerRequest.getPassword());
        return "User registered successfully";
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
