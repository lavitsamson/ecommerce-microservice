package com.ecommerce.auth_service.service;

import com.ecommerce.auth_service.dto.RegisterRequestDTO;
import com.ecommerce.auth_service.exception.AuthExceptions.EmailAlreadyUsedException;
import com.ecommerce.auth_service.exception.AuthExceptions.InvalidCredentialsException;
import com.ecommerce.auth_service.exception.AuthExceptions.TooManyLoginAttemptsException;
import com.ecommerce.auth_service.model.Role;
import com.ecommerce.auth_service.model.User;
import com.ecommerce.auth_service.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final LoginAttemptService loginAttemptService;
    // Compared against when the email is unknown, so response time doesn't reveal which emails exist.
    private final String dummyHash;

    public UserService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       LoginAttemptService loginAttemptService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.loginAttemptService = loginAttemptService;
        this.dummyHash = passwordEncoder.encode("timing-equaliser");
    }

    @Transactional
    public User register(RegisterRequestDTO request) {
        String email = normalize(request.getEmail());
        if (userRepository.existsByEmail(email)) {
            throw new EmailAlreadyUsedException();
        }
        User user = User.builder()
                .name(request.getName().trim())
                .email(email)
                .password(passwordEncoder.encode(request.getPassword()))
                .role(Role.CUSTOMER) // public registration never grants ADMIN
                .build();
        try {
            return userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // Concurrent registration with the same email hit the unique constraint.
            throw new EmailAlreadyUsedException();
        }
    }

    /**
     * @return the user if the credentials are valid
     * @throws InvalidCredentialsException   if email or password is wrong
     * @throws TooManyLoginAttemptsException if the account is temporarily locked
     */
    @Transactional(readOnly = true)
    public User authenticate(String rawEmail, String password) {
        String email = normalize(rawEmail);
        if (loginAttemptService.isLocked(email)) {
            throw new TooManyLoginAttemptsException();
        }

        Optional<User> user = userRepository.findByEmail(email);
        boolean valid = passwordEncoder.matches(password, user.map(User::getPassword).orElse(dummyHash))
                && user.isPresent();

        if (!valid) {
            loginAttemptService.loginFailed(email);
            throw new InvalidCredentialsException();
        }
        loginAttemptService.loginSucceeded(email);
        return user.get();
    }

    private static String normalize(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}
