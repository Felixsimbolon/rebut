package io.github.felixsimbolon.rebut.notification;

import java.util.Optional;
import java.util.UUID;

/** Where the mail text gets a category's name from; empty when it cannot be found right now. */
interface CategoryNames {

    Optional<String> nameOf(UUID categoryId);
}
