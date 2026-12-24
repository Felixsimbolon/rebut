package io.github.felixsimbolon.rebut.identity.web;

import io.github.felixsimbolon.rebut.identity.IdentityProperties;
import io.github.felixsimbolon.rebut.identity.token.TokenIssuer;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tokens for the demo's simulated buyers, without a password. The gateway does not route /internal and this service
 * has no published port, so anything inside the compose network can call it, as with Inventory's admin API. Only
 * simulated subjects are accepted, so it cannot mint a token for an account.
 */
@RestController
class InternalTokenController {

    record Request(List<String> subjects) {
    }

    private static final Pattern SIMULATED = Pattern.compile("(rush|you)-[A-Za-z0-9._-]{1,120}");

    private final TokenIssuer issuer;
    private final IdentityProperties properties;

    InternalTokenController(TokenIssuer issuer, IdentityProperties properties) {
        this.issuer = issuer;
        this.properties = properties;
    }

    @PostMapping("/internal/tokens")
    ResponseEntity<Object> mint(@RequestBody Request request) {
        List<String> subjects = request.subjects();
        int most = properties.internal().maxSubjects();
        if (subjects == null || subjects.isEmpty() || subjects.size() > most) {
            return Problems.of(HttpStatus.BAD_REQUEST, "Send between 1 and " + most + " subjects");
        }
        if (!subjects.stream().allMatch(s -> s != null && SIMULATED.matcher(s).matches())) {
            return Problems.of(HttpStatus.BAD_REQUEST, "Every subject must start with rush- or you-");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(issuer.simulated(subjects));
    }
}
