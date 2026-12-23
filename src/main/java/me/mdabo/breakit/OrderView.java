package me.mdabo.breakit;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** An order as the page sees it. */
public record OrderView(UUID id, Status status, List<Step> steps, List<Attempt> attempts) {

    public enum Status { RUNNING, PARKED, DONE }

    public enum StepStatus { WAITING, CALLING, DONE }

    public enum Outcome {
        OK,
        /** The system had carried out this request earlier, so it did not do it again. */
        ALREADY_DONE,
        TIMED_OUT,
        DOWN,
        /** The system had failed too often, so it was left alone. */
        NOT_CALLED;

        boolean succeeded() {
            return this == OK || this == ALREADY_DONE;
        }
    }

    public record Step(OutsideSystem system, StepStatus status, int attempts, Instant nextAttemptAt) {}

    public record Attempt(long id, OutsideSystem system, int attempt, Outcome outcome, Instant at) {}
}
