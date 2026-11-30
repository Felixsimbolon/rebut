package io.github.felixsimbolon.rebut.demo.account;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Sign up, log in and who am I. Log out is Spring Security's own POST /api/logout. */
@RestController
class AuthController {

    record SignUp(String username, String password, String email) {
    }

    record Credentials(String username, String password) {
    }

    /** One message for an unknown name and a wrong password, so the answer does not tell which usernames exist. */
    static final String WRONG = "Wrong username or password.";

    private final AccountService accounts;
    private final AuthenticationManager authentication;
    private final SecurityContextRepository contexts;
    private final LoginLimiter limiter;

    AuthController(AccountService accounts, AuthenticationManager authentication, SecurityContextRepository contexts,
            LoginLimiter limiter) {
        this.accounts = accounts;
        this.authentication = authentication;
        this.contexts = contexts;
        this.limiter = limiter;
    }

    /** Always 200, so a page that is not logged in does not put a red 401 in the console at every load. */
    @GetMapping("/api/me")
    Map<String, Object> me(@AuthenticationPrincipal AccountPrincipal who) {
        return view(who);
    }

    @PostMapping("/api/signup")
    ResponseEntity<Map<String, Object>> signUp(@RequestBody SignUp body, HttpServletRequest request, HttpServletResponse response) {
        try {
            Account made = accounts.signUp(body.username(), body.password(), body.email());
            AccountPrincipal who = AccountPrincipal.of(made).withoutHash();
            startSession(who, request, response);
            return ResponseEntity.status(HttpStatus.CREATED).body(view(who));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        } catch (Accounts.UsernameTaken e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", "That username is taken. Pick another."));
        }
    }

    @PostMapping("/api/login")
    ResponseEntity<Map<String, Object>> login(@RequestBody Credentials body, HttpServletRequest request, HttpServletResponse response) {
        String username = AccountService.normalize(body.username());
        String address = request.getRemoteAddr();
        long wait = limiter.waitSeconds(username, address);
        if (wait > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, Long.toString(wait))
                    .body(Map.of("message", "Too many wrong tries. Wait " + wait + " seconds and try again."));
        }
        if (username.isEmpty() || body.password() == null || body.password().isEmpty()) {
            limiter.failed(username, address);
            return wrong();
        }
        Authentication checked;
        try {
            checked = authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(username, body.password()));
        } catch (AuthenticationException e) {
            limiter.failed(username, address);
            return wrong();
        }
        limiter.succeeded(username);
        AccountPrincipal who = ((AccountPrincipal) checked.getPrincipal()).withoutHash();
        startSession(who, request, response);
        return ResponseEntity.ok(view(who));
    }

    private static ResponseEntity<Map<String, Object>> wrong() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", WRONG));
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

    private static Map<String, Object> view(AccountPrincipal who) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("authenticated", who != null);
        if (who != null) {
            view.put("username", who.getUsername());
            view.put("email", who.email());
            view.put("role", who.role());
        }
        return view;
    }
}
