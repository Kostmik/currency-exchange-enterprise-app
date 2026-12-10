package edu.rutmiit.enterprise.exchange.service;

import edu.rutmiit.enterprise.exchange.config.RateSettings;
import edu.rutmiit.enterprise.exchange.config.ResilienceSettings;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RateClientTest {
    @Test
    void readsTheExistingRatesServicePayloadWithoutDegradationFields() {
        var builder = RestClient.builder().baseUrl("http://localhost:8666");
        var upstream = MockRestServiceServer.bindTo(builder).build();
        upstream.expect(requestTo("http://localhost:8666/internal/exchange-rate?from=USD&to=EUR"))
                .andRespond(withSuccess("""
                        {"currencyCode":"EUR","baseCurrency":"USD","rate":0.92,"asOf":"2026-01-10T12:00:00Z"}
                        """, MediaType.APPLICATION_JSON));

        var registry = new SimpleMeterRegistry();
        try {
            var settings = new RateSettings("http://localhost:8666", Duration.ofMillis(200), Duration.ofMillis(800),
                    Duration.ofMillis(2600), Duration.ofMillis(100), 2, Duration.ZERO, Duration.ofSeconds(1), 0.5);
            var guard = new RateProtection(new ResilienceSettings(10, 5, 50, Duration.ofSeconds(10), 2, 4,
                    100, Duration.ofSeconds(1)), registry);
            var registration = ClientRegistration.withRegistrationId("rates")
                    .clientId("exchange-service-client").authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                    .tokenUri("http://localhost/token").build();
            var token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "test-token",
                    Instant.now(), Instant.now().plusSeconds(60));
            var rates = new RateClient(builder.build(), new RateRetry(settings, registry), guard,
                    request -> new OAuth2AuthorizedClient(registration, "exchange-service", token));

            var rate = rates.getExchangeRate("USD", "EUR");
            assertThat(rate.rate()).isEqualByComparingTo("0.92");
            assertThat(rate.degraded()).isFalse();
            upstream.verify();
        } finally {
            registry.close();
        }
    }
}

