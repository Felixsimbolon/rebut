package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;

/** The record of which (order, kind) pairs were notified. Written inside the caller's transaction. */
interface SentRows {

    /** True if this call added the row, false if the order and kind already had one. */
    boolean insert(NotificationJob job);
}
