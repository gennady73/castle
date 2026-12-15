package io.github.gennady73.castle.trial.harness;

import java.util.Arrays;

/** Latency samples in microseconds, with nearest-rank percentiles. Not thread safe. */
final class Percentiles {

    private long[] samples = new long[1024];
    private int size;

    void add(long micros) {
        if (size == samples.length) {
            samples = Arrays.copyOf(samples, size * 2);
        }
        samples[size++] = micros;
    }

    int size() {
        return size;
    }

    /** The p-th percentile in milliseconds, or -1 without samples. */
    double millis(double p) {
        if (size == 0) {
            return -1;
        }
        long[] sorted = Arrays.copyOf(samples, size);
        Arrays.sort(sorted);
        int rank = (int) Math.ceil(p / 100.0 * size);
        return Math.round(sorted[Math.max(0, Math.min(size - 1, rank - 1))] / 100.0) / 10.0;
    }
}
