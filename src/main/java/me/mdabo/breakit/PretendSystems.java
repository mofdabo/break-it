package me.mdabo.breakit;

import java.time.Duration;
import java.util.UUID;
import me.mdabo.breakit.OutsideSystem.Mode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Stands in for the systems a real order would call. Like a good payment provider, each one
 * remembers the request keys it has carried out and won't carry one out twice.
 *
 * <p>A slow system does the work and then answers too late the first time. That is the awkward
 * case: the card is charged, but the caller can't know it.
 */
@Component
public class PretendSystems {

    public enum Reply { DONE, ALREADY_DONE }

    public static class SystemDownException extends RuntimeException {}

    private static final Duration USUAL_REPLY = Duration.ofMillis(400);

    private final JdbcClient db;
    private final Settings settings;

    PretendSystems(JdbcClient db, Settings settings) {
        this.db = db;
        this.settings = settings;
    }

    public Reply call(OutsideSystem system, Mode mode, UUID orderId, String requestKey) throws InterruptedException {
        if (mode == Mode.DOWN) {
            throw new SystemDownException();
        }
        boolean isNew = db.sql("""
                insert into system_records (system, request_key, order_id) values (?, ?, ?)
                on conflict do nothing""")
                .params(system.name(), requestKey, orderId).update() == 1;
        Thread.sleep(mode == Mode.SLOW && isNew ? settings.slowReply() : USUAL_REPLY);
        return isNew ? Reply.DONE : Reply.ALREADY_DONE;
    }
}
