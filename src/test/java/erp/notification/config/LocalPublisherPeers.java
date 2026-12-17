package erp.notification.config;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class LocalPublisherPeers {
    @Bean
    @Primary
    TrustedBearerClaims localPeers() {
        return new TrustedBearerClaims("127.0.0.1", "erp-procurement,erp-inventory", "",
                TestAccessTokens.PUBLISHER_KEY, TestAccessTokens.PUBLISHER_KEY) {
            @Override
            boolean matchesHost(String remote, String host) {
                return remote.equals("127.0.0.1");
            }
        };
    }
}
