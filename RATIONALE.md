# Rationale

The result of three independent builds of one spec, judged by me and by a separate reviewer, then merged.

## Where each part comes from
- **Base: candidate 1** (Claude Opus 5.5). Smallest core, widest range of Kotlin and JDBI versions, join text kept as written, strictest tests. Both judges picked it.
- **Candidate 2** (Claude Opus 5.5): a filter on a table that is not joined throws; `bind(column, value)`; LIKE goes through the column's serializer; detekt refuses unknown functions as SQL; the test that the query counter sees an N+1.
- **Candidate 3** (Gemini): `ESCAPE CHR(92)`, and checking the SQL after JDBI has parsed it.
- **New in the merge**: `\'` in raw SQL is refused; detekt reports `'$it'` in `ifNotNull`, which all three missed; every small filter is checked on Oracle.

## Departures from the spec
- **`ESCAPE CHR(92)` instead of `ESCAPE '\'`.** JDBI reads `\'` as an escaped quote, so a query with two LIKE filters lost its parameters. `CHR(92)` is the same character. Oracle 23 folds it to `ESCAPE '\'` and still uses the index: same plan for both forms.
- **`join(table, on)` instead of a whole `joinSql` string**, so the alias and the text cannot disagree. Order, deduplication and conflict rules are as specified.

## Where the spec is silent
- `""` is rejected wherever a value is bound: `NOT IN ('a', '')` matches no row at all.
- A repeated `eq` throws even if one value is `null`, so the mistake shows with any data.
- Raw predicates are put in parentheses, so an `OR` in one cannot widen the query.
- Aliases are compared without case, as Oracle does. The `FROM` alias counts as taken.
- `limit` must be positive. `toCountSql` refuses `DISTINCT`. One statement takes one DSL object.

## Rejected
- `o[OrdersTable.id]` with typed tables (candidate 3): longer to write, and `object B : Table<A>` gets past the compiler.
- Rewriting the SQL in `bindTo` (candidates 1 and 2): what runs would differ from `toSql()`.
- Collapsing white space in joins before rendering (candidates 2 and 3): a `--` comment then swallows the rest of the condition.
- Lean, TLA+, mutation tools and random filters as verification. The small filters can all be tried instead.

## Known limits
- `BoundColumn` is a public data class, as specified, so `o.id.copy(alias = "c")` compiles.
- The detekt rules read syntax. SQL that arrives as a parameter or a constant from another file is not judged.
- Raw text in the projection, a sort or a raw predicate may name a table that is not joined; Oracle reports that.
- 1:N joins cannot be detected.

## Not verified
- Oracle before 23. Oracle 23 accepts more than 1,000 list items, so only the SQL text proves the chunking.
- Execution plans on real data volumes.
