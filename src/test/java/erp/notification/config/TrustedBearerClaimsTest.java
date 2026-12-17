package erp.notification.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TrustedBearerClaimsTest {
    @Test
    void rejectsDirectPeerEvenWithForwardingHeadersAndValidToken() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.10");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        var manager = new TrustedBearerClaims("127.0.0.1", "127.0.0.2", "", "", "").resolve(request);
        var token = new BearerTokenAuthenticationToken(TestAccessTokens.issue("employee", "ADMIN", 60));
        assertThatThrownBy(() -> manager.authenticate(token)).isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void rejectsEmployeeTokenFromServicePeer() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.2");
        var manager = new TrustedBearerClaims("127.0.0.1", "127.0.0.3,127.0.0.2", "", "", "").resolve(request);
        var token = new BearerTokenAuthenticationToken(TestAccessTokens.issue("employee", "HQ_STAFF", 60));
        assertThatThrownBy(() -> manager.authenticate(token)).isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void rejectsWrongPeerSignatureAndLifetime() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        var valid = new BearerTokenAuthenticationToken(TestAccessTokens.issue("erp-procurement",
                "NOTIFICATION_PUBLISHER", 60));
        var peers = new LocalPublisherPeers().localPeers();
        var longLived = new BearerTokenAuthenticationToken(TestAccessTokens.issue("erp-procurement",
                "NOTIFICATION_PUBLISHER", 300));
        assertThatThrownBy(() -> peers.resolve(request).authenticate(longLived))
                .isInstanceOf(InvalidBearerTokenException.class);
        String[] parts = valid.getToken().split("[.]");
        var tampered = new BearerTokenAuthenticationToken(parts[0] + "." + parts[1] + "." + "A".repeat(43));
        assertThatThrownBy(() -> peers.resolve(request).authenticate(tampered))
                .isInstanceOf(InvalidBearerTokenException.class);
        request.setRemoteAddr("127.0.0.2");
        assertThatThrownBy(() -> peers.resolve(request).authenticate(valid))
                .isInstanceOf(InvalidBearerTokenException.class);
    }
}
