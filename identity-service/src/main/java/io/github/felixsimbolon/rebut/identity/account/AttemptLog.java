package io.github.felixsimbolon.rebut.identity.account;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/**
 * When the attempts that the log in and sign up limits count were made, by key. Every instance of the service writes to
 * the same one, so two instances do not allow twice the tries.
 */
public interface AttemptLog {

    /** The attempts under the key made at {@code since} or later, oldest first. */
    List<Instant> since(String key, Instant since);

    void add(String key, Instant at);

    void clear(String key);

    /** Runs the action while no other call, on any instance, runs one for the same key. */
    <T> T alone(String key, Supplier<T> action);

    /** Deletes the attempts made before this, which no limit counts any more. */
    void forgetBefore(Instant before);
}
