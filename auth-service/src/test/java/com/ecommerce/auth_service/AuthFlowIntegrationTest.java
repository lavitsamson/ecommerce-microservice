package com.ecommerce.auth_service;

import com.ecommerce.auth_service.model.Role;
import com.ecommerce.auth_service.repository.UserRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Register, login and "me" through the real security filter chain, error handler and MySQL (Testcontainers).
 */
@SpringBootTest(properties = {
        "app.login.max-attempts=3",
        "app.admin.email=Admin@Example.com",
        "app.admin.password=admin-pass-123"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuthFlowIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private UserRepository userRepository;

    /** Every test uses its own account, so tests do not depend on each other's data. */
    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    private ResultActions register(String name, String email, String password) throws Exception {
        String body = json.writeValueAsString(new java.util.LinkedHashMap<>(java.util.Map.of(
                "name", name, "email", email, "password", password)));
        return mvc.perform(post("/api/users/register").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions login(String email, String password) throws Exception {
        String body = json.writeValueAsString(java.util.Map.of("email", email, "password", password));
        return mvc.perform(post("/api/users/login").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String tokenFor(String email, String password) throws Exception {
        String response = login(email, password).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("token").asText();
    }

    @Test
    void apiDescriptionIsPublicAndDoesNotExposeThePrincipal() throws Exception {
        mvc.perform(get("/v3/api-docs")) // no token
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/users/register'].post.responses['201']").exists())
                .andExpect(jsonPath("$.paths['/api/users/login'].post.security").isEmpty())
                // @AuthenticationPrincipal comes from the token, not from the request.
                .andExpect(jsonPath("$.paths['/api/users/me'].get.parameters").doesNotExist());
    }

    @Test
    void registerLoginAndMe() throws Exception {
        String email = uniqueEmail();

        register("Ann", email.toUpperCase(), "s3cret-pass")
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/users/me"))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.password").doesNotExist());

        String loginResponse = login(email, "s3cret-pass")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(loginResponse).get("token").asText();

        mvc.perform(get("/api/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.name").value("Ann"));
    }

    @Test
    void duplicateEmailIsAConflictRegardlessOfCase() throws Exception {
        String email = uniqueEmail();
        register("Ann", email, "s3cret-pass").andExpect(status().isCreated());

        register("Ann again", email.toUpperCase(), "other-pass")
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Email is already registered"));
    }

    @Test
    void invalidRegistrationListsEveryFailingField() throws Exception {
        register("", "not-an-email", "short")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.email").value("Email is invalid"))
                .andExpect(jsonPath("$.errors.password").value("Password must be between 8 and 72 characters"));
    }

    @Test
    void malformedJsonIsABadRequest() throws Exception {
        mvc.perform(post("/api/users/register").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void wrongPasswordAndUnknownEmailLookTheSame() throws Exception {
        String email = uniqueEmail();
        register("Ann", email, "s3cret-pass").andExpect(status().isCreated());

        String wrongPassword = login(email, "wrong-pass").andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        String unknownEmail = login(uniqueEmail(), "wrong-pass").andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        JsonNode a = json.readTree(wrongPassword);
        JsonNode b = json.readTree(unknownEmail);
        assertThat(a.get("detail")).isEqualTo(b.get("detail"));
    }

    @Test
    void accountLocksAfterRepeatedFailuresEvenForTheRightPassword() throws Exception {
        String email = uniqueEmail();
        register("Ann", email, "s3cret-pass").andExpect(status().isCreated());

        for (int i = 0; i < 3; i++) {
            login(email, "wrong-pass").andExpect(status().isUnauthorized());
        }
        login(email, "s3cret-pass").andExpect(status().isTooManyRequests());
    }

    @Test
    void meNeedsAValidToken() throws Exception {
        mvc.perform(get("/api/users/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/me").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tokenOfADeletedUserNoLongerWorks() throws Exception {
        String email = uniqueEmail();
        register("Ann", email, "s3cret-pass").andExpect(status().isCreated());
        String token = tokenFor(email, "s3cret-pass");

        userRepository.delete(userRepository.findByEmail(email).orElseThrow());

        mvc.perform(get("/api/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void adminAccountIsBootstrappedFromConfiguration() throws Exception {
        assertThat(userRepository.findByEmail("admin@example.com"))
                .hasValueSatisfying(u -> assertThat(u.getRole()).isEqualTo(Role.ADMIN));

        String token = tokenFor("admin@example.com", "admin-pass-123");
        mvc.perform(get("/api/users/me").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.role").value("ADMIN"));
    }

    @Test
    void publicRegistrationCannotGrantAdmin() throws Exception {
        String email = uniqueEmail();
        String body = json.writeValueAsString(java.util.Map.of(
                "name", "Mallory", "email", email, "password", "s3cret-pass", "role", "ADMIN"));
        mvc.perform(post("/api/users/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("CUSTOMER"));
    }
}
