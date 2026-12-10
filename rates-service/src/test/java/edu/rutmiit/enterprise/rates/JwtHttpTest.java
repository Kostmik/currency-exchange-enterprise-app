package edu.rutmiit.enterprise.rates;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
class JwtHttpTest {
    static final RSAKey KEY;
    static final HttpServer JWKS;
    static final String ISSUER;
    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            JWKS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ISSUER = "http://127.0.0.1:" + JWKS.getAddress().getPort();
            JWKS.createContext("/jwks", exchange -> {
                byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var out = exchange.getResponseBody()) { out.write(body); }
            });
            JWKS.start();
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> ISSUER + "/jwks");
    }

    @LocalServerPort int port;
    private static final String RATE = "/internal/rates/EUR";

    @AfterAll static void stopKeys() { JWKS.stop(0); }

    @Test void validTokenAndRoleMatrix() throws Exception {
        String service = token(KEY, ISSUER, "rates-service", "service", 300, -5);
        String operator = token(KEY, ISSUER, "rates-service", "operator", 300, -5);
        assertThat(call(RATE, service)).isEqualTo(200);
        assertThat(call("/internal/admin/info", service)).isEqualTo(403);
        assertThat(call(RATE, operator)).isEqualTo(403);
        assertThat(call("/internal/admin/info", operator)).isEqualTo(200);
    }

    @Test void missingOrInvalidCredentialsAreRejected() throws Exception {
        assertThat(call(RATE, null)).isEqualTo(401);
        assertThat(call(RATE, "not-a-jwt")).isEqualTo(401);
        assertThat(call(RATE, token(KEY, ISSUER, "other-api", "service", 300, -5))).isEqualTo(401);
        assertThat(call(RATE, token(KEY, ISSUER + "/other", "rates-service", "service", 300, -5))).isEqualTo(401);
        assertThat(call(RATE, token(KEY, ISSUER, "rates-service", "service", -120, -300))).isEqualTo(401);
        assertThat(call(RATE, token(KEY, ISSUER, "rates-service", "service", 600, 300))).isEqualTo(401);
        RSAKey impostor = new RSAKeyGenerator(2048).keyID("test-key").generate();
        assertThat(call(RATE, token(impostor, ISSUER, "rates-service", "service", 300, -5))).isEqualTo(401);
    }

    @Test void unsupportedRolesDoNotGrantAccess() throws Exception {
        assertThat(call(RATE, token(KEY, ISSUER, "rates-service", "admin", 300, -5))).isEqualTo(403);
    }

    @Test void expirationAndNonEmptySubjectAreRequiredByThisApi() throws Exception {
        for (String subject : Arrays.asList(null, "", "   ")) {
            var claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience("rates-service")
                    .subject(subject).expirationTime(Date.from(Instant.now().plusSeconds(300)))
                    .claim("realm_access", Map.of("roles", List.of("service"))).build();
            assertThat(call(RATE, signed(claims, JWSAlgorithm.RS256))).isEqualTo(401);
        }
        var noExpiration = new JWTClaimsSet.Builder().issuer(ISSUER).audience("rates-service")
                .subject("test-service").claim("realm_access", Map.of("roles", List.of("service"))).build();
        assertThat(call(RATE, signed(noExpiration, JWSAlgorithm.RS256))).isEqualTo(401);
    }

    @Test void algorithmIsChosenByServerPolicyNotTheToken() throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience("rates-service")
                .subject("test-service").expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("realm_access", Map.of("roles", List.of("service"))).build();
        assertThat(call(RATE, signed(claims, JWSAlgorithm.RS512))).isEqualTo(401);
    }

    private String signed(JWTClaimsSet claims, JWSAlgorithm algorithm) throws Exception {
        var jwt = new SignedJWT(new JWSHeader.Builder(algorithm).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    @Test void diagnosticModeRequiresOperatorAndDoesNotGrantBusinessAccess() throws Exception {
        String service = token(KEY, ISSUER, "rates-service", "service", 300, -5);
        String operator = token(KEY, ISSUER, "rates-service", "operator", 300, -5);
        assertThat(changeMode(service, "FAIL")).isEqualTo(403);
        assertThat(changeMode(operator, "FAIL")).isEqualTo(200);
        try {
            assertThat(call(RATE, service)).isEqualTo(503);
            assertThat(call(RATE, operator)).isEqualTo(403);
        } finally {
            assertThat(changeMode(operator, "NORMAL")).isEqualTo(200);
        }
    }

    private int changeMode(String token, String mode) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                            + "/internal/admin/failure-mode?mode=" + mode))
                    .header("Authorization", "Bearer " + token)
                    .PUT(HttpRequest.BodyPublishers.noBody()).build();
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private int call(String path, String token) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
            if (token != null) request.header("Authorization", "Bearer " + token);
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.headers().allValues("set-cookie")).isEmpty();
            return response.statusCode();
        }
    }

    private String token(RSAKey key, String issuer, String audience, String role, long expires, long notBefore) throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder().issuer(issuer).subject("test-service")
                .audience(audience).issueTime(Date.from(now.minusSeconds(600)))
                .expirationTime(Date.from(now.plusSeconds(expires)))
                .notBeforeTime(Date.from(now.plusSeconds(notBefore)))
                .claim("realm_access", Map.of("roles", List.of(role))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
