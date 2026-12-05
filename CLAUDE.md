# Kivo — notes for Claude

Kivo is a Redis-compatible, in-memory key-value store in Java with time travel
(read any key or the whole database as it was at a past moment, roll back mistakes).
The earlier Rust version is on the `rust` branch; `main` is the Java rebuild.

- Design doc: https://claude.ai/artifact/TgsLotWpeMFiqtkvzXV8MP
- Current plan: `docs/superpowers/plans/2026-12-01-kivo-phase1-server.md`

## How we work (important)

The goal is for Nikhil to understand every part well enough to explain it in an interview.

- **Nikhil writes the core logic**: RESP parser, event loop, keyspace, commands, expiry,
  and later the persistent HAMT/treap, time travel and persistence.
- **Claude may write**: build files, test files from the plan, scaffolding, README, small helpers.
- Before each task: explain the concept in plain words (what it is, why it is designed that way,
  what goes wrong if done naively). Use small examples, not the finished implementation.
- After Nikhil writes code: run the tests, review it, point out bugs and edge cases, and ask him
  to fix them. Give hints before giving answers.
- Only write core code if Nikhil explicitly asks for it on that specific piece.
- At the end of each task, ask Nikhil one or two questions he should be able to answer
  about what he just built.

## Rules

- Java 17, Maven, base package `dev.kivo`. Zero runtime dependencies (tests: JUnit 5, AssertJ, Jedis).
- Single-threaded NIO event loop; only the event-loop thread touches the keyspace.
- Wire protocol RESP2; error messages match Redis wording exactly.
- Every task ends with `mvn -q test` green and a commit. Ask before pushing.
- Dev machine is Windows; real `redis-cli` / `redis-benchmark` run in WSL.
