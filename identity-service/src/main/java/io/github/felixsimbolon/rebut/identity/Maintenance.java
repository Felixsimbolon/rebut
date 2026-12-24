package io.github.felixsimbolon.rebut.identity;

import io.github.felixsimbolon.rebut.identity.session.RefreshTokens;
import io.github.felixsimbolon.rebut.identity.token.KeyRing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The first key at startup, then on a schedule: rotation when the key is old, and deleting what has expired. */
@Component
class Maintenance implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(Maintenance.class);

    private final KeyRing keys;
    private final RefreshTokens refreshTokens;

    Maintenance(KeyRing keys, RefreshTokens refreshTokens) {
        this.keys = keys;
        this.refreshTokens = refreshTokens;
    }

    @Override
    public void run(ApplicationArguments args) {
        keys.active();
    }

    @Scheduled(fixedDelayString = "${identity.keys.check-interval:1h}", initialDelayString = "${identity.keys.check-interval:1h}")
    void check() {
        keys.rotateIfDue();
        int removed = keys.deleteExpired();
        int families = refreshTokens.deleteExpired();
        if (removed > 0 || families > 0) {
            log.info("Deleted {} retired signing keys and {} expired refresh token families.", removed, families);
        }
    }
}
