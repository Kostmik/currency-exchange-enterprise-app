package edu.rutmiit.enterprise.rates.api;

import edu.rutmiit.enterprise.rates.service.DiagnosticMode;
import edu.rutmiit.enterprise.rates.service.RatesService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/internal")
public class RateController {
    private final RatesService rates;
    private final DiagnosticMode diagnostics;

    public RateController(RatesService rates, DiagnosticMode diagnostics) {
        this.rates = rates;
        this.diagnostics = diagnostics;
    }

    @GetMapping("/rates/{currencyCode}")
    @PreAuthorize("hasRole('SERVICE')")
    public RateResponse rate(@PathVariable String currencyCode) {
        return rates.rate(currencyCode);
    }

    @GetMapping("/exchange-rate")
    @PreAuthorize("hasRole('SERVICE')")
    public RateResponse exchangeRate(@RequestParam String from, @RequestParam String to) {
        return rates.exchangeRate(from, to);
    }

    @GetMapping("/admin/info")
    @PreAuthorize("hasRole('OPERATOR')")
    public Map<String, String> info() {
        return Map.of("service", "rates-service", "status", "ok");
    }

    @PutMapping("/admin/failure-mode")
    @PreAuthorize("hasRole('OPERATOR')")
    public DiagnosticMode.Setting changeMode(@RequestParam DiagnosticMode.Mode mode,
                                             @RequestParam(defaultValue = "90") int seconds) {
        return diagnostics.change(mode, seconds);
    }

    @GetMapping("/admin/failure-mode")
    @PreAuthorize("hasRole('OPERATOR')")
    public DiagnosticMode.Setting currentMode() { return diagnostics.current(); }

    public record RateResponse(String currencyCode, String baseCurrency, BigDecimal rate, Instant asOf) {}
}
