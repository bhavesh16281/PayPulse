package com.bhavesh16281.PayPulse.auth.exceptions;

public class PasswordTooLongException extends RuntimeException {
    
    public PasswordTooLongException() {
        super("Password cannot exceed 72 UTF-8 bytes");
    }
}
