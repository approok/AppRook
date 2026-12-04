package com.approok.examples.management;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Allows an isolated demo to cross calendar boundaries while using the real socket path. */
final class DemoCalendarClock extends Clock {
    private final Path file;
    private final ZoneId zone;

    static Clock fromEnvironment() {
        String file = System.getenv("APPROOK_DEMO_CALENDAR_CLOCK_FILE");
        return file == null ? Clock.systemUTC() : new DemoCalendarClock(Path.of(file), ZoneOffset.UTC);
    }

    private DemoCalendarClock(Path file, ZoneId zone) {
        this.file = file;
        this.zone = zone;
    }

    @Override public Instant instant() {
        try { return Instant.parse(Files.readString(file).strip()); }
        catch (IOException failure) { throw new UncheckedIOException("Demo calendar clock could not be read", failure); }
    }

    @Override public ZoneId getZone() { return zone; }
    @Override public Clock withZone(ZoneId zone) { return new DemoCalendarClock(file, zone); }
}
