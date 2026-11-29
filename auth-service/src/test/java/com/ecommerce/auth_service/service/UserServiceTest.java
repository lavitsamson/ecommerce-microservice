package com.ecommerce.auth_service.service;

import com.ecommerce.auth_service.dto.RegisterRequestDTO;
import com.ecommerce.auth_service.exception.AuthExceptions.EmailAlreadyUsedException;
import com.ecommerce.auth_service.exception.AuthExceptions.InvalidCredentialsException;
import com.ecommerce.auth_service.exception.AuthExceptions.TooManyLoginAttemptsException;
import com.ecommerce.auth_service.model.Role;
import com.ecommerce.auth_service.model.User;
import com.ecommerce.auth_service.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    // Real encoder (low cost factor for speed): the tests check actual hashing, not a stub.
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);

    @Mock
    private UserRepository userRepository;
    @Mock
    private LoginAttemptService loginAttemptService;

    private UserService userService;

    @BeforeEach
    void setUp() {
        userService = new UserService(userRepository, passwordEncoder, loginAttemptService);
    }

    private User storedUser(String email, String rawPassword) {
        return User.builder().id(7L).name("Ann").email(email)
                .password(passwordEncoder.encode(rawPassword)).role(Role.CUSTOMER).build();
    }

    // ---- register ------------------------------------------------------------------------------

    @Test
    void registerNormalisesEmailHashesPasswordAndAlwaysCreatesCustomer() {
        when(userRepository.existsByEmail("ann@example.com")).thenReturn(false);
        when(userRepository.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        User saved = userService.register(new RegisterRequestDTO("  Ann  ", "  Ann@Example.COM ", "s3cret-pass"));

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(captor.capture());
        User user = captor.getValue();
        assertThat(user.getName()).isEqualTo("Ann");
        assertThat(user.getEmail()).isEqualTo("ann@example.com");
        assertThat(user.getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(user.getPassword()).isNotEqualTo("s3cret-pass");
        assertThat(passwordEncoder.matches("s3cret-pass", user.getPassword())).isTrue();
        assertThat(saved).isSameAs(user);
    }

    @Test
    void registerRejectsExistingEmail() {
        when(userRepository.existsByEmail("ann@example.com")).thenReturn(true);

        assertThatThrownBy(() -> userService.register(new RegisterRequestDTO("Ann", "ANN@example.com", "s3cret-pass")))
                .isInstanceOf(EmailAlreadyUsedException.class);
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    void registerTurnsUniqueConstraintRaceIntoEmailAlreadyUsed() {
        when(userRepository.existsByEmail("ann@example.com")).thenReturn(false);
        when(userRepository.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException("dup"));

        assertThatThrownBy(() -> userService.register(new RegisterRequestDTO("Ann", "ann@example.com", "s3cret-pass")))
                .isInstanceOf(EmailAlreadyUsedException.class);
    }

    // ---- authenticate --------------------------------------------------------------------------

    @Test
    void authenticateReturnsUserAndResetsFailures() {
        User user = storedUser("ann@example.com", "s3cret-pass");
        when(userRepository.findByEmail("ann@example.com")).thenReturn(Optional.of(user));

        assertThat(userService.authenticate(" ANN@example.com", "s3cret-pass")).isSameAs(user);
        verify(loginAttemptService).loginSucceeded("ann@example.com");
        verify(loginAttemptService, never()).loginFailed(any());
    }

    @Test
    void wrongPasswordCountsAsFailure() {
        when(userRepository.findByEmail("ann@example.com"))
                .thenReturn(Optional.of(storedUser("ann@example.com", "s3cret-pass")));

        assertThatThrownBy(() -> userService.authenticate("ann@example.com", "wrong-pass"))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(loginAttemptService).loginFailed("ann@example.com");
    }

    @Test
    void unknownEmailGivesTheSameErrorAsWrongPassword() {
        when(userRepository.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

        // The password of the dummy hash must not log anyone in either.
        assertThatThrownBy(() -> userService.authenticate("nobody@example.com", "timing-equaliser"))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid credentials");
        verify(loginAttemptService).loginFailed("nobody@example.com");
    }

    @Test
    void lockedAccountIsRefusedWithoutCheckingThePassword() {
        when(loginAttemptService.isLocked("ann@example.com")).thenReturn(true);

        assertThatThrownBy(() -> userService.authenticate("Ann@example.com", "s3cret-pass"))
                .isInstanceOf(TooManyLoginAttemptsException.class);
        verify(userRepository, never()).findByEmail(any());
    }
}
