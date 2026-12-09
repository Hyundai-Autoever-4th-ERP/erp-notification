package erp.notification.config;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Configuration
class GatewayIdentityConfig {
    record Identity(String subject, String role) {}

    @Bean
    OpaqueTokenIntrospector gatewayIdentity(
            @Value("${GATEWAY_IDENTITY_URL:http://127.0.0.1:8080/internal/access-identity}") URI endpoint) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(3));
        var gateway = RestClient.builder().requestFactory(factory).build();
        return token -> {
            Identity identity;
            try {
                identity = gateway.get().uri(endpoint).headers(headers -> headers.setBearerAuth(token))
                        .retrieve().onStatus(status -> status.value() == 401, (request, response) -> {
                            throw new BadOpaqueTokenException("Gateway rejected the access token");
                        }).onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                            throw new OAuth2IntrospectionException("Gateway identity endpoint unavailable");
                        }).body(Identity.class);
            } catch (RestClientException failure) {
                throw new OAuth2IntrospectionException("Gateway identity lookup failed", failure);
            }
            if (identity == null || identity.subject() == null || identity.subject().isBlank()) {
                throw new OAuth2IntrospectionException("Missing Gateway subject");
            }
            List<GrantedAuthority> authorities = identity.role() == null || identity.role().isBlank()
                    ? List.of()
                    : List.of(new SimpleGrantedAuthority("ROLE_" + identity.role()));
            return new DefaultOAuth2AuthenticatedPrincipal(identity.subject(), Map.of("sub", identity.subject()), authorities);
        };
    }
}
