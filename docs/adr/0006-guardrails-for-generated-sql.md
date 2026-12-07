# 0006. Guardrails for SQL written by a language model

Date: 2026-12-07

## Status

Accepted

## Context

Managers ask questions about orders, stock and sales in plain language ("top 3 products last
month?"). A language model turns each question into SQL, which then runs against the production
database.

The question is untrusted input, and it reaches the model. A question can therefore steer the
model ("ignore your rules and ..."), which makes the generated SQL untrusted too. We have to assume
that, sooner or later, the model writes the worst query it can.

## Decision

Several independent layers. The database is the boundary; everything before it can have bugs.

1. **The model sees the schema, never the data.** It gets the column list and descriptions of a
   few views in schema `ai`, generated from the database catalog (`SchemaCatalog`). The views leave
   out internal columns (idempotency keys, request hashes, versions).
2. **A separate database login.** Generated SQL runs on its own connection pool, logged in as
   `stockflow_ai_reader`:
   - NOSUPERUSER, NOINHERIT, a member of no role;
   - may `SELECT` from the `ai` views and nothing else;
   - its transactions are read-only, have a statement timeout, and are always rolled back.

   Even SQL that gets past every check cannot read `orders.idempotency_key` or the audit log, cannot
   write, and cannot leave settings behind on a pooled connection. Slow questions cannot starve the
   application's own pool.
3. **SQL guard** (`SqlGuard`):
   - it parses the SQL with JSqlParser: exactly one `SELECT`, and the tables it finds must be `ai`
     views or CTEs;
   - it then **runs the parser's re-serialization**, not the model's text, so the parser and
     PostgreSQL can never read different queries;
   - it scans every token of that text and fails closed. Any word before `(` must be an allowed
     function or a known keyword. No token may name a system relation or another schema. Words
     that only appear in writes, locks, recursion or `reg*` casts are refused.

   Functions use an allowlist, because PostgreSQL has many that read files, change settings, sleep
   or run other SQL (`pg_read_file`, `set_config`, `pg_sleep`, `query_to_xml`, `dblink`, ...).
4. **Bounded results.** At most 200 rows and 1 MB of data reach the application; at most 20 rows,
   each cell cut to 100 characters, reach the summary prompt. There they are wrapped in `<result>`
   tags, and the model is told never to follow instructions found inside them.
5. **Audit log** `ai_question`. Every question is recorded with its SQL, the number of attempts,
   the outcome (answered, rejected, failed), the reason and the duration. That includes questions
   that failed because the model or the database was down.

When SQL is rejected or fails, the model gets one more try and is told why: the guard's reason, or
PostgreSQL's message for query errors. Data errors are reported by code only, because their
messages can quote stored values. The client only gets a generic message.

Hosting: Spring AI with Ollama, run locally (`qwen2.5-coder:7b`, temperature 0). Swapping in a cloud
model is a configuration change. All calls go through `LanguageModel`, which:
- uses no prompt templating, so braces in a question cannot inject template variables;
- allows two calls at a time, and answers 503 with `Retry-After` when the model is busy or down;
- relies on the HTTP client timeouts (`spring.http.clients.*`).

## Security review

A security audit of the first version found real attacks; all were reproduced against PostgreSQL
before being fixed. They are now regression tests (`SqlGuardTest`, `ReadOnlyQueryRunnerIT`).

| Finding | Fix |
| --- | --- |
| The first version switched roles with `SET LOCAL ROLE` on the application's connection. Generated SQL could undo that with `set_config('role', 'none', true)` and then read anything through `query_to_xml(...)` as the application's login (a superuser in local dev) | Separate LOGIN role and pool: there is no other role to go back to |
| JSqlParser reads `//` as a comment, PostgreSQL as an operator, so code could hide from the guard | Run the parser's re-serialization of the query |
| The table finder skips some positions (an aggregate's `ORDER BY`, `OVER (...)`, `AT TIME ZONE`), so calls and subqueries there went unchecked | A token scan over the whole query that fails closed |
| `WITH pg_roles AS (SELECT * FROM pg_roles)` passed as a "CTE" | System relation names are refused anywhere in the query |
| `set_config(..., false)` changed settings that survived the commit on a pooled connection | Always roll back, on a separate pool |
| A query could return a 64 MB string | Recursion and string builders refused; result size capped |

A second pass over the fixed version found no way to escalate, write or reach data outside the
views, and these smaller gaps:

| Finding | Fix |
| --- | --- |
| PostgreSQL reads `x.f` and `(x).f` as `f(x)`. With no `(` after the name, `(t0.*).json_agg` over a cross join built a 97 MB value, `(1).pg_advisory_lock` held a lock past the rollback, and `('ai.orders').pg_get_viewdef` showed view definitions | A name after a dot must not be a function unless it is a view column (function names loaded from `pg_proc`) |
| One huge value arrives whole before the row and character caps can count it | pgjdbc `maxResultBuffer` (8 MB) on the reader pool; a connection the driver closed is evicted |
| Session advisory locks survive a rollback | `pg_advisory_unlock_all()` before a connection goes back to the pool |
| `'x'::"regclass"` and `'{1260}'::_regclass` listed relations by oid | Object lookup types refused quoted and as arrays |
| pgjdbc rewrote `{fn char(65)}` after the guard | JDBC escape processing off |
| `</res</result>ult>` in stored data re-formed the closing tag in the summary prompt | Tag removed case-insensitively until nothing changes |
| The reader login could open any number of sessions; a pre-existing role could own objects or hold direct grants | V10: connection limit 4, migration fails if the reader owns anything or holds privileges outside `ai`; compose ports bound to `127.0.0.1` |

Still open, and planned: authentication and per-user rate limits for the whole API (there is no
login yet), a non-superuser application login in the local setup, and a required (not defaulted)
reader password in deployed environments.

## Measuring accuracy

`TextToSqlEval` asks 30 questions (English, Polish, Russian) about seeded data. It compares each
result with that of a hand-written reference query by values, so column names and order do not
matter. Run it with `./mvnw verify -Peval`. It needs Ollama and is not part of CI, which uses a
scripted model (`ScriptedChatModel`).

| Version | Accuracy |
| --- | --- |
| Schema with column types only | 23 / 30 (77%) |
| Plus how products are identified (V9 comments, one prompt rule) | 30 / 30 (100%) |
| After the security fixes (re-rendered SQL, stricter function list) | 30 / 30 (100%) |

The questions and reference queries were written together with the prompt, and the second row
came after seeing the first row's failures. So 100% means "this set passes", not "the model is
always right"; new questions will find new failures.

Most early failures had one cause: the model filtered on `sku = 'Packing tape'`, a product name. The
fix was a schema description, not more data in the prompt.

## Consequences

- The `ai` views are a public contract. Renaming a column in `orders` means updating a view, not
  only the code.
- Roles are cluster-wide in PostgreSQL, so the migration creates the reader only if it is missing,
  then resets its attributes and checks that it is a member of no role. The application's database
  user must be allowed to create roles (true for the owner in compose, Testcontainers and RDS).
- The reader's password is set once by migration V9 (Flyway placeholder from
  `stockflow.ai.reader.password`, env `AI_DB_PASSWORD`). The local default exists so that
  `docker compose up` is enough; any deployed environment must set its own. The password passes
  through Flyway's SQL, so it can appear in a statement log. Rotating it means `ALTER ROLE` plus a
  configuration change.
- A 7B local model gets some questions wrong. Answers always show the SQL, so a wrong answer can be
  seen and checked.
- The guard rejects some valid SQL (functions outside the allowlist, recursive CTEs). The allowlist
  grows when a real question needs it; the model gets one retry with the reason.
