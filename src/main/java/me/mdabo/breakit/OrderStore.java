package me.mdabo.breakit;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import me.mdabo.breakit.OrderView.Attempt;
import me.mdabo.breakit.OrderView.Outcome;
import me.mdabo.breakit.OrderView.Status;
import me.mdabo.breakit.OrderView.Step;
import me.mdabo.breakit.OrderView.StepStatus;
import me.mdabo.breakit.OutsideSystem.Mode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Everything the app remembers. It keeps nothing in memory, so it can stop at any moment. */
@Repository
public class OrderStore {

    public record Placed(UUID orderId, boolean isNew) {}

    /** One worker's right to make one attempt at one step. */
    public record Claim(UUID orderId, int position, OutsideSystem system, int attempt) {}

    public record Totals(long placed, long finished, long unfinished, long chargedTwice) {}

    private final JdbcClient db;
    private final Settings settings;

    OrderStore(JdbcClient db, Settings settings) {
        this.db = db;
        this.settings = settings;
    }

    /** Saves an order and its steps, or finds the one this key already made. */
    @Transactional
    public Placed place(UUID visitor, String key) {
        var id = UUID.randomUUID();
        int inserted = db.sql("""
                insert into orders (id, visitor, idempotency_key) values (?, ?, ?)
                on conflict (visitor, idempotency_key) do nothing""")
                .params(id, visitor, key).update();
        if (inserted == 0) {
            return new Placed(findByKey(visitor, key).orElseThrow(), false);
        }
        for (var system : OutsideSystem.values()) {
            db.sql("insert into order_steps (order_id, position, system) values (?, ?, ?)")
                    .params(id, system.ordinal(), system.name()).update();
        }
        return new Placed(id, true);
    }

    public Optional<UUID> findByKey(UUID visitor, String key) {
        return db.sql("select id from orders where visitor = ? and idempotency_key = ?")
                .params(visitor, key).query(UUID.class).optional();
    }

    public Optional<UUID> latestOrder(UUID visitor) {
        return db.sql("select id from orders where visitor = ? order by created_at desc limit 1")
                .param(visitor).query(UUID.class).optional();
    }

    public long placedInLastHour(UUID visitor) {
        return db.sql("select count(*) from orders where visitor = ? and created_at > now() - interval '1 hour'")
                .param(visitor).query(Long.class).single();
    }

    public long placedInLastHour() {
        return db.sql("select count(*) from orders where created_at > now() - interval '1 hour'")
                .query(Long.class).single();
    }

    public Optional<OrderView> find(UUID visitor, UUID orderId) {
        var status = db.sql("select status from orders where id = ? and visitor = ?")
                .params(orderId, visitor).query(String.class).optional();
        if (status.isEmpty()) {
            return Optional.empty();
        }
        List<Step> steps = db.sql("""
                select system, attempts, next_attempt_at,
                       case when status = 'DONE' then 'DONE'
                            when leased_until > clock_timestamp() then 'CALLING'
                            else 'WAITING' end as shown_status
                  from order_steps where order_id = ? order by position""")
                .param(orderId)
                .query((rs, n) -> new Step(
                        OutsideSystem.valueOf(rs.getString("system")),
                        StepStatus.valueOf(rs.getString("shown_status")),
                        rs.getInt("attempts"),
                        rs.getTimestamp("next_attempt_at").toInstant()))
                .list();
        List<Attempt> attempts = db.sql("""
                select id, system, attempt, outcome, at from (
                    select * from attempts where order_id = ? order by id desc limit 50
                ) latest order by id""")
                .param(orderId)
                .query((rs, n) -> new Attempt(
                        rs.getLong("id"),
                        OutsideSystem.valueOf(rs.getString("system")),
                        rs.getInt("attempt"),
                        Outcome.valueOf(rs.getString("outcome")),
                        rs.getTimestamp("at").toInstant()))
                .list();
        return Optional.of(new OrderView(orderId, Status.valueOf(status.get()), steps, attempts));
    }

    /** Picks a parked order up again, once its system has been left alone for long enough. */
    @Transactional
    public void resume(UUID visitor, UUID orderId) {
        int resumed = db.sql("update orders set status = 'RUNNING' where id = ? and visitor = ? and status = 'PARKED'")
                .params(orderId, visitor).update();
        if (resumed == 0) {
            return;
        }
        db.sql("""
                update order_steps s
                   set next_attempt_at = greatest(clock_timestamp(), coalesce(
                       (select b.open_until from breakers b where b.visitor = ? and b.system = s.system),
                       clock_timestamp()))
                 where s.order_id = ? and s.status = 'WAITING'""")
                .params(visitor, orderId).update();
    }

