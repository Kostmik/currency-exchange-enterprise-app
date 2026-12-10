package edu.rutmiit.enterprise.exchange.api;

import edu.rutmiit.enterprise.exchange.service.ExchangeOperationService;
import edu.rutmiit.enterprise.exchange.service.RateClient;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class ExchangeController {
    private final RateClient rates;
    private final ExchangeOperationService exchanges;

    public ExchangeController(RateClient rates, ExchangeOperationService exchanges) {
        this.rates = rates;
        this.exchanges = exchanges;
    }

    @GetMapping("/rates/{currencyCode}")
    @PreAuthorize("hasAnyRole('READER','EDITOR')")
    public RateResponse rate(@PathVariable String currencyCode) { return rates.getRate(currencyCode); }

    @PostMapping("/exchanges")
    @PreAuthorize("hasRole('EDITOR')")
    public ResponseEntity<ExchangeResponse> exchange(Principal principal,
            @RequestHeader("Idempotency-Key") String rawKey, @Valid @RequestBody ExchangeRequest request) {
        if (!rawKey.matches("(?i)^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Idempotency-Key должен быть UUID без кавычек");
        }
        var result = exchanges.exchange(principal.getName(), UUID.fromString(rawKey), request);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .header("Idempotency-Replayed", Boolean.toString(result.replayed())).body(result.exchange());
    }
}
