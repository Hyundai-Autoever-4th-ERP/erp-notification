package erp.notification.config;

import java.nio.charset.StandardCharsets;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@Configuration
class AuthTokenConfig {
    @Bean
    JwtDecoder jwtDecoder(@Value("${JWT_SECRET}") String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        // Auth의 Keys.hmacShaKeyFor는 UTF-8 키 길이로 서명 알고리즘을 선택한다.
        MacAlgorithm algorithm;
        if (bytes.length >= 64) {
            algorithm = MacAlgorithm.HS512;
        } else if (bytes.length >= 48) {
            algorithm = MacAlgorithm.HS384;
        } else if (bytes.length >= 32) {
            algorithm = MacAlgorithm.HS256;
        } else {
            throw new IllegalArgumentException("JWT_SECRET must contain at least 32 UTF-8 bytes");
        }
        var key = new SecretKeySpec(bytes, "HmacSHA" + algorithm.getName().substring(2));
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(algorithm).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<Jwt>(
                JwtValidators.createDefault(),
                new JwtClaimValidator<String>("tokenType", "ACCESS"::equals),
                new JwtClaimValidator<String>("sub", value -> value != null && !value.isBlank()),
                new JwtClaimValidator<Object>("exp", value -> value != null)));
        return decoder;
    }
}
