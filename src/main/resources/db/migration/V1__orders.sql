create table orders (
    id              uuid primary key,
    visitor         uuid not null,
    idempotency_key text not null,
    status          text not null default 'RUNNING' check (status in ('RUNNING', 'PARKED', 'DONE')),
    created_at      timestamptz not null default now(),
    -- Sending the same request twice gives the same order, whatever the timing.
    unique (visitor, idempotency_key)
);
create index orders_created_at on orders (created_at);

create table order_steps (
    order_id        uuid not null references orders on delete cascade,
    position        int  not null,
    system          text not null,
    status          text not null default 'WAITING' check (status in ('WAITING', 'DONE')),
    attempts        int  not null default 0,
    next_attempt_at timestamptz not null default now(),
    leased_until    timestamptz,
    primary key (order_id, position)
);

create table attempts (
    id        bigint generated always as identity primary key,
    order_id  uuid not null references orders on delete cascade,
    system    text not null,
    attempt   int  not null,
    outcome   text not null check (outcome in ('OK', 'ALREADY_DONE', 'TIMED_OUT', 'DOWN', 'NOT_CALLED')),
    at        timestamptz not null default now()
);
create index attempts_order on attempts (order_id, id);

-- Each visitor breaks their own copy of the systems, so nobody gets in anyone's way.
create table switches (
    visitor uuid not null,
    system  text not null,
    mode    text not null check (mode in ('WORKING', 'SLOW', 'DOWN')),
    primary key (visitor, system)
);

-- Failures in a row, per visitor and system. This is the circuit breaker's memory.
-- It is stored here because the app keeps nothing between requests.
create table breakers (
    visitor    uuid not null,
    system     text not null,
    failures   int  not null default 0,
    open_until timestamptz,
    primary key (visitor, system)
);

-- What the pretend systems did, as they would record it on their side.
-- A request key they have seen before is not carried out again.
create table system_records (
    system      text not null,
    request_key text not null,
    order_id    uuid not null,
    at          timestamptz not null default now(),
    primary key (system, request_key)
);
create index system_records_order on system_records (order_id);
