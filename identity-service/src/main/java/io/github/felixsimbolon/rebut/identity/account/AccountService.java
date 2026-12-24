package io.github.felixsimbolon.rebut.identity.account;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** The username, password and email rules, and the password check of a log in. */
@Service
public class AccountService {

    static final Pattern USERNAME = Pattern.compile("[a-z0-9_.-]{3,32}");
    static final int MIN_PASSWORD = 8;
    /** BCrypt reads only the first 72 bytes, so a longer password would be silently cut. */
    static final int MAX_PASSWORD_BYTES = 72;
    static final int MAX_EMAIL = 254;
    /** The same loose shape as the store and Order use: the mail server is the judge of whether an address exists. */
    private static final Pattern EMAIL_SHAPE = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    /** A sign up that passed the rules and is not written yet. */
    public record NewAccount(String username, String password, String email) {
    }

    private final Accounts accounts;
    private final PasswordEncoder encoder;
    private final Clock clock;
    /** Compared against when the name is unknown, so that answer takes as long as a wrong password. */
    private final String noSuchAccount;

    public AccountService(Accounts accounts, PasswordEncoder encoder, Clock clock) {
        this.accounts = accounts;
        this.encoder = encoder;
        this.clock = clock;
        this.noSuchAccount = encoder.encode(UUID.randomUUID().toString());
    }

    /** A person types "Alice " and means "alice"; names are kept in one case so two spellings cannot be two accounts. */
    public static String normalize(String username) {
        return username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
    }

    /** @throws IllegalArgumentException with a message a page can show as it is. */
    public NewAccount check(String rawUsername, String password, String rawEmail) {
        String username = normalize(rawUsername);
        if (!USERNAME.matcher(username).matches()) {
            throw new IllegalArgumentException("The username needs 3 to 32 characters: letters, digits, dot, dash or underscore.");
        }
        if (password == null || password.length() < MIN_PASSWORD) {
            throw new IllegalArgumentException("The password needs at least " + MIN_PASSWORD + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new IllegalArgumentException("The password can be at most " + MAX_PASSWORD_BYTES + " bytes long.");
        }
        return new NewAccount(username, password, email(rawEmail));
    }

    public Account create(NewAccount wanted) {
        // Asked first so a taken name does not cost a BCrypt hash; the unique index still decides a race.
        if (accounts.byUsername(wanted.username()).isPresent()) {
            throw new Accounts.UsernameTaken(wanted.username());
        }
        return accounts.add(new Account(UUID.randomUUID(), wanted.username(), encoder.encode(wanted.password()),
                wanted.email(), Account.USER, Instant.now(clock)));
    }

    public Account signUp(String username, String password, String email) {
        return create(check(username, password, email));
    }

    /** The account when the name and password match. An empty answer does not say which of the two was wrong. */
    public Optional<Account> authenticate(String username, String password) {
        Optional<Account> account = accounts.byUsername(normalize(username));
        String hash = account.map(Account::passwordHash).orElse(noSuchAccount);
        // BCrypt refuses anything past 72 bytes; no account can have such a password.
        boolean tooLong = password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES;
        boolean matches = encoder.matches(tooLong ? "" : password, hash);
        return matches && !tooLong ? account : Optional.empty();
    }

    public Optional<Account> byId(UUID id) {
        return accounts.byId(id);
    }

    /** Adds the admin the settings name, once. Returns false when that username already exists. */
    boolean seedAdmin(String username, String password) {
        if (accounts.byUsername(username).isPresent()) {
            return false;
        }
        try {
            accounts.add(new Account(UUID.randomUUID(), username, encoder.encode(password), null, Account.ADMIN,
                    Instant.now(clock)));
            return true;
        } catch (Accounts.UsernameTaken e) {
            return false;
        }
    }

    private static String email(String given) {
        if (given == null || given.isBlank()) {
            return null;
        }
        String address = given.strip();
        if (address.length() > MAX_EMAIL || !EMAIL_SHAPE.matcher(address).matches()) {
            throw new IllegalArgumentException("That does not look like an email address. Use name@example.com or leave it empty.");
        }
        return address;
    }
}
