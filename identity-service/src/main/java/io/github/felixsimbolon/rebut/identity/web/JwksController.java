package io.github.felixsimbolon.rebut.identity.web;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import io.github.felixsimbolon.rebut.identity.token.KeyRing;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The public halves of the published keys. The gateway reads them on the compose network; it does not route this. */
@RestController
class JwksController {

    private final KeyRing keys;

    JwksController(KeyRing keys) {
        this.keys = keys;
    }

    @GetMapping("/.well-known/jwks.json")
    Map<String, Object> jwks() {
        List<JWK> published = List.copyOf(keys.published());
        return new JWKSet(published).toPublicJWKSet().toJSONObject();
    }
}
