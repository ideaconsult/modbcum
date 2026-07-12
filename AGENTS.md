# AGENTS.md — modbcum

Guidance for AI agents and new contributors working on this repository.

## What this is

**modbcum** is a lightweight streaming JDBC access library (LGPL-3), extracted from the
AMBIT `ambit-db` module and consumed by AMBIT REST services. It deliberately avoids ORM
frameworks: queries are executed via processor/executor classes and results are streamed
to reporters. Long-running batch imports and large HTTP downloads are the primary
workloads — resource lifecycle correctness matters more here than in a typical CRUD app.

## Layout and build

The Maven parent POM is **not** at the repo root — it is in [modbcum/pom.xml](modbcum/pom.xml)
(`net.idea:modbcum`). Modules:

| Module | Content |
|---|---|
| `modbcum-i` | Interfaces: `IDBProcessor`, `IQueryRetrieval`, `ProcessorsChain`, batch statistics |
| `modbcum-e` | Exceptions (`AmbitException` and friends) |
| `modbcum-p` | Processors/executors: `AbstractDBProcessor`, `StatementExecutor`, `QueryExecutor`, `UpdateExecutor`, `DbReader`, batch processors |
| `modbcum-q` | Query objects and conditions (`AbstractQuery`, `EQCondition`, facets) |
| `modbcum-r` | Reporters: `QueryReporter` / `QueryAbstractReporter` (query → output stream) |
| `modbcum-c` | Connections: `DatasourceFactory`, c3p0 pool (`DataSourceC3P0`), config readers |

Build and test (Java 8 source/target; compiles and tests fine on JDK 11/17):

```
cd modbcum
mvn test                # JUnit 4; database-free, runs by default
mvn -DskipTests package
```

Unit tests use in-memory JDBC proxies and need no live database; they pin the resource
lifecycle rules below (see `AbstractDBProcessorTest`, `StatementLifecycleTest`,
`QueryAbstractReporterTest`, `MySQLSingleConnectionTest`). `mvn package`/`install` still
need the Java 8 toolchain — `maven-jar-plugin 2.6` throws "Index 1 out of bounds" on
JDK 11+, so cut releases with JDK 8 even though compile/test are fine on 11/17.
Artifacts deploy to the IdeaConsult Nexus (see `distributionManagement`); releases are
cut with the maven-release-plugin, so version bumps must update the parent POM **and**
the `<parent>` section of all six module POMs (or use `mvn versions:set`).

## Resource ownership rules (read before touching JDBC code)

These rules exist because past leaks came from breaking them:

- **Connections are owned by whoever created them.** Processors receive a `Connection`
  via `setConnection()`; the `closeConnection` flag on `AbstractDBProcessor` decides
  whether `close()` returns it to the pool. With c3p0, `Connection.close()` = check-in;
  a connection that is never closed is leaked from the pool.
- **`setConnection()` must stay tolerant — never make it throw.** Processors are
  long-lived and re-pointed at a fresh connection on every use (see downstream pattern
  below). When it replaces an owned connection it best-effort closes the previous one;
  if that close fails it is *logged and swallowed*, then the new connection is adopted.
  Turning that swallowed failure into a thrown exception aborts the whole re-point over a
  stale/broken *previous* connection even when the new one is valid — a real regression
  in the reuse paths. `AbstractDBProcessorTest.swallowsPreviousCloseFailureAndAdoptsReplacement`
  guards this; `close()` likewise clears the field in a `finally` so a failed close never
  strands the reference.
- **Every `PreparedStatement` needs exactly one owner.** `StatementExecutor` has a
  statement cache, but it is force-disabled since commit `eb9a9a6`
  (`setUseCache()` is hard-wired to `false`). Therefore: if code prepares a statement
  and does not hand it to the cache, it **must** close it in a `finally` block.
  Do not re-enable the cache without restoring cache-owned closing everywhere.
- **Failure paths must close what they created.** Callers only get to call
  `closeResults()` on success; executors close their own statements when `process()`
  throws (`closeResultsQuietly` in `QueryExecutor`).
- **Cleanup must survive broken output streams.** `QueryAbstractReporter.process()`
  writes headers/footers to (typically) an HTTP response stream. Clients abort
  downloads; a throwing write must never skip `batch.close()` / `close()` in the
  `finally` block.
- **MySQL streaming mode.** `QueryExecutor` sets `setFetchSize(Integer.MIN_VALUE)`
  (Connector/J row-streaming). The `ResultSet` must be fully consumed or closed before
  the same connection can run another query.

## Downstream use pattern (how RESTNet / AMBIT consume this)

modbcum is a library; the consumer (RESTNet, then AMBIT services) drives the lifecycle.
Understanding that pattern explains why the ownership rules above are shaped as they are.

- **Processors/executors are long-lived and reused, connections are per-request.** A
  consumer typically holds an executor or reporter as a field (e.g. RESTNet's `DBVerifier`
  and `DbEnroller` each keep one `QueryExecutor`), and on every request pulls a fresh
  pooled connection, calls `setConnection(c)`, `process(query)`, then releases with
  `setConnection(null)` (or `close()`). So the same processor instance sees many
  connections over its life — `setConnection` is a hot, routine re-point, not a one-shot.
- **Shared connections are marked `setCloseConnection(false)`.** When a connection is
  owned by the caller (or by a surrounding transaction) and is merely lent to a processor
  — including every processor in a `ProcessorsChain`/batch — the consumer sets
  `closeConnection = false` so the processor won't close something it doesn't own. This is
  the intended idiom for sharing one connection across processors.
- **The reporter path is request-scoped and stream-coupled.** A `QueryReporter` is created
  per request, given the connection, and its `process()` streams rows to an output (usually
  an HTTP response). Cleanup (`batch.close()`, `close()`) runs in a `finally` and must
  survive a broken output stream — the consumer may still be writing when the client
  aborts. Reporters own their connection by default (`closeConnection = true`), so
  `process()` returning it to the pool is the normal release point.
- **Consequence for changes here:** anything that makes `setConnection`, `close`, or the
  reporter `finally` block throw or skip cleanup fans out to every consumer call site
  (RESTNet has ~10). Keep them tolerant and best-effort.

## Known quirks

- `AbstractBatchProcessor.close()` with `closeConnection == false` propagates
  `setConnection(null)` to chain processors whose own `closeConnection` defaults to
  `true` — they may close the shared connection prematurely. Left as-is deliberately;
  downstream AMBIT behavior may depend on it.
- The MySQL driver is legacy `com.mysql.jdbc.Driver` (Connector/J 5.x). Do not propose
  dependency upgrades unless explicitly asked.
- Formatting is inconsistent across files (tabs vs. spaces, varying indent width).
  Match the style of the file you are editing; never reformat whole files in a
  functional change.
- IDE metadata (`.project`, `.classpath`, `.settings/`, `*.code-workspace`) and
  `target/` are not tracked — do not commit them.
