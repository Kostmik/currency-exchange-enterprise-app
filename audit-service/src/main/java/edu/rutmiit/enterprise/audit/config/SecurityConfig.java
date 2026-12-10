package edu.rutmiit.enterprise.audit.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        // У обработчика нет бизнес-HTTP API. Management слушает только localhost.
        return http.authorizeHttpRequests(auth -> auth
                .requestMatchers("/livez", "/readyz", "/actuator/health", "/actuator/health/**",
                        "/actuator/prometheus").permitAll().anyRequest().denyAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
