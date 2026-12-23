package me.mdabo.breakit;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import me.mdabo.breakit.OrderView.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Works on an order for as long as someone is watching it, sending each change to the page.
 *
 * <p>There is no background job, because the host stops the app when nobody is using it.
 */
@Component
public class OrderStream {

    private static final Logger log = LoggerFactory.getLogger(OrderStream.class);
    private static final long LOOK_AGAIN_MS = 200;

    private final OrderStore store;
    private final OrderWorker worker;
    private final Settings settings;
    private final Semaphore places;

    OrderStream(OrderStore store, OrderWorker worker, Settings settings) {
        this.store = store;
        this.worker = worker;
        this.settings = settings;
        this.places = new Semaphore(settings.maxStreams());
    }

    public SseEmitter open(UUID visitor, UUID orderId) {
        if (!places.tryAcquire()) {
            throw new BusyException("Too many people are watching orders right now. Try again in a minute.");
        }
        var emitter = new SseEmitter(settings.streamFor().plusSeconds(10).toMillis());
        Thread.ofVirtual().name("order-" + orderId).start(() -> {
            try {
                run(visitor, orderId, emitter);
                emitter.complete();
            } catch (IOException | IllegalStateException e) {
                log.debug("Stopped watching {}: {}", orderId, e.toString());
                emitter.completeWithError(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                emitter.complete();
            } catch (RuntimeException e) {
                log.error("Order {} hit a problem", orderId, e);
                emitter.completeWithError(e);
            } finally {
                places.release();
            }
        });
        return emitter;
    }

    private void run(UUID visitor, UUID orderId, SseEmitter emitter) throws IOException, InterruptedException {
        var end = Instant.now().plus(settings.streamFor());
        store.resume(visitor, orderId);
        OrderView sent = null;
        while (Instant.now().isBefore(end)) {
            var claim = store.claimNextStep(orderId);
            var order = store.find(visitor, orderId).orElseThrow();
            if (!order.equals(sent)) {
                emitter.send(SseEmitter.event().name("order").data(order));
                sent = order;
            }
            if (claim.isPresent()) {
                worker.attempt(visitor, claim.get());
            } else if (order.status() != Status.RUNNING) {
                return;
            } else {
                Thread.sleep(LOOK_AGAIN_MS);
            }
        }
    }
}
