package io.github.felixsimbolon.rebut.demo.rush;

import io.github.felixsimbolon.rebut.demo.DemoProperties;

/** What the page asks for. Null fields take the page's defaults. */
public record RushRequest(Integer buyers, Integer tickets, Integer bots, Boolean waitingRoom, Integer admitRate,
        Integer rampSeconds) {

    /** Smallest event: every stand needs at least one ticket. */
    public static final int MIN_TICKETS = 8;

    /** The request with defaults filled in, or IllegalArgumentException naming the limit that was passed. */
    public RushRequest resolved(DemoProperties props) {
        DemoProperties.Limits limits = props.limits();
        DemoProperties.Defaults defaults = props.defaults();
        RushRequest request = new RushRequest(
                buyers != null ? buyers : defaults.buyers(),
                tickets != null ? tickets : defaults.tickets(),
                bots != null ? bots : defaults.bots(),
                waitingRoom != null ? waitingRoom : defaults.waitingRoom(),
                admitRate != null ? admitRate : defaults.admitRate(),
                rampSeconds != null ? rampSeconds : defaults.rampSeconds());
        within("buyers", request.buyers, 1, limits.buyers());
        within("tickets", request.tickets, MIN_TICKETS, limits.tickets());
        within("bots", request.bots, 0, limits.bots());
        within("rampSeconds", request.rampSeconds, 1, limits.rampSeconds());
        if (request.waitingRoom) {
            within("admitRate", request.admitRate, 1, limits.admitRate());
        }
        return request;
    }

    private static void within(String name, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
        }
    }
}
