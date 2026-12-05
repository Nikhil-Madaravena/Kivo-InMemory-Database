# Kivo

A Redis-compatible, in-memory key-value store written in Java that never forgets:
read any key, or the whole database, as it was at any moment in the recent past,
and roll back mistakes.

> Work in progress. Phase 1 (a working RESP server) is being built now.
> The earlier Rust implementation lives on the [`rust`](../../tree/rust) branch.

## Build and run

Requires Java 17+ and Maven.

```bash
mvn -q package
java -jar target/kivo-0.1.0.jar
```

## Plans

- Implementation plan: [`docs/superpowers/plans/2026-12-01-kivo-phase1-server.md`](docs/superpowers/plans/2026-12-01-kivo-phase1-server.md)
