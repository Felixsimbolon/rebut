package io.github.felixsimbolon.rebut.gateway.auth;

import java.util.Map;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;
import org.springframework.stereotype.Component;

/**
 * {@code POST /actuator/issuerkeys} fetches identity's keys again at once, for after one was revoked there. It is on
 * the management port, which is not published, so it has no login. Each gateway instance holds its own copy of the
 * keys and has to be asked itself.
 */
@Component
@WebEndpoint(id = "issuerkeys")
class IssuerKeysEndpoint {

    private final IssuerKeys keys;

    IssuerKeysEndpoint(IssuerKeys keys) {
        this.keys = keys;
    }

    @WriteOperation
    public WebEndpointResponse<Map<String, Object>> reload() {
        try {
            return new WebEndpointResponse<>(Map.of("fetched", keys.reload()));
        } catch (IssuerKeys.Unavailable e) {
            return new WebEndpointResponse<>(Map.of("message", e.getMessage()),
                    WebEndpointResponse.STATUS_SERVICE_UNAVAILABLE);
        }
    }
}