    public Optional<Claim> claimNextStep(UUID orderId) {
        return db.sql("select * from claim_next_step(?, make_interval(secs => ?))")
                .params(orderId, seconds(settings.lease()))
                .query((rs, n) -> new Claim(orderId, rs.getInt("claimed_position"),
                        OutsideSystem.valueOf(rs.getString("claimed_system")), rs.getInt("claimed_attempt")))
                .optional();
    }

    public boolean breakerIsOpen(UUID visitor, OutsideSystem system) {
        return db.sql("""
                select exists (select 1 from breakers
                                where visitor = ? and system = ? and open_until > clock_timestamp())""")
                .params(visitor, system.name()).query(Boolean.class).single();
    }

    /**
     * Records how an attempt went and decides what happens next. A worker whose claim ran out and
     * was given to someone else changes nothing, because the attempt number has moved on.
     */
    @Transactional
    public void settle(UUID visitor, Claim claim, Outcome outcome) {
        int mine = db.sql("""
                update order_steps set leased_until = null, status = ?
                 where order_id = ? and position = ? and attempts = ? and status = 'WAITING'""")
                .params(outcome.succeeded() ? "DONE" : "WAITING",
                        claim.orderId(), claim.position(), claim.attempt()).update();
        if (mine == 0) {
            return;
        }
        db.sql("insert into attempts (order_id, system, attempt, outcome, at) values (?, ?, ?, ?, clock_timestamp())")
                .params(claim.orderId(), claim.system().name(), claim.attempt(), outcome.name()).update();

        if (outcome.succeeded()) {
            db.sql("update breakers set failures = 0, open_until = null where visitor = ? and system = ?")
                    .params(visitor, claim.system().name()).update();
            db.sql("""
                    update orders set status = 'DONE' where id = ?
                       and not exists (select 1 from order_steps where order_id = ? and status <> 'DONE')""")
                    .params(claim.orderId(), claim.orderId()).update();
        } else if (outcome == Outcome.NOT_CALLED) {
            park(claim.orderId());
        } else {
            int failures = countFailure(visitor, claim.system());
            if (failures >= settings.failuresToOpen()) {
                db.sql("""
                        update breakers set open_until = clock_timestamp() + make_interval(secs => ?)
                         where visitor = ? and system = ?""")
                        .params(seconds(settings.openFor()), visitor, claim.system().name()).update();
                park(claim.orderId());
            } else {
                db.sql("""
                        update order_steps set next_attempt_at = clock_timestamp() + make_interval(secs => ?)
                         where order_id = ? and position = ?""")
                        .params(seconds(settings.waitAfter(failures)), claim.orderId(), claim.position()).update();
            }
        }
    }

    private int countFailure(UUID visitor, OutsideSystem system) {
        return db.sql("""
                insert into breakers (visitor, system, failures) values (?, ?, 1)
                on conflict (visitor, system) do update set failures = breakers.failures + 1
                returning failures""")
                .params(visitor, system.name()).query(Integer.class).single();
    }

    private void park(UUID orderId) {
        db.sql("update orders set status = 'PARKED' where id = ?").param(orderId).update();
    }

    public Map<OutsideSystem, Mode> switches(UUID visitor) {
        var modes = new EnumMap<OutsideSystem, Mode>(OutsideSystem.class);
        for (var system : OutsideSystem.values()) {
            modes.put(system, Mode.WORKING);
        }
        db.sql("select system, mode from switches where visitor = ?").param(visitor)
                .query(rs -> {
                    modes.put(OutsideSystem.valueOf(rs.getString("system")), Mode.valueOf(rs.getString("mode")));
                });
        return modes;
    }

    public void setSwitch(UUID visitor, OutsideSystem system, Mode mode) {
        db.sql("""
                insert into switches (visitor, system, mode) values (?, ?, ?)
                on conflict (visitor, system) do update set mode = excluded.mode""")
                .params(visitor, system.name(), mode.name()).update();
    }

    /** Counted from what happened, not from what should have: the last number reads the card system's own records. */
    public Totals totals() {
        return db.sql("""
                select count(*) as placed,
                       count(*) filter (where status = 'DONE') as finished,
                       count(*) filter (where status <> 'DONE') as unfinished,
                       (select count(*) from (select 1 from system_records where system = 'CARD'
                                               group by order_id having count(*) > 1) twice) as charged_twice
                  from orders""").query(Totals.class).single();
    }

    private static double seconds(Duration duration) {
        return duration.toMillis() / 1000.0;
    }
}
