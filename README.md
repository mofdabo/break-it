# Break It

Place a pretend order, break the systems it depends on, and watch it still finish.

Built with Java 25, Spring Boot and Postgres.

## Run it

You need Java 25 and Docker.

```bash
./mvnw spring-boot:test-run
```

Then open [localhost:8080](http://localhost:8080) to try each call. The database is made for you and thrown away afterwards.

## Test it

```bash
./mvnw verify
```

## Where to look

| File | What it does |
|---|---|
| `OrderWorker` | Calls a system, and gives up waiting if it's too slow |
| `OrderStore` | Saves each step, and decides when to try again or park the order |
| `V2__claim_next_step.sql` | Gives each step to one worker at a time |
| `OrderStream` | Sends live updates to the page |
| `OrderTest` | Checks the promises, like never charging twice |
