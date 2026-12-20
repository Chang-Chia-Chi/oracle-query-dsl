# Rationale

## Rejected alternatives
- **Columns as constants on the table, used as `o[Orders.ID]`**: the spec's `Column<T>` has no table type, so another table's column would compile. Columns are members of a `TableAlias` subclass instead.
- **`join(alias, joinSql)` with a whole `JOIN ...` string**: its text can name another alias than its key. `join(table, on)` renders the head itself. The stored `joinSql` and the dedupe and conflict rules are as specified.
- **Conditional-join helpers**: a Kotlin `if` around `join` drops no `AND`, so it needs none.
- **`ESCAPE` as a bind, or another escape character**: the spec fixes `ESCAPE '\'`.
- **detekt with type resolution**: detekt-cli here runs on syntax. The rules follow names only within one file.
- **Mockito**: the golden tests use a JDK proxy, so they can be copied without it.

## Conflicts with Oracle or JDBI, found by running them
- **`ESCAPE '\'` breaks JDBI.** Its lexers read `\'` as an escaped quote and lose every parameter up to the next quote, so two `LIKE`s fail with ORA-17090. `toSql()` stays as specified. `bindTo` wraps the statement's template engine and closes the literal with a comment, `/*'*/`.
- **JDBI reports unused bindings only when the SQL has no parameter at all.** Binding the limit to an unfiltered count would fail, hence the separate `countParams`.
- **Two DSL objects on one statement would overwrite each other's `:__qb_0`.** The second `bindTo` throws.
- **This Oracle accepts more than 1,000 `IN` items.** Older ones do not, so `chunkSize` is capped at 1,000.

## Where the spec is silent
- `""` is rejected wherever a value is bound, not only in `eq` and `ne`: `NOT IN ('a', '')` matches no row at all.
- A repeated `eq` throws even if one value is `null`, so the mistake shows with any data.
- Raw predicates are wrapped in parentheses, so an `OR` in one cannot widen the query.
- Aliases are compared without case, as Oracle does, and the `FROM` alias counts as taken.
- Clauses are separated by line breaks, so a `--` comment in a join cannot hide the `WHERE`.
- `orderBy` takes only enums, checked by the compiler. `limit` must be positive. `toCountSql` refuses `DISTINCT`.
- A join that binds a value is "identical" only if it reuses the same placeholder.

## Beyond the spec
- The transaction rule also covers `Handle`, the interpolation rule also covers JDBI's other SQL entry points, and the `IS NULL OR` rule also finds the reversed order.
- New test dependency: `kotlin-compiler-embeddable`. `CompilationTest` proves that wrong columns, types and sorts do not compile, and that the folder and its README examples compile against JDBI alone.

## Size
228 lines, counted as every line in the folder's `.kt` files that is neither blank nor a comment. A test fails at 400.

## Not verified
- The Testcontainers path of `OracleDb`: every run used the shared Oracle.
- Oracle before this 23.26 release.
- Execution plans under real data volumes.
- Very long lists. An early probe that tried a list of 65,601 literals and then 60,000 binds did not finish within two minutes. I did not find out which of the two hung; 5,000 binds are fine.
