package edu.rutmiit.enterprise.rates.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;


import static org.assertj.core.api.Assertions.*;

class RatesServiceTest {
    @Test
    void completedAndFailedCallsHaveBoundedTagsAndReleaseActiveGauge() {
        var registry = new SimpleMeterRegistry();
        try {
            var mode = new DiagnosticMode();
            var service = new RatesService(mode, registry);
            for (int i = 0; i < 5; i++) {
                service.rate("EUR");
            }
            mode.change(DiagnosticMode.Mode.FAIL, 30);
            assertThatThrownBy(() -> service.rate("EUR"))
                    .isInstanceOf(ResponseStatusException.class);
            assertThat(registry.get("rates.requests").tag("result", "success").counter().count())
                    .isEqualTo(5);
            assertThat(registry.get("rates.requests").tag("result", "failure").counter().count())
                    .isEqualTo(1);
            assertThat(registry.get("rates.processing").tag("result", "failure").timer().count())
                    .isEqualTo(1);
            assertThat(registry.get("rates.active").gauge().value()).isZero();
            assertThat(registry.getMeters()).allSatisfy(meter ->
                    assertThat(meter.getId().getTags()).allSatisfy(tag -> {
                        assertThat(tag.getKey()).isIn("result", "le");
                        if (tag.getKey().equals("result")) {
                            assertThat(tag.getValue()).isIn("success", "failure");
                        } else {
                            // SimpleMeterRegistry представляет две заданные SLO-границы как gauges.
                            assertThat(tag.getValue()).isIn("0.5", "1");
                        }
                    }));
        } finally {
            registry.close();
        }
    }
}
