package com.bhavesh16281.PayPulse.auth.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.bhavesh16281.PayPulse.auth.dto.UserResponse;
import com.bhavesh16281.PayPulse.auth.entity.KycStatus;
import com.bhavesh16281.PayPulse.auth.entity.Role;
import com.bhavesh16281.PayPulse.auth.entity.User;
import com.bhavesh16281.PayPulse.auth.exceptions.DuplicateEmailException;
import com.bhavesh16281.PayPulse.auth.exceptions.PasswordTooLongException;
import com.bhavesh16281.PayPulse.auth.repository.UserRepository;

class AuthServiceImplTest {

    private final UserRepository repository = mock(UserRepository.class);
    private final PasswordEncoder encoder = new BCryptPasswordEncoder();
    private final AuthServiceImpl service = new AuthServiceImpl(repository, encoder);

    @Test
    void registerValidUser_savesPasswordHashAndReturnsPublicDetails() {
        when(repository.save(any(User.class))).thenAnswer(invocation -> {
            User saved = invocation.getArgument(0);
            saved.setId(42L);
            return saved;
        });

        UserResponse response = service.register(
                " ASHA@example.com ", "ExamplePassword123", "Asha Sharma");

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(repository).save(userCaptor.capture());
        User saved = userCaptor.getValue();

        assertEquals(42L, response.getId());
        assertEquals("asha@example.com", response.getEmail());
        assertEquals(saved.getFullName(), response.getFullName());
        assertEquals(Role.CUSTOMER, saved.getRole());
        assertEquals(KycStatus.PENDING, saved.getKycStatus());
        assertTrue(saved.isUserEnabled());
        assertNotEquals("ExamplePassword123", saved.getPasswordHash());
        assertTrue(encoder.matches("ExamplePassword123", saved.getPasswordHash()));
    }

    @Test
    void registerExistingEmail_throwsAndDoesNotSave() {
        when(repository.existsByEmail("asha@example.com")).thenReturn(true);

        assertThrows(DuplicateEmailException.class,
                () -> service.register(" ASHA@example.com ", "ExamplePassword123", "Asha Sharma"));

        verify(repository, never()).save(any(User.class));
    }

    @Test
    void registerPasswordExactly72Utf8Bytes_succeeds() {
        String password = "\u00e9".repeat(36);
        when(repository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.register("asha@example.com", password, "Asha Sharma");

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(repository).save(userCaptor.capture());
        assertTrue(encoder.matches(password, userCaptor.getValue().getPasswordHash()));
    }

    @Test
    void registerPasswordOver72Utf8Bytes_rejectsBeforeHashingOrSaving() {
        PasswordEncoder mockEncoder = mock(PasswordEncoder.class);
        AuthServiceImpl serviceWithMockEncoder = new AuthServiceImpl(repository, mockEncoder);
        String password = "\u00e9".repeat(36) + "a";

        assertThrows(PasswordTooLongException.class,
                () -> serviceWithMockEncoder.register("asha@example.com", password, "Asha Sharma"));

        verifyNoInteractions(mockEncoder, repository);
    }
}
