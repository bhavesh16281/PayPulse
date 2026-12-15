package com.bhavesh16281.PayPulse.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@AllArgsConstructor
@Schema(name = "UserResponse", description = "Response object for user details")
public class UserResponse {

    private Long id;
    private String email;
    private String fullName;
    
}
