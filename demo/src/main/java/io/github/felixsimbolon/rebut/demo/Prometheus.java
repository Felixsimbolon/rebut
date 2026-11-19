package io.github.felixsimbolon.rebut.demo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The text format of /actuator/prometheus, enough to sum a counter's samples. */
public final class Prometheus {

    private record Sample(String name, String labels, double value) {
    }

    private final List<Sample> samples;

    private Prometheus(List<Sample> samples) {
        this.samples = samples;
    }

    public static Prometheus parse(String text) {
        List<Sample> samples = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            int brace = line.indexOf('{');
            int space = line.lastIndexOf(' ');
            if (space < 0) {
                continue;
            }
            boolean labelled = brace >= 0 && brace < space;
            String name = labelled ? line.substring(0, brace) : line.substring(0, space);
            String labels = labelled ? line.substring(brace, line.lastIndexOf('}') + 1) : "";
            try {
                samples.add(new Sample(name, labels, Double.parseDouble(line.substring(space + 1))));
            } catch (NumberFormatException e) {
                // A malformed line is skipped; the rest of the page is still useful.
            }
        }
        return new Prometheus(samples);
    }

    /** Whether the page has any sample with this name, as opposed to a zero. */
    public boolean has(String name) {
        return samples.stream().anyMatch(sample -> sample.name.equals(name));
    }

    /** The sum of every sample with this name whose labels contain all the fragments, such as outcome="limited". */
    public double sum(String name, String... labelFragments) {
        double sum = 0;
        for (Sample sample : samples) {
            if (sample.name.equals(name) && Arrays.stream(labelFragments).allMatch(sample.labels::contains)) {
                sum += sample.value;
            }
        }
        return sum;
    }
}
