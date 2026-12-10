package edu.rutmiit.enterprise.exchange.service;

import edu.rutmiit.enterprise.exchange.api.ApiException;
import edu.rutmiit.enterprise.exchange.api.RateResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;

@Service
@Profile("!session-auth")
public class RateClient {
    private final RestClient client;
    private final RateRetry retry;
    private final RateProtection protection;
    private final OAuth2AuthorizedClientManager clients;

    public RateClient(RestClient rateRestClient, RateRetry retry, RateProtection protection,
                      OAuth2AuthorizedClientManager clients) {
        this.client = rateRestClient;
        this.retry = retry;
        this.protection = protection;
        this.clients = clients;
    }

    public RateResponse getRate(String currencyCode) {
        String code = currencyCode.toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z]{3}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Нужен трёхбуквенный код валюты");
        }
        try {
            return get(code, "USD", "/internal/rates/{currencyCode}", code);
        } catch (RateProtection.Unavailable unavailable) {
            return RateResponse.unavailable(code, unavailable.reason().name());
        }
    }

    public RateResponse getExchangeRate(String fromCurrency, String toCurrency) {
        try {
            return get(toCurrency, fromCurrency, "/internal/exchange-rate?from={from}&to={to}", fromCurrency, toCurrency);
        } catch (RateProtection.Unavailable unavailable) {
            HttpStatus status = switch (unavailable.reason()) {
                case DEPENDENCY_TIMEOUT, BUDGET_EXHAUSTED -> HttpStatus.GATEWAY_TIMEOUT;
                case DEPENDENCY_UNAVAILABLE -> HttpStatus.BAD_GATEWAY;
                case CIRCUIT_OPEN, CAPACITY_LIMIT -> HttpStatus.SERVICE_UNAVAILABLE;
                case RATE_LIMIT -> HttpStatus.TOO_MANY_REQUESTS;
            };
            throw new ApiException(status, "Обмен требует подтверждённого курса: " + unavailable.reason());
        }
    }

    private RateResponse get(String currency, String base, String path, Object... uriVariables) {
        try {
            return protection.execute(() -> {
                String token = serviceToken();
                return retry.execute(() -> {
                    RatePayload response = client.get().uri(path, uriVariables)
                            .headers(headers -> headers.setBearerAuth(token))
                            .retrieve().body(RatePayload.class);
                    if (response == null || !currency.equals(response.currencyCode()) || !base.equals(response.baseCurrency())
                            || response.rate() == null || response.rate().signum() <= 0 || response.asOf() == null) {
                        throw new ApiException(HttpStatus.BAD_GATEWAY, "Некорректный ответ сервиса курсов");
                    }
                    return new RateResponse(response.currencyCode(), response.baseCurrency(), response.rate(), response.asOf());
                });
            });
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Валюта не поддерживается");
            }
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Сервис курсов вернул ошибку " + failure.getStatusCode().value());
        } catch (RestClientException failure) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Сервис курсов недоступен: " + HttpFailures.result(failure));
        }
    }

    private record RatePayload(String currencyCode, String baseCurrency, BigDecimal rate, Instant asOf) {}

    private String serviceToken() {
        try {
            var authorized = clients.authorize(OAuth2AuthorizeRequest.withClientRegistrationId("rates")
                    .principal("exchange-service").build());
            if (authorized != null) {
                return authorized.getAccessToken().getTokenValue();
            }
        } catch (OAuth2AuthorizationException | RestClientException failure) {
            if ("timeout".equals(HttpFailures.result(failure))) {
                throw new ApiException(HttpStatus.GATEWAY_TIMEOUT, "Истекло время получения сервисного токена");
            }
        }
        throw new ApiException(HttpStatus.BAD_GATEWAY, "Не удалось получить сервисный токен");
    }
}

