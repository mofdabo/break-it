-- Hands out the next step of an order to exactly one worker.
--
-- Steps run in order, so only the first unfinished one can be claimed. The row lock
-- decides between workers that ask at the same moment, and "skip locked" lets the
-- others leave empty-handed instead of queueing. The lease covers a worker that dies
-- halfway: once it runs out, the step can be claimed again.
create function claim_next_step(p_order uuid, p_lease interval)
returns table (claimed_position int, claimed_system text, claimed_attempt int)
language plpgsql
as $$
declare
    v_position int;
begin
    select min(s.position) into v_position
      from order_steps s
      join orders o on o.id = s.order_id
     where s.order_id = p_order
       and s.status = 'WAITING'
       and o.status = 'RUNNING';

    if v_position is null then
        return;
    end if;

    perform 1
       from order_steps s
      where s.order_id = p_order
        and s.position = v_position
        and s.status = 'WAITING'
        and s.next_attempt_at <= clock_timestamp()
        and (s.leased_until is null or s.leased_until < clock_timestamp())
        for update skip locked;

    if not found then
        return;
    end if;

    return query
    update order_steps s
       set attempts = s.attempts + 1,
           leased_until = clock_timestamp() + p_lease
     where s.order_id = p_order
       and s.position = v_position
    returning s.position, s.system, s.attempts;
end;
$$;
