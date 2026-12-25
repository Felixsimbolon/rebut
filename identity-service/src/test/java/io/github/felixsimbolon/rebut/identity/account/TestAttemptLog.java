package io.github.felixsimbolon.rebut.identity.account;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** The attempt table in memory, for tests without a database. One object stands for the one database. */
public class TestAttemptLog implements AttemptLog {

    private final Map<String, List<Instant>> rows = new HashMap<>();

    @Override
    public synchronized List<Instant> since(String key, Instant since) {
        return rows.getOrDefault(key, List.of()).stream().filter(at -> !at.isBefore(since)).sorted().toList();
    }

    @Override
    public synchronized void add(String key, Instant at) {
        rows.computeIfAbsent(key, k -> new ArrayList<>()).add(at);
    }

    @Override
    public synchronized void clear(String key) {
        rows.remove(key);
    }

    /** One lock for every key, which is stricter than the database and enough here. */
    @Override
    public synchronized <T> T alone(String key, Supplier<T> action) {
        return action.get();
    }

    @Override
    public synchronized void forgetBefore(Instant before) {
        rows.values().forEach(times -> times.removeIf(at -> at.isBefore(before)));
    }
}
