package edu.rutmiit.enterprise.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

@Configuration
@Profile("docker")
class ContainerLoginConfig {
    @Bean
    ReactiveClientRegistrationRepository containerClients(
            @Value("${spring.security.oauth2.client.provider.keycloak.issuer-uri}") String issuer,
            @Value("${OIDC_INTERNAL_REALM}") String internal,
            @Value("${spring.security.oauth2.client.registration.keycloak.client-id}") String id,
            @Value("${spring.security.oauth2.client.registration.keycloak.client-secret}") String secret) {
        String path = "/protocol/openid-connect/";
        var registration = ClientRegistration.withRegistrationId("keycloak")
                .clientId(id).clientSecret(secret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile", "email")
                .issuerUri(issuer).authorizationUri(issuer + path + "auth")
                .tokenUri(internal + path + "token").jwkSetUri(internal + path + "certs")
                .userInfoUri(internal + path + "userinfo").userNameAttributeName("sub")
                .clientName("Keycloak").build();
        return new InMemoryReactiveClientRegistrationRepository(registration);
    }
}
