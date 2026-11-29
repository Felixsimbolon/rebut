package io.github.felixsimbolon.rebut.demo.rush;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.springframework.stereotype.Component;

/** The last few things that happened, newest first, for the page's event list. */
@Component
public class EventLog {

    /** {@code kind} is one of rush, room, service, sold-out, promise, error. */
    public record Entry(long at, String kind, String text) {
    }

    private static final int KEEP = 60;

    private final Deque<Entry> entries = new ArrayDeque<>();

    public synchronized void add(String kind, String text) {
        entries.addFirst(new Entry(System.currentTimeMillis(), kind, text));
        while (entries.size() > KEEP) {
            entries.removeLast();
        }
    }

    public synchronized List<Entry> recent(int limit) {
        return new ArrayList<>(entries.stream().limit(limit).toList());
    }
}
