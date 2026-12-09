package erp.notification.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayBearerClaimsTest {
    @Test
    void rejectsDirectPeerEvenWithForwardingHeadersAndValidToken() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.10");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        var manager = new GatewayBearerClaims("127.0.0.1").resolve(request);
        var token = new BearerTokenAuthenticationToken(TestAccessTokens.issue("employee", "ADMIN", 60));
        assertThatThrownBy(() -> manager.authenticate(token)).isInstanceOf(InvalidBearerTokenException.class);
    }
}
