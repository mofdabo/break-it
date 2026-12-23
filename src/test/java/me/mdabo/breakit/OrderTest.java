package me.mdabo.breakit;

import static me.mdabo.breakit.OrderView.Outcome.ALREADY_DONE;
import static me.mdabo.breakit.OrderView.Outcome.DOWN;
import static me.mdabo.breakit.OrderView.Outcome.NOT_CALLED;
import static me.mdabo.breakit.OrderView.Outcome.OK;
import static me.mdabo.breakit.OrderView.Outcome.TIMED_OUT;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import me.mdabo.breakit.OrderStore.Claim;
import me.mdabo.breakit.OrderView.Attempt;
import me.mdabo.breakit.OrderView.Outcome;
import me.mdabo.breakit.OrderView.Status;
import me.mdabo.breakit.OutsideSystem.Mode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The promises the demo makes, checked against a real Postgres. */
@SpringBootTest(properties = {
        "break-it.call-timeout=600ms", "break-it.slow-reply=900ms", "break-it.first-wait=20ms",
        "break-it.open-for=300ms", "break-it.lease=1s"})
@Import(TestDatabase.class)
class OrderTest {

    @Autowired OrderStore store;
    @Autowired OrderWorker worker;
    @Autowired JdbcClient db;

    final UUID visitor = UUID.randomUUID();

    @Test
    void anOrderGoesThroughEverySystemInTurn() throws Exception {
        var order = placeAndWork();

        assertThat(order.status()).isEqualTo(Status.DONE);
        assertThat(order.attempts()).extracting(Attempt::system).containsExactly(OutsideSystem.values());
        assertThat(order.attempts()).extracting(Attempt::outcome).containsOnly(OK);
    }

    @Test
    void theSameRequestSentManyTimesAtOnceMakesOneOrder() throws Exception {
        var ids = atOnce(20, () -> store.place(visitor, "same-key"));

        assertThat(ids).extracting(OrderStore.Placed::orderId).containsOnly(ids.getFirst().orderId());
        assertThat(ids).filteredOn(OrderStore.Placed::isNew).hasSize(1);
        assertThat(store.placedInLastHour(visitor)).isEqualTo(1);
    }

    @Test
    void aSlowCardSystemChargesOnceEvenThoughItsFirstAnswerIsLost() throws Exception {
        store.setSwitch(visitor, OutsideSystem.CARD, Mode.SLOW);

        var order = placeAndWork();

        assertThat(order.status()).isEqualTo(Status.DONE);
        assertThat(outcomes(order, OutsideSystem.CARD)).containsExactly(TIMED_OUT, ALREADY_DONE);
        assertThat(charges(order.id())).isEqualTo(1);
    }

    @Test
    void aSystemThatStaysDownParksTheOrderAndFixingItFinishesTheOrder() throws Exception {
        store.setSwitch(visitor, OutsideSystem.DELIVERY, Mode.DOWN);
        var parked = placeAndWork();

        assertThat(parked.status()).isEqualTo(Status.PARKED);
        assertThat(outcomes(parked, OutsideSystem.DELIVERY)).containsExactly(DOWN, DOWN, DOWN, DOWN);

        store.setSwitch(visitor, OutsideSystem.DELIVERY, Mode.WORKING);
        store.resume(visitor, parked.id());
        var finished = work(parked.id());

        assertThat(finished.status()).isEqualTo(Status.DONE);
        assertThat(outcomes(finished, OutsideSystem.DELIVERY)).containsExactly(DOWN, DOWN, DOWN, DOWN, OK);
        assertThat(charges(finished.id())).isEqualTo(1);
    }

    @Test
    void whenStillBrokenAResumedOrderGetsOneTrialCallAndParksAgain() throws Exception {
        store.setSwitch(visitor, OutsideSystem.STOCK, Mode.DOWN);
        var parked = placeAndWork();
        store.resume(visitor, parked.id());

        var again = work(parked.id());

        assertThat(again.status()).isEqualTo(Status.PARKED);
        assertThat(outcomes(again, OutsideSystem.STOCK)).hasSize(5);
    }

    @Test
    void aNewOrderDoesNotCallASystemThatJustKeptFailing() throws Exception {
        store.setSwitch(visitor, OutsideSystem.STOCK, Mode.DOWN);
        placeAndWork();

        var next = placeAndWork();

        assertThat(next.status()).isEqualTo(Status.PARKED);
        assertThat(outcomes(next, OutsideSystem.STOCK)).containsExactly(NOT_CALLED);
    }

    @Test
    void onlyOneWorkerGetsAStep() throws Exception {
        var id = store.place(visitor, "k").orderId();

        var claims = atOnce(20, () -> store.claimNextStep(id)).stream().flatMap(java.util.Optional::stream).toList();

        assertThat(claims).containsExactly(new Claim(id, 0, OutsideSystem.STOCK, 1));
    }

    @Test
    void aStepIsHandedOnWhenItsWorkerDiesAndTheLateWorkerChangesNothing() throws Exception {
        var id = store.place(visitor, "k").orderId();
        var dead = store.claimNextStep(id).orElseThrow();
        assertThat(store.claimNextStep(id)).isEmpty();
        Thread.sleep(1100);

        var second = store.claimNextStep(id).orElseThrow();
        store.settle(visitor, dead, Outcome.OK);

        assertThat(second.attempt()).isEqualTo(2);
        assertThat(store.find(visitor, id).orElseThrow().attempts()).isEmpty();
    }

    @Test
    void manyWorkersOnOneOrderStillChargeOnce() throws Exception {
        store.setSwitch(visitor, OutsideSystem.CARD, Mode.SLOW);
        var id = store.place(visitor, "k").orderId();

        atOnce(8, () -> work(id));

        assertThat(store.find(visitor, id).orElseThrow().status()).isEqualTo(Status.DONE);
        assertThat(charges(id)).isEqualTo(1);
        assertThat(store.totals().chargedTwice()).isZero();
    }

    @Test
    void visitorsCannotSeeEachOthersOrders() {
        var id = store.place(visitor, "k").orderId();

        assertThat(store.find(UUID.randomUUID(), id)).isEmpty();
    }

    private OrderView placeAndWork() throws InterruptedException {
        return work(store.place(visitor, UUID.randomUUID().toString()).orderId());
    }

    /** Does what an open page does: keeps going until the order is finished or parked. */
    private OrderView work(UUID id) throws InterruptedException {
        var end = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(end)) {
            var claim = store.claimNextStep(id);
            if (claim.isPresent()) {
                worker.attempt(visitor, claim.get());
            } else if (store.find(visitor, id).orElseThrow().status() != Status.RUNNING) {
                return store.find(visitor, id).orElseThrow();
            } else {
                Thread.sleep(10);
            }
        }
        throw new AssertionError("The order never settled");
    }

    private static List<Outcome> outcomes(OrderView order, OutsideSystem system) {
        return order.attempts().stream().filter(a -> a.system() == system).map(Attempt::outcome).toList();
    }

    private long charges(UUID orderId) {
        return db.sql("select count(*) from system_records where system = 'CARD' and order_id = ?")
                .param(orderId).query(Long.class).single();
    }

    private static <T> List<T> atOnce(int times, Callable<T> task) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = IntStream.range(0, times).mapToObj(i -> task).collect(Collectors.toList());
            var results = new java.util.ArrayList<T>();
            for (var future : pool.invokeAll(tasks)) {
                results.add(future.get());
            }
            return results;
        }
    }
}
