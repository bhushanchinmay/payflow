package com.payflow.persistence;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

final class DatabaseTime {
    private DatabaseTime() {}

    /** PostgreSQL stores microseconds. Dropping finer digits first keeps returned and stored times equal. */
    static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MICROS); }
}
