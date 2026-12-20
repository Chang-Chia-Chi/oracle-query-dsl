# oracle-query-dsl

A small, type-safe query builder for Oracle on Kotlin and JDBI. It is a folder to copy, not a library to depend on.

| Copy | To | Needed? |
|---|---|---|
| `app/src/main/kotlin/persistence/query/dsl/` | `src/main/kotlin/persistence/query/dsl/` | yes, this is the whole framework |
| `app/src/test/kotlin/persistence/query/dsl/` | the same path under `src/test/kotlin/` | optional: its tests, no database needed |
| `app/src/test/kotlin/architecture/ArchitectureRules.kt` | any test folder | optional: ArchUnit rules |
| `detekt-rules/` and the `oracle-query` block of `config/detekt/detekt.yml` | a Maven module | optional: detekt rules; `app/pom.xml` shows how to run them |

How to use it: [the README in the folder](app/src/main/kotlin/persistence/query/dsl/README.md).
Why it is built this way: [RATIONALE.md](RATIONALE.md).

## Build

`./mvnw verify` runs everything. The tests need an Oracle: Testcontainers starts one when Docker runs, or set
`ORACLE_JDBC_URL`, `ORACLE_USER` and `ORACLE_PASSWORD` to use a database that is already there. The tests drop and
create their own tables (`orders`, `customers`, `order_items`, `dsl_*`), so give them an empty schema.
