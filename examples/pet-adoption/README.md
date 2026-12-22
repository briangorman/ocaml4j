# Pet adoption website

A small web application on ocaml4j: an HTTP server on **Netty** whose request handling is all
OCaml (routing, validation, JSON), data in **PostgreSQL** through JDBC, and JSON with **yojson**
from opam. A static HTML+JS page served by the same server lists pets and sends adoption
applications.

What it shows:

- Subclassing a Java class in OCaml: the Netty handler is a `SimpleChannelInboundHandler`
  created with the generated `extend_Class` ([lib/web/server.ml](lib/web/server.ml)). It runs
  on a Netty `DefaultEventExecutorGroup`, so blocking JDBC calls stay off the I/O threads.
- JDBC with typed bindings and a [HikariCP](https://github.com/brettwooldridge/HikariCP)
  connection pool, configured and used entirely from OCaml (`HikariConfig`, `HikariDataSource`;
  [lib/web/db.ml](lib/web/db.ml)): borrowing is `getConnection`, giving back is `close`, and every
  borrow is validated, so connections the database dropped are replaced without failed
  requests. Approving an application
  is a transaction with row locks: two approvals for the same pet at the same time cannot both
  succeed.
- A pure OCaml core ([lib/core](lib/core)): the model, JSON codecs, input validation and the
  router, written against a `store` record of functions. The unit tests run it against an
  in-memory store, with no database and no server.
- The front page ([static/index.html](static/index.html)) is embedded in the bytecode by a dune
  rule, so the uberjar is a single file.
- Java exceptions (an `SQLException` when the database is down, for instance) surface as OCaml
  exceptions; the router turns any exception from a handler into a logged
  `500 {"error":"internal error"}`.

## API

| Method and path | |
|---|---|
| `GET /` | the front page |
| `GET /api/pets?species=cat&status=available` | list pets; both filters optional, `status` is `available` or `adopted` |
| `GET /api/pets/:id` | one pet, 404 if missing |
| `POST /api/pets` | create a pet: `{"name", "species", "breed"?, "age", "description"?}`, 201 |
| `POST /api/pets/:id/applications` | apply: `{"applicant_name", "email", "message"?}`, 201; 409 if the pet is adopted |
| `GET /api/pets/:id/applications` | the pet's applications |
| `POST /api/applications/:id/approve` | approve: the pet becomes adopted and its other pending applications are rejected, in one transaction; 409 if not pending |
| `GET /api/health` | `{"status":"ok"}` |

Invalid input gets a 400 that lists every problem:

```json
{"error":"validation failed","details":[{"field":"email","message":"is not a valid email address"}]}
```

## Configuration

| Variable | Default |
|---|---|
| `DB_URL` | `jdbc:postgresql://127.0.0.1:5432/postgres` |
| `DB_USER` | `postgres` |
| `DB_PASSWORD` | (empty) |
| `DB_POOL_SIZE` | `8` |
| `PORT` | `8080` |

On startup the server creates the tables `pet` and `adoption_application` if they are missing
and seeds five pets into an empty database.

## Build, run, test

From the repository root, after `source env.sh`:

```sh
cd examples/pet-adoption
podman run -d --rm --name ocamlj-petsite-pg -e POSTGRES_PASSWORD=petsite \
  -p 127.0.0.1:55433:5432 docker.io/library/postgres:16-alpine
export DB_URL=jdbc:postgresql://127.0.0.1:55433/postgres DB_USER=postgres DB_PASSWORD=petsite
../../scripts/capped.sh -m 4G ../../bin/ocamlj run     # http://localhost:8080/
```

Tests:

```sh
../../scripts/capped.sh -m 6G ../../bin/ocamlj test   # unit tests: validation, codecs, router (no database)
./e2e.sh                                              # end to end, see below
```

`e2e.sh` builds the project and the uberjar, starts PostgreSQL in podman (container
`ocamlj-petsite-pg` on port 55433, override with `PG_PORT`), runs the server with `ocamlj run`
(port 58433, `APP_PORT`), exercises the API with curl (validation errors, filters, a race of two
approvals for one pet, a burst of parallel requests), checks the database with psql, then runs
the uberjar with `java -jar` against the same database. It stops the servers and the container
on exit.

The uberjar runs on any Java 25 JRE:

```sh
../../bin/ocamlj uberjar
PORT=8080 java -jar target/pet-adoption-0.1.0-standalone.jar
```

On a JRE without the Graal compiler (e.g. `eclipse-temurin:25-jre`) Truffle prints a warning and
runs interpreted: fine for this application, but slower.

## Limitations

- No authentication: anyone can create pets and approve applications.
- Email validation is deliberately simple (`local@domain.tld`, no spaces).
- The pool has a fixed size (`DB_POOL_SIZE`); a request waits at most 10 s for a connection and
  then gets a 500.
