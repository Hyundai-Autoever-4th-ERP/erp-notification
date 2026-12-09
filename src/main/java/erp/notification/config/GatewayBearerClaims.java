package erp.notification.config;

import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.text.ParseException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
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
final class GatewayBearerClaims implements AuthenticationManagerResolver<HttpServletRequest> {
    private final String gatewayHost;

    GatewayBearerClaims(@Value("${GATEWAY_PEER:gateway}") String gatewayHost) {
        if (gatewayHost.isBlank()) {
            throw new IllegalArgumentException("GATEWAY_PEER must identify the trusted gateway");
        }
        this.gatewayHost = gatewayHost;
    }

    @Override
    public AuthenticationManager resolve(HttpServletRequest request) {
        return token -> {
            // 프록시 헤더 대신 소켓의 상대 주소를 확인한 뒤 Gateway가 검증한 클레임을 사용한다.
            try {
                InetAddress peer = InetAddress.getByName(request.getRemoteAddr());
                if (!Arrays.asList(InetAddress.getAllByName(gatewayHost)).contains(peer)) {
                    throw new InvalidBearerTokenException("Untrusted gateway peer");
                }
            } catch (UnknownHostException failure) {
                throw new InvalidBearerTokenException("Unknown gateway peer", failure);
            }
            return readClaims(((BearerTokenAuthenticationToken) token).getToken());
        };
    }

    private Authentication readClaims(String token) {
        try {
            var claims = SignedJWT.parse(token).getJWTClaimsSet();
            String subject = claims.getSubject();
            String role = claims.getStringClaim("role");
            if (!"ACCESS".equals(claims.getStringClaim("tokenType")) || subject == null || subject.isBlank()
                    || role == null || role.isBlank() || claims.getExpirationTime() == null
                    || !claims.getExpirationTime().toInstant().isAfter(Instant.now())) {
                throw new InvalidBearerTokenException("Invalid access claims");
            }
            return new PreAuthenticatedAuthenticationToken(subject, null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        } catch (ParseException failure) {
            throw new InvalidBearerTokenException("Invalid access claims", failure);
        }
    }
}
