package com.bhavesh16281.PayPulse.auth.controller;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.bhavesh16281.PayPulse.auth.configuration.SecurityConfig;
import com.bhavesh16281.PayPulse.auth.dto.UserResponse;
import com.bhavesh16281.PayPulse.auth.exceptions.DuplicateEmailException;
import com.bhavesh16281.PayPulse.auth.service.AuthService;

@WebMvcTest(AuthController.class)
@Import(SecurityConfig.class)
class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;

    @Test
    void validRegistration_returnsCreatedWithoutPassword() throws Exception {
        when(authService.register("asha@example.com", "ExamplePassword123", "Asha Sharma"))
                .thenReturn(new UserResponse(42L, "asha@example.com", "Asha Sharma"));

        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"asha@example.com","password":"ExamplePassword123","fullName":"Asha Sharma"}
                        """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.email").value("asha@example.com"))
                .andExpect(jsonPath("$.fullName").value("Asha Sharma"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void invalidRegistration_returnsBadRequestWithoutCallingService() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"not-an-email","password":"short","fullName":"Asha Sharma"}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verifyNoInteractions(authService);
    }

    @Test
    void malformedJson_returnsBadRequestWithoutCallingService() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MESSAGE_NOT_READABLE"));

        verifyNoInteractions(authService);
    }

    @Test
    void existingEmail_returnsConflict() throws Exception {
        when(authService.register(anyString(), anyString(), anyString()))
                .thenThrow(new DuplicateEmailException("asha@example.com"));

        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"asha@example.com","password":"ExamplePassword123","fullName":"Asha Sharma"}
                        """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"));
    }
}
