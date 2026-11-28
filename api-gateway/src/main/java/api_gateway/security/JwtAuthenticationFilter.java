package api_gateway.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Authenticates every routed request at the edge.
 * <ul>
 *   <li>Removes any client-supplied identity headers (X-User-*), so they cannot be spoofed.</li>
 *   <li>Lets public endpoints through without a token.</li>
 *   <li>Otherwise requires a valid Bearer JWT and forwards the user id, email and role
 *       to the downstream service as trusted headers.</li>
 *   <li>Restricts admin-only endpoints to the ADMIN role.</li>
 * </ul>
 */
@Component
public class JwtAuthenticationFilter implements GlobalFilter, Ordered {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_EMAIL_HEADER = "X-User-Email";
    public static final String USER_ROLE_HEADER = "X-User-Role";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String ADMIN_ROLE = "ADMIN";
    private static final PathPatternParser PARSER = PathPatternParser.defaultInstance;

    private record Rule(Set<HttpMethod> methods, PathPattern pattern) {
        boolean matches(HttpMethod method, PathContainer path) {
            return methods.contains(method) && pattern.matches(path);
        }
    }

    private static Rule rule(String pattern, HttpMethod... methods) {
        return new Rule(Set.of(methods), PARSER.parse(pattern));
    }

    private static final HttpMethod[] WRITE_METHODS =
            {HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE};

    /** Reachable without a token. */
    private static final List<Rule> PUBLIC = List.of(
            rule("/api/users/register", HttpMethod.POST),
            rule("/api/users/login", HttpMethod.POST),
            rule("/api/products", HttpMethod.GET),
            rule("/api/products/**", HttpMethod.GET)
    );

    /** Require the ADMIN role. */
    private static final List<Rule> ADMIN_ONLY = List.of(
            rule("/api/products", WRITE_METHODS),
            rule("/api/products/**", WRITE_METHODS),
            rule("/api/inventory", WRITE_METHODS),
            rule("/api/inventory/**", WRITE_METHODS)
    );

    private final JwtValidator jwtValidator;

    public JwtAuthenticationFilter(JwtValidator jwtValidator) {
        this.jwtValidator = jwtValidator;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();

        // Reject path traversal / encoded separator tricks before any matching (e.g. /api/products/../cart).
        String rawPath = request.getURI().getRawPath().toLowerCase(Locale.ROOT);
        if (rawPath.contains("..") || rawPath.contains("%2e") || rawPath.contains("%2f") || rawPath.contains("%5c")) {
            return reject(exchange, HttpStatus.BAD_REQUEST, "Invalid request path");
        }

        HttpMethod method = request.getMethod();
        PathContainer path = request.getPath().pathWithinApplication();

        // Never trust identity headers coming from the client.
        ServerHttpRequest.Builder forwarded = request.mutate().headers(h -> {
            h.remove(USER_ID_HEADER);
            h.remove(USER_EMAIL_HEADER);
            h.remove(USER_ROLE_HEADER);
        });

        if (method == HttpMethod.OPTIONS || matchesAny(PUBLIC, method, path)) {
            return chain.filter(exchange.mutate().request(forwarded.build()).build());
        }

        String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, "Missing or malformed Authorization header");
        }

        Claims claims;
        try {
            claims = jwtValidator.validate(authHeader.substring(BEARER_PREFIX.length()));
        } catch (JwtException | IllegalArgumentException e) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid or expired token");
        }

        String userId = claims.getSubject();
        String email = claims.get("email", String.class);
        String role = claims.get("role", String.class);
        if (userId == null || role == null) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid or expired token");
        }

        if (matchesAny(ADMIN_ONLY, method, path) && !ADMIN_ROLE.equals(role)) {
            return reject(exchange, HttpStatus.FORBIDDEN, "Insufficient permissions");
        }

        forwarded.header(USER_ID_HEADER, userId).header(USER_ROLE_HEADER, role);
        if (email != null) {
            forwarded.header(USER_EMAIL_HEADER, email);
        }
        return chain.filter(exchange.mutate().request(forwarded.build()).build());
    }

    private static boolean matchesAny(List<Rule> rules, HttpMethod method, PathContainer path) {
        return rules.stream().anyMatch(r -> r.matches(method, path));
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"status\":" + status.value() + ",\"error\":\"" + message + "\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        // Run before the routing / load-balancing filters.
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
