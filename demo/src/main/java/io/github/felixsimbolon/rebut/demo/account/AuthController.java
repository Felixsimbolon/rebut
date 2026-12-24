package io.github.felixsimbolon.rebut.demo.account;

import io.github.felixsimbolon.rebut.demo.identity.IdentityClient;
import io.github.felixsimbolon.rebut.demo.identity.IdentityProperties;
import io.github.felixsimbolon.rebut.demo.identity.SessionExpired;
import io.github.felixsimbolon.rebut.demo.identity.SessionTokens;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sign up, log in and who am I, answered by asking identity. The page gets a session cookie as before; identity's
 * tokens stay on this side. Log out is Spring Security's own POST /api/logout.
 */
@RestController
class AuthController {

    record SignUp(String username, String password, String email) {
    }

    record Credentials(String username, String password) {
    }

    private final IdentityClient identity;
    private final IdentityProperties properties;
    private final SecurityContextRepository contexts;
    private final Clock clock;

    AuthController(IdentityClient identity, IdentityProperties properties, SecurityContextRepository contexts,
            Clock clock) {
        this.identity = identity;
        this.properties = properties;
        this.contexts = contexts;
        this.clock = clock;
    }

    /** Always 200, so a page that is not logged in does not put a red 401 in the console at every load. */
    @GetMapping("/api/me")
    Map<String, Object> me(@AuthenticationPrincipal AccountPrincipal who, HttpServletRequest request)
            throws InterruptedException {
        if (who == null) {
            return anonymous();
        }
        try {
            Optional<IdentityClient.Account> account = identity.me(who.tokens().value());
            if (account.isEmpty()) {
                endSession(request);
                return anonymous();
            }
            return view(account.get().username(), account.get().email(), account.get().role());
        } catch (SessionExpired e) {
            endSession(request);
            return anonymous();
        } catch (IOException e) {
            // Identity is away; the session still says who this is.
            return view(who.username(), who.email(), who.role());
        }
    }

    @PostMapping("/api/signup")
    ResponseEntity<Map<String, Object>> signUp(@RequestBody SignUp body, HttpServletRequest request,
            HttpServletResponse response) throws InterruptedException {
        try {
            return finish(identity.signUp(body.username(), body.password(), body.email(), request.getRemoteAddr()),
                    HttpStatus.CREATED, request, response);
        } catch (IOException e) {
            return identityAway();
        }
    }

    @PostMapping("/api/login")
    ResponseEntity<Map<String, Object>> login(@RequestBody Credentials body, HttpServletRequest request,
            HttpServletResponse response) throws InterruptedException {
        try {
            return finish(identity.logIn(body.username(), body.password(), request.getRemoteAddr()),
                    HttpStatus.OK, request, response);
        } catch (IOException e) {
            return identityAway();
        }
    }

    private ResponseEntity<Map<String, Object>> finish(IdentityClient.Answer answer, HttpStatus success,
            HttpServletRequest request, HttpServletResponse response) {
        if (answer.grant() != null) {
            IdentityClient.Account account = answer.grant().account();
            AccountPrincipal who = new AccountPrincipal(account.id(), account.username(), account.email(),
                    account.role(), new SessionTokens(identity, clock, properties.refreshMargin(), answer.grant()));
            startSession(who, request, response);
            return ResponseEntity.status(success).body(view(who.username(), who.email(), who.role()));
        }
        // The refusals identity words for the person pass through; anything else is our problem, not theirs.
        return switch (answer.status()) {
            case 400, 401, 409, 429 -> {
                ResponseEntity.BodyBuilder refused = ResponseEntity.status(answer.status());
                if (answer.retryAfter() != null) {
                    refused.header(HttpHeaders.RETRY_AFTER, Long.toString(answer.retryAfter()));
                }
                yield refused.body(Map.of("message", answer.message()));
            }
            default -> identityAway();
        };
    }

    private static ResponseEntity<Map<String, Object>> identityAway() {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("message", "Accounts are not reachable right now. Try again in a moment."));
    }

    /** A new session id after the login, so an id planted before it is worthless. */
    private void startSession(AccountPrincipal who, HttpServletRequest request, HttpServletResponse response) {
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(who, null, who.getAuthorities()));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
    }

    static void endSession(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
    }

    private static Map<String, Object> anonymous() {
        return Map.of("authenticated", false);
    }

    private static Map<String, Object> view(String username, String email, String role) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("authenticated", true);
        view.put("username", username);
        view.put("email", email);
        view.put("role", role);
        return view;
    }
}
