package erp.notification.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.oauth2.jwt.JwtException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthTokenConfigTest {
    @ParameterizedTest
    @CsvSource({"32,HS256", "48,HS384", "64,HS512"})
    void acceptsOnlyAccessTokensSignedWithTheConfiguredKey(int length, String algorithm) throws Exception {
        String secret = "x".repeat(length);
        var decoder = new AuthTokenConfig().jwtDecoder(secret);

        assertThat(decoder.decode(token(secret, algorithm, "ACCESS")).getSubject()).isEqualTo("employee");
        assertThatThrownBy(() -> decoder.decode(token(secret, algorithm, "REFRESH")))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(token("y".repeat(length), algorithm, "ACCESS")))
                .isInstanceOf(JwtException.class);
    }

    private String token(String secret, String algorithm, String type) throws Exception {
        var claims = new JWTClaimsSet.Builder()
                .subject("employee")
                .claim("tokenType", type)
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.parse(algorithm)), claims);
        token.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return token.serialize();
    }
}
