package io.github.felixsimbolon.rebut.demo.account;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
class AdminSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminSeeder.class);

    private final AdminSettings settings;
    private final AccountService accounts;

    AdminSeeder(AdminSettings settings, AccountService accounts) {
        this.settings = settings;
        this.accounts = accounts;
    }

    /** An existing account of that name is left alone, so a changed password in the settings never overwrites a real one. */
    @Override
    public void run(ApplicationArguments args) {
        String username = AccountService.normalize(settings.username());
        String password = settings.password();
        if (password == null || password.isEmpty()) {
            log.info("No admin password is set (rebut.demo.admin.password), so no admin account is created.");
            return;
        }
        if (!AccountService.USERNAME.matcher(username).matches() || password.length() < AccountService.MIN_PASSWORD) {
            log.warn("The admin settings are not valid: the username needs 3 to 32 allowed characters and the password at least {}. No admin created.",
                    AccountService.MIN_PASSWORD);
            return;
        }
        if (accounts.seedAdmin(username, password)) {
            log.info("Created the admin account '{}'.", username);
        }
    }
}
