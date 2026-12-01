package com.ecommerce.productservice.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Defence in depth behind the API gateway: this service verifies the JWT itself instead of trusting
 * the gateway's {@code X-User-*} headers, so a request that reaches it some other way (a
 * misconfigured network, another compromised container) cannot claim to be any user.
 * <ul>
 *   <li>Every request needs a valid {@code Authorization: Bearer} token (signature, expiry, subject
 *       and role), except the public paths below; otherwise 401.</li>
 *   <li>{@code X-User-Id}, {@code X-User-Role} and {@code X-User-Email} are then taken from the
 *       token, whatever the request carried; on public paths they are removed.</li>
 * *   <li>Changes to the catalogue need the ADMIN role (403), as at the gateway.</li>
 * </ul>
 * The same secret signs the tokens in auth-service and verifies them in the gateway.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    static final String USER_ID_HEADER = "X-User-Id";
    static final String USER_ROLE_HEADER = "X-User-Role";
    static final String USER_EMAIL_HEADER = "X-User-Email";
    private static final String IDENTITY_HEADER_PREFIX = "X-User-";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String ADMIN_ROLE = "ADMIN";
    private static final int MIN_SECRET_BYTES = 32; // 256 bits, required for HMAC-SHA256
    private static final PathPatternParser PARSER = PathPatternParser.defaultInstance;

    private record Rule(Set<HttpMethod> methods, PathPattern pattern) {
        boolean matches(HttpMethod method, PathContainer path) {
            return (methods.isEmpty() || methods.contains(method)) && pattern.matches(path);
        }
    }

    /** No methods listed: any method. */
    private static Rule rule(String pattern, HttpMethod... methods) {
        return new Rule(Set.of(methods), PARSER.parse(pattern));
    }

    private static final HttpMethod[] WRITE_METHODS =
            {HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE};

    /** Reachable without a token: health checks, metrics, the OpenAPI description, and reading the catalogue. */
    private static final List<Rule> PUBLIC = List.of(
            rule("/actuator/**"),
            rule("/v3/api-docs"),
            rule("/error"),
            rule("/api/products", HttpMethod.GET),
            rule("/api/products/**", HttpMethod.GET)
    );

    /** Require the ADMIN role. */
    private static final List<Rule> ADMIN_ONLY = List.of(
            rule("/api/products", WRITE_METHODS),
            rule("/api/products/**", WRITE_METHODS)
    );

    private final SecretKey key;
    private final ObjectMapper json;

    public JwtAuthenticationFilter(@Value("${jwt.secret}") String secret, ObjectMapper json) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("jwt.secret (JWT_SECRET) must be at least " + MIN_SECRET_BYTES + " bytes");
        }
        this.key = Keys.hmacShaKeyFor(bytes);
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpMethod method = HttpMethod.valueOf(request.getMethod());
        PathContainer path = PathContainer.parsePath(request.getRequestURI().substring(request.getContextPath().length()));

        if (method == HttpMethod.OPTIONS || matchesAny(PUBLIC, method, path)) {
            chain.doFilter(new IdentityRequest(request, Map.of()), response);
            return;
        }

        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            reject(request, response, HttpStatus.UNAUTHORIZED, "Missing or malformed Authorization header");
            return;
        }
        Claims claims;
        try {
            claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(authorization.substring(BEARER_PREFIX.length()))
                    .getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            reject(request, response, HttpStatus.UNAUTHORIZED, "Invalid or expired token");
            return;
        }
        String userId = claims.getSubject();
        String role = claims.get("role", String.class);
        if (userId == null || userId.isBlank() || role == null || role.isBlank()) {
            reject(request, response, HttpStatus.UNAUTHORIZED, "Invalid or expired token");
            return;
        }
        if (matchesAny(ADMIN_ONLY, method, path) && !ADMIN_ROLE.equals(role)) {
            reject(request, response, HttpStatus.FORBIDDEN, "Insufficient permissions");
            return;
        }

        Map<String, String> identity = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        identity.put(USER_ID_HEADER, userId);
        identity.put(USER_ROLE_HEADER, role);
        String email = claims.get("email", String.class);
        if (email != null) {
            identity.put(USER_EMAIL_HEADER, email);
        }
        chain.doFilter(new IdentityRequest(request, identity), response);
    }

    private static boolean matchesAny(List<Rule> rules, HttpMethod method, PathContainer path) {
        return rules.stream().anyMatch(r -> r.matches(method, path));
    }

    /** The same RFC 9457 problem response as the rest of the service. */
    private void reject(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String detail)
            throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setInstance(URI.create(request.getRequestURI()));
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(json.writeValueAsString(problem));
    }

    /** Hides every X-User-* header the request carried and presents the verified ones instead. */
    static final class IdentityRequest extends HttpServletRequestWrapper {

        private final Map<String, String> identity;

        IdentityRequest(HttpServletRequest request, Map<String, String> identity) {
            super(request);
            this.identity = identity;
        }

        private static boolean isIdentityHeader(String name) {
            return name != null && name.regionMatches(true, 0, IDENTITY_HEADER_PREFIX, 0, IDENTITY_HEADER_PREFIX.length());
        }

        @Override
        public String getHeader(String name) {
            return isIdentityHeader(name) ? identity.get(name) : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (!isIdentityHeader(name)) {
                return super.getHeaders(name);
            }
            String value = identity.get(name);
            return Collections.enumeration(value != null ? List.of(value) : List.of());
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            Collections.list(super.getHeaderNames()).stream().filter(n -> !isIdentityHeader(n)).forEach(names::add);
            names.addAll(identity.keySet());
            return Collections.enumeration(names);
        }
    }
}
