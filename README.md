# oracle-query-dsl

A small, type-safe query builder for Oracle on Kotlin and JDBI. It is a folder to copy, not a library to depend on.

| Copy | To | Needed? |
|---|---|---|
| `app/src/main/kotlin/persistence/query/dsl/` | `src/main/kotlin/persistence/query/dsl/` | yes, this is the whole framework |
| `app/src/test/kotlin/persistence/query/dsl/` | the same path under `src/test/kotlin/` | optional: its tests, no database needed |
| `app/src/test/kotlin/architecture/ArchitectureRules.kt` | any test folder | optional: ArchUnit rules |
| `app/src/main/kotlin/persistence/sql/` | `src/main/kotlin/persistence/sql/` | v2, optional: typed `SELECT`/`INSERT`/`UPDATE`/`DELETE` on data classes; also needs `jdbi3-kotlin` and `kotlin-reflect`, and `installSqlDsl()` on the `Jdbi` |
| `app/src/main/kotlin/money/` | `src/main/kotlin/money/` | with v2: `Money`, a domain type with no dependencies |
| `app/src/test/kotlin/persistence/sql/` | the same path under `src/test/kotlin/` | optional: v2's tests (golden SQL, and Oracle 23) |
| `detekt-rules/` and the `oracle-query` block of `config/detekt/detekt.yml` | a Maven module | optional: detekt rules; `app/pom.xml` shows how to run them |

How to use it: [the README in the folder](app/src/main/kotlin/persistence/query/dsl/README.md); for v2,
[its README](app/src/main/kotlin/persistence/sql/README.md) and [the proposal](docs/proposal-api-v2.md).
Why it is built this way: [RATIONALE.md](RATIONALE.md).

## Build

`./mvnw verify` runs everything. The tests need an Oracle: Testcontainers starts one when Docker runs, or set
`ORACLE_JDBC_URL`, `ORACLE_USER` and `ORACLE_PASSWORD` to use a database that is already there. The tests drop and
create their own tables (`orders`, `customers`, `order_items`, `dsl_*`, `sql_*`), so give them an empty schema.
