package examples.cache;

// stress/util/Stopwatch.java

/**
 * Measures elapsed time for one operation using the monotonic JVM clock. Use a separate
 * instance for each measurement and keep it on the calling thread.
 */
public final class Stopwatch {
    private long start;
    private long end;
    private boolean running;

    private Stopwatch() {}
    /**
     * Starts a new measurement immediately.
     *
     * @return running stopwatch
     */
    public static Stopwatch startNew() {
        Stopwatch s = new Stopwatch();
        s.start = System.nanoTime();
        s.running = true;
        return s;
    }
    /** Captures the end time on the first call. Subsequent calls leave that time intact. */
    public void stop() {
        if (running) {
            end = System.nanoTime();
            running = false;
        }
    }
    /**
     * Stops the timer if needed and returns its duration.
     *
     * @return elapsed whole milliseconds
     */
    public long stopAndGetMillis() { stop(); return (end - start) / 1_000_000; }
    /**
     * Stops the timer if needed and formats the elapsed time.
     *
     * @return elapsed whole milliseconds followed by {@code " ms"}
     */
    public String stopAndGetPretty() { return stopAndGetMillis() + " ms"; }
}
