package io.github.felixsimbolon.rebut.identity.token;

import com.nimbusds.jose.jwk.RSAKey;
import java.util.List;
import java.util.Map;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;
import org.springframework.stereotype.Component;

/**
 * Lists the published keys, rotates on demand and revokes a leaked one. It lives on the management port, which is not published and not
 * routed by the gateway, so only someone inside the compose network can use it. There is no login on it for that
 * reason.
 */
@Component
@WebEndpoint(id = "signingkeys")
class SigningKeyEndpoint {

    private final KeyRing keys;

    SigningKeyEndpoint(KeyRing keys) {
        this.keys = keys;
    }

    @ReadOperation
    public Map<String, Object> list() {
        String active = keys.active().getKeyID();
        List<String> published = keys.published().stream().map(RSAKey::getKeyID).toList();
        return Map.of("active", active, "published", published);
    }

    @WriteOperation
    public Map<String, Object> rotate() {
        keys.rotate();
        return list();
    }

    /** {@code DELETE /actuator/signingkeys/{kid}}, for a key that must not wait out its retention. */
    @DeleteOperation
    public WebEndpointResponse<Map<String, Object>> revoke(@Selector String kid) {
        return keys.revoke(kid) ? new WebEndpointResponse<>(list())
                : new WebEndpointResponse<>(WebEndpointResponse.STATUS_NOT_FOUND);
    }
}
