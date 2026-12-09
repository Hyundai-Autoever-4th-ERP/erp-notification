package erp.notification.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TrustedBearerClaimsTest {
    @Test
    void rejectsDirectPeerEvenWithForwardingHeadersAndValidToken() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.10");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        var manager = new TrustedBearerClaims("127.0.0.1", "127.0.0.2").resolve(request);
        var token = new BearerTokenAuthenticationToken(TestAccessTokens.issue("employee", "ADMIN", 60));
        assertThatThrownBy(() -> manager.authenticate(token)).isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void acceptsAllowedInternalPeerWithoutGateway() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.2");
        var manager = new TrustedBearerClaims("127.0.0.1", "127.0.0.3,127.0.0.2").resolve(request);
        var token = new BearerTokenAuthenticationToken(TestAccessTokens.issue("employee", "HQ_STAFF", 60));
        assertThat(manager.authenticate(token).getName()).isEqualTo("employee");
    }

    @Test
    void rejectsPublisherSubjectOfAnotherInternalPeer() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.2");
        var manager = new TrustedBearerClaims("127.0.0.1", "127.0.0.2,127.0.0.3").resolve(request);
        var token = new BearerTokenAuthenticationToken(TestAccessTokens.issue("127.0.0.3", "NOTIFICATION_PUBLISHER", 60));
        assertThatThrownBy(() -> manager.authenticate(token)).isInstanceOf(InvalidBearerTokenException.class);
    }
}
