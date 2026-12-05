# Kivo — notes for Claude

Kivo is a Redis-compatible, in-memory key-value store in Java with time travel
(read any key or the whole database as it was at a past moment, roll back mistakes).
The earlier Rust version is on the `rust` branch; `main` is the Java rebuild.

- Design doc: https://claude.ai/artifact/TgsLotWpeMFiqtkvzXV8MP
- Current plan: `docs/superpowers/plans/2026-12-01-kivo-phase1-server.md`

## How we work (important)

The goal is for Nikhil to understand every part well enough to explain it in an interview.
Claude writes the code; Nikhil learns it. So the explanation is part of the deliverable, not optional.

- **Before each task:** explain the concept in plain words: what it is, why it is designed that way,
  what goes wrong if done naively, with a tiny example.
- **Write the code in small pieces** (one class or method at a time), not a whole task at once.
- **After each piece, explain it point by point:** walk through the code top to bottom, why each
  field, branch and check exists, and which test proves it. Point out the one or two lines that matter most.
- **Run the tests** (`mvn -q test`) and show what passed.
- **End of each task:** ask Nikhil 2-3 interview-style questions about what was built
  ("what happens if a command arrives split across two reads?") and correct his answers.
- If Nikhil wants to write a piece himself, let him and switch to hint-and-review mode for that piece.
- **Current mode (Dec 5, 2026): build first, learn later.** Nikhil asked to finish the whole project
  first with only short progress notes; the explanations and questions above happen in a later
  learning pass, file by file.

## Rules

- Java 17, Maven, base package `dev.kivo`. Zero runtime dependencies (tests: JUnit 5, AssertJ, Jedis).
- Single-threaded NIO event loop; only the event-loop thread touches the keyspace.
- Wire protocol RESP2; error messages match Redis wording exactly.
- Every task ends with `mvn -q test` green and a commit. Ask before pushing.
- Dev machine is Windows; real `redis-cli` / `redis-benchmark` run in WSL.
