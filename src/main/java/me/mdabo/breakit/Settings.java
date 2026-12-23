package me.mdabo.breakit;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Timings and limits. The values and what they mean are in application.yml. */
@ConfigurationProperties("break-it")
public record Settings(
        Duration callTimeout,
        Duration slowReply,
        Duration firstWait,
        int failuresToOpen,
        Duration openFor,
        Duration lease,
        Duration streamFor,
        int visitorHourlyLimit,
        int totalHourlyLimit,
        int maxStreams) {

    /** Doubles after each failure: 1 s, 2 s, 4 s. */
    Duration waitAfter(int failures) {
        return firstWait.multipliedBy(1L << Math.min(Math.max(failures, 1) - 1, 10));
    }
}
