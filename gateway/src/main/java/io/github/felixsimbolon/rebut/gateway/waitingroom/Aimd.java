package io.github.felixsimbolon.rebut.gateway.waitingroom;

/**
 * Additive increase, multiplicative decrease, the way TCP finds how fast it may send: go up by a fixed step while
 * things are fine, and halve as soon as they are not. Backing off fast and climbing slowly keeps an overloaded
 * service from being pushed again before it has recovered.
 */
final class Aimd {

    enum Direction {
        UP, DOWN, KEEP
    }

    record Decision(int rate, Direction direction) {
    }

    private Aimd() {
    }

    /**
     * @param window     what Order answered in the last complete window
     * @param step       added to the rate after a good window
     * @param minSamples answers a window needs before it may raise the rate; too few orders say nothing about
     *                   whether Order can take more. A bad window lowers the rate however few they were
     */
    static Decision next(int rate, RoomSettings.Adaptive limits, OrderWindow window, int step, int minSamples) {
        long samples = window.samples();
        if (samples == 0) {
            return new Decision(rate, Direction.KEEP);
        }
        if (window.p95Ms() > limits.targetP95().toMillis() || window.errorShare() > limits.maxErrorShare()) {
            int halved = Math.max(limits.minRate(), rate / 2);
            return new Decision(halved, halved < rate ? Direction.DOWN : Direction.KEEP);
        }
        if (samples < minSamples) {
            return new Decision(rate, Direction.KEEP);
        }
        int raised = (int) Math.min(limits.maxRate(), (long) rate + step);
        return new Decision(raised, raised > rate ? Direction.UP : Direction.KEEP);
    }
}
