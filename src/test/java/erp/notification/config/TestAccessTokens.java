package erp.notification.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Date;

public final class TestAccessTokens {
    private static final byte[] KEY = new SecureRandom().generateSeed(64);

    public static final String PUBLISHER_KEY = "local-only-publisher-test-key-12345678";

    private TestAccessTokens() {}

    public static String issue(String subject, String role, int seconds) {
        var claims = new JWTClaimsSet.Builder().subject(subject).claim("role", role).claim("tokenType", "ACCESS")
                .expirationTime(Date.from(Instant.now().plusSeconds(seconds))).build();
        boolean publisher = role.equals("NOTIFICATION_PUBLISHER");
        var jwt = new SignedJWT(new JWSHeader(publisher ? JWSAlgorithm.HS256 : JWSAlgorithm.HS512),
                new JWTClaimsSet.Builder(claims).audience("erp-notification").build());
        try {
            jwt.sign(new MACSigner(publisher ? PUBLISHER_KEY.getBytes(java.nio.charset.StandardCharsets.UTF_8) : KEY));
        } catch (JOSEException failure) {
            throw new IllegalStateException(failure);
        }
        return jwt.serialize();
    }
}
