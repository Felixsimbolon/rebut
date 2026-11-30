package io.github.felixsimbolon.rebut.demo.account;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/** Sign up and the lookup the login check uses. */
@Service
public class AccountService implements UserDetailsService {

    static final Pattern USERNAME = Pattern.compile("[a-z0-9_.-]{3,32}");
    static final int MIN_PASSWORD = 8;
    /** BCrypt reads only the first 72 bytes, so a longer password would be silently cut. */
    static final int MAX_PASSWORD_BYTES = 72;
    static final int MAX_EMAIL = 254;
    /** The same loose shape as the store and Order use: the mail server is the judge of whether an address exists. */
    private static final Pattern EMAIL_SHAPE = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    private final Accounts accounts;
    private final PasswordEncoder encoder;
    private final Clock clock;

    public AccountService(Accounts accounts, PasswordEncoder encoder, Clock clock) {
        this.accounts = accounts;
        this.encoder = encoder;
        this.clock = clock;
    }

    /** A person types "Alice " and means "alice"; names are kept in one case so two spellings cannot be two accounts. */
    public static String normalize(String username) {
        return username == null ? "" : username.strip().toLowerCase(java.util.Locale.ROOT);
    }

    /** @throws IllegalArgumentException with a message the page shows as it is. */
    public Account signUp(String rawUsername, String password, String rawEmail) {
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
        String email = email(rawEmail);
        if (accounts.byUsername(username).isPresent()) {
            throw new Accounts.UsernameTaken(username);
        }
        return accounts.add(new Account(UUID.randomUUID(), username, encoder.encode(password), email, Account.USER,
                Instant.now(clock)));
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

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        return accounts.byUsername(normalize(username)).map(AccountPrincipal::of)
                .orElseThrow(() -> new UsernameNotFoundException("No such account"));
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
