package me.mdabo.breakit;

import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import me.mdabo.breakit.OrderStore.Claim;
import me.mdabo.breakit.OrderView.Outcome;
import me.mdabo.breakit.PretendSystems.Reply;
import me.mdabo.breakit.PretendSystems.SystemDownException;
import org.springframework.stereotype.Component;

/** Moves orders forward, one attempt at a time. */
@Component
public class OrderWorker {

    private final OrderStore store;
    private final PretendSystems systems;
    private final Settings settings;
    private final ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor();

    OrderWorker(OrderStore store, PretendSystems systems, Settings settings) {
        this.store = store;
        this.systems = systems;
        this.settings = settings;
    }

    /** Makes the claimed attempt and saves how it went. */
    public void attempt(UUID visitor, Claim claim) throws InterruptedException {
        var outcome = store.breakerIsOpen(visitor, claim.system()) ? Outcome.NOT_CALLED : call(visitor, claim);
        store.settle(visitor, claim, outcome);
    }

    private Outcome call(UUID visitor, Claim claim) throws InterruptedException {
        // The key is the same on every attempt. That is what makes trying again safe.
        var requestKey = claim.orderId() + "/" + claim.system();
        var mode = store.switches(visitor).get(claim.system());
        var reply = calls.submit(() -> systems.call(claim.system(), mode, claim.orderId(), requestKey));
        try {
            return reply.get(settings.callTimeout().toMillis(), TimeUnit.MILLISECONDS) == Reply.DONE
                    ? Outcome.OK : Outcome.ALREADY_DONE;
        } catch (TimeoutException e) {
            // Stop listening, but let the other side finish: a real one would.
            return Outcome.TIMED_OUT;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof SystemDownException) {
                return Outcome.DOWN;
            }
            throw new IllegalStateException("Calling " + claim.system() + " failed", e.getCause());
        }
    }

    @PreDestroy
    void close() {
        calls.shutdown();
    }
}
