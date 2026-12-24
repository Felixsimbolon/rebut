package io.github.felixsimbolon.rebut.identity.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.felixsimbolon.rebut.identity.account.Account;
import io.github.felixsimbolon.rebut.identity.account.AccountService;
import io.github.felixsimbolon.rebut.identity.account.Accounts;
import io.github.felixsimbolon.rebut.identity.account.LoginLimiter;
import io.github.felixsimbolon.rebut.identity.account.SignUpLimiter;
import io.github.felixsimbolon.rebut.identity.session.RefreshTokens;
import io.github.felixsimbolon.rebut.identity.token.TokenIssuer;
import io.github.felixsimbolon.rebut.identity.token.TokenReader;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** The public account API, reached through the gateway and by the demo's backend. */
@RestController
class AuthController {

    record SignUp(String username, String password, String email) {
    }

    record Credentials(String username, String password) {
    }

    record RefreshRequest(String refreshToken) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record AccountView(UUID id, String username, String role, String email) {

        static AccountView of(Account account) {
            return new AccountView(account.id(), account.username(), account.role(), account.email());
        }
    }

    record Tokens(String accessToken, String tokenType, Instant expiresAt, long expiresIn, String refreshToken,
            AccountView account) {
    }

    /** One message for an unknown name and a wrong password, so the answer does not tell which usernames exist. */
    static final String WRONG = "Wrong username or password.";
    private static final String BEARER = "Bearer ";

    private final AccountService accounts;
    private final LoginLimiter loginLimiter;
    private final SignUpLimiter signUpLimiter;
    private final TokenIssuer issuer;
    private final TokenReader reader;
    private final RefreshTokens refreshTokens;
    private final Clock clock;

    AuthController(AccountService accounts, LoginLimiter loginLimiter, SignUpLimiter signUpLimiter, TokenIssuer issuer,
            TokenReader reader, RefreshTokens refreshTokens, Clock clock) {
        this.accounts = accounts;
        this.loginLimiter = loginLimiter;
        this.signUpLimiter = signUpLimiter;
        this.issuer = issuer;
        this.reader = reader;
        this.refreshTokens = refreshTokens;
        this.clock = clock;
    }

    @PostMapping("/auth/signup")
    ResponseEntity<Object> signUp(@RequestBody SignUp body, HttpServletRequest request) {
        try {
            AccountService.NewAccount wanted = accounts.check(body.username(), body.password(), body.email());
            long wait = signUpLimiter.tryAcquire(ClientAddress.of(request));
            if (wait > 0) {
                return Problems.tooMany("Too many sign ups from this address. Wait " + wait + " seconds and try again.", wait);
            }
            Account made = accounts.create(wanted);
            return tokens(HttpStatus.CREATED, made, refreshTokens.start(made.id()));
        } catch (IllegalArgumentException e) {
            return Problems.of(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Accounts.UsernameTaken e) {
            return Problems.of(HttpStatus.CONFLICT, "That username is taken. Pick another.");
        }
    }

    @PostMapping("/auth/login")
    ResponseEntity<Object> login(@RequestBody Credentials body, HttpServletRequest request) {
        String username = AccountService.normalize(body.username());
        String address = ClientAddress.of(request);
        long wait = loginLimiter.waitSeconds(username, address);
        if (wait > 0) {
            return Problems.tooMany("Too many wrong tries. Wait " + wait + " seconds and try again.", wait);
        }
        Optional<Account> account = username.isEmpty() || body.password() == null || body.password().isEmpty()
                ? Optional.empty()
                : accounts.authenticate(username, body.password());
        if (account.isEmpty()) {
            loginLimiter.failed(username, address);
            return Problems.of(HttpStatus.UNAUTHORIZED, WRONG);
        }
        loginLimiter.succeeded(username);
        return tokens(HttpStatus.OK, account.get(), refreshTokens.start(account.get().id()));
    }

    @PostMapping("/auth/refresh")
    ResponseEntity<Object> refresh(@RequestBody RefreshRequest body) {
        return refreshTokens.rotate(body.refreshToken())
                .flatMap(rotated -> accounts.byId(rotated.userId())
                        .map(account -> tokens(HttpStatus.OK, account, rotated.token())))
                .orElseGet(() -> Problems.of(HttpStatus.UNAUTHORIZED, "The refresh token is not valid. Log in again."));
    }

    @PostMapping("/auth/logout")
    ResponseEntity<Void> logout(@RequestBody RefreshRequest body) {
        refreshTokens.revoke(body.refreshToken());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/auth/me")
    ResponseEntity<Object> me(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return Problems.unauthorized("A bearer token is required", "Bearer");
        }
        // A simulated buyer's token is valid at the gateway but has no account, so it gets the same answer.
        return reader.subject(authorization.substring(BEARER.length()).strip())
                .flatMap(AuthController::accountId)
                .flatMap(accounts::byId)
                .<ResponseEntity<Object>>map(account -> ResponseEntity.ok()
                        .cacheControl(CacheControl.noStore()).body(AccountView.of(account)))
                .orElseGet(() -> Problems.unauthorized("The token is not valid", "Bearer error=\"invalid_token\""));
    }

    private static Optional<UUID> accountId(String subject) {
        if (!subject.startsWith("user-")) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(subject.substring("user-".length())));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private ResponseEntity<Object> tokens(HttpStatus status, Account account, String refreshToken) {
        TokenIssuer.Issued access = issuer.access(account.subject(), account.role());
        long expiresIn = Duration.between(Instant.now(clock), access.expiresAt()).toSeconds();
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new Tokens(access.token(), "Bearer", access.expiresAt(), expiresIn, refreshToken,
                        AccountView.of(account)));
    }
}
