package com.bhavesh16281.PayPulse.auth.service;

import java.nio.charset.StandardCharsets;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.bhavesh16281.PayPulse.auth.dto.UserResponse;
import com.bhavesh16281.PayPulse.auth.entity.User;
import com.bhavesh16281.PayPulse.auth.exceptions.DuplicateEmailException;
import com.bhavesh16281.PayPulse.auth.exceptions.PasswordTooLongException;
import com.bhavesh16281.PayPulse.auth.repository.UserRepository;

@Service
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public AuthServiceImpl(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }
    
    @Override
    public UserResponse register(String email, String password, String fullName) {

        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new PasswordTooLongException();
        }
        String passwordHash = passwordEncoder.encode(password);
        
        String emailTrimmed = email.trim().toLowerCase();
        String fullNameTrimmed = fullName.trim().toUpperCase();
        
        if(userRepository.existsByEmail(emailTrimmed)) {
            throw new DuplicateEmailException(emailTrimmed);
        }

        User user = userRepository.save(new User(emailTrimmed, passwordHash, fullNameTrimmed));

        return new UserResponse(user.getId(), user.getEmail(), user.getFullName());
    }
}
