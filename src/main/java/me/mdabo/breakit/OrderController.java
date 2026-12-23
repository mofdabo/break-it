package me.mdabo.breakit;

import io.swagger.v3.oas.annotations.Operation;
import java.util.Map;
import java.util.UUID;
import me.mdabo.breakit.OutsideSystem.Mode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** The visitor is a random id made by their browser. Nothing about the person is stored. */
@RestController
@RequestMapping("/api")
class OrderController {

    record VisitorView(Map<OutsideSystem, Mode> switches, OrderView order) {}

    record SwitchRequest(Mode mode) {}

    private final OrderStore store;
    private final OrderStream stream;
    private final Settings settings;

    OrderController(OrderStore store, OrderStream stream, Settings settings) {
        this.store = store;
        this.stream = stream;
        this.settings = settings;
    }

    @Operation(summary = "A visitor's switches and their latest order")
    @GetMapping("/visitors/{visitor}")
    VisitorView visitor(@PathVariable UUID visitor) {
        var order = store.latestOrder(visitor).flatMap(id -> store.find(visitor, id)).orElse(null);
        return new VisitorView(store.switches(visitor), order);
    }

    @Operation(summary = "Place an order",
            description = "Send the same Idempotency-Key again and you get the same order back, not a second one.")
    @PostMapping("/visitors/{visitor}/orders")
    ResponseEntity<OrderView> place(@PathVariable UUID visitor, @RequestHeader("Idempotency-Key") String key) {
        if (key.isBlank() || key.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must be 1 to 100 characters");
        }
        if (store.findByKey(visitor, key).isEmpty()) {
            if (store.placedInLastHour(visitor) >= settings.visitorHourlyLimit()) {
                throw new BusyException("That's a lot of orders. Try again in an hour.");
            }
            if (store.placedInLastHour() >= settings.totalHourlyLimit()) {
                throw new BusyException("The demo is very busy right now. Try again in an hour.");
            }
        }
        var placed = store.place(visitor, key);
        var order = store.find(visitor, placed.orderId()).orElseThrow();
        return ResponseEntity.status(placed.isNew() ? HttpStatus.CREATED : HttpStatus.OK).body(order);
    }

    @Operation(summary = "Work on an order and watch it live",
            description = "Server-sent events. Each one is the whole order. A parked order is picked up again.")
    @GetMapping(path = "/visitors/{visitor}/orders/{orderId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> watch(@PathVariable UUID visitor, @PathVariable UUID orderId) {
        if (store.find(visitor, orderId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such order");
        }
        // "no-transform" stops a server in between from holding updates back to compress them.
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .body(stream.open(visitor, orderId));
    }

    @Operation(summary = "Break or fix a system")
    @PutMapping("/visitors/{visitor}/switches/{system}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setSwitch(@PathVariable UUID visitor, @PathVariable OutsideSystem system, @RequestBody SwitchRequest request) {
        if (request.mode() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode must be WORKING, SLOW or DOWN");
        }
        store.setSwitch(visitor, system, request.mode());
    }

    @Operation(summary = "Running totals for everyone's orders")
    @GetMapping("/totals")
    OrderStore.Totals totals() {
        return store.totals();
    }
}
