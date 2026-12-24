package io.github.felixsimbolon.rebut.order.stock;

import java.util.OptionalLong;
import java.util.UUID;

/** Inventory's own count of one category, the truth the counter is reconciled against. */
public interface InventoryStock {

    /** Empty when the category has no counter: Inventory does not know it, or it sells particular seats. */
    OptionalLong available(UUID categoryId) throws InventoryUnavailable;

    /** Inventory did not answer, or answered with something other than a count. */
    final class InventoryUnavailable extends Exception {

        InventoryUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
