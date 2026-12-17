package erp.notification.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.stereotype.Component;

@Component
class TrustedBearerClaims implements AuthenticationManagerResolver<HttpServletRequest> {
    private final String gatewayHost;
    private final List<String> servicePeers;
    private final Map<String, String> signingKeys;

    TrustedBearerClaims(@Value("${GATEWAY_PEER:gateway}") String gatewayHost,
            @Value("${TRUSTED_SERVICE_PEERS:erp-procurement,erp-inventory,erp-sales}") String servicePeers,
            @Value("${NOTIFICATION_SALES_KEY:}") String salesKey,
            @Value("${NOTIFICATION_PROCUREMENT_KEY:}") String procurementKey,
            @Value("${NOTIFICATION_INVENTORY_KEY:}") String inventoryKey) {
        if (gatewayHost.isBlank()) {
            throw new IllegalArgumentException("GATEWAY_PEER must identify the trusted gateway");
        }
        this.gatewayHost = gatewayHost;
        this.signingKeys = Map.of("erp-sales", salesKey, "erp-procurement", procurementKey,
                "erp-inventory", inventoryKey);
        this.servicePeers = Arrays.stream(servicePeers.split(",")).map(String::strip)
                .filter(host -> !host.isEmpty()).distinct().toList();
    }

    @Override
    public AuthenticationManager resolve(HttpServletRequest request) {
        return token -> {
            String remote = request.getRemoteAddr();
            return readClaims(((BearerTokenAuthenticationToken) token).getToken(), remote);
        };
    }

    boolean matchesHost(String remote, String host) {
        // 전달 헤더는 사용하지 않는다. 기동하지 않은 서비스의 DNS 실패는 다른 발신자에게 영향을 주지 않는다.
        try {
            InetAddress peer = InetAddress.getByName(remote);
            return Arrays.asList(InetAddress.getAllByName(host)).contains(peer);
        } catch (UnknownHostException ignored) {
            return false;
        }
    }

    private Authentication readClaims(String token, String remote) {
        try {
            var jwt = SignedJWT.parse(token);
            var claims = jwt.getJWTClaimsSet();
            String subject = claims.getSubject();
            String role = claims.getStringClaim("role");
            if (!"ACCESS".equals(claims.getStringClaim("tokenType")) || subject == null || subject.isBlank()
                    || role == null || role.isBlank() || claims.getExpirationTime() == null
                    || !claims.getExpirationTime().toInstant().isAfter(Instant.now())) {
                throw new InvalidBearerTokenException("Invalid access claims");
            }
            if ("NOTIFICATION_PUBLISHER".equals(role)) {
                String key = signingKeys.getOrDefault(subject, "");
                if (key.length() < 32 || !servicePeers.contains(subject)
                        || !matchesHost(remote, subject)
                        || !JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())
                        || !List.of("erp-notification").equals(claims.getAudience())
                        || claims.getExpirationTime().toInstant().isAfter(Instant.now().plusSeconds(90))
                        || !jwt.verify(new MACVerifier(key.getBytes(StandardCharsets.UTF_8)))) {
                    throw new InvalidBearerTokenException("Invalid publisher");
                }
            } else if (!matchesHost(remote, gatewayHost)) {
                throw new InvalidBearerTokenException("Employee token requires the gateway");
            }
            var identity = new PreAuthenticatedAuthenticationToken(subject, null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + role)));
            identity.setDetails(claims.getExpirationTime().toInstant());
            return identity;
        } catch (ParseException | JOSEException failure) {
            throw new InvalidBearerTokenException("Invalid access claims", failure);
        }
    }
}
