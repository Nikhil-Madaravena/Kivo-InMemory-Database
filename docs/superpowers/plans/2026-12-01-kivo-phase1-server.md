# Kivo Phase 0–1: Working RESP Server — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
>
> **For this project:** Nikhil writes the core code himself (parser, event loop, store, expiry). Claude writes scaffolding (Task 0), explains each concept before a task, and reviews after. Do not paste in finished implementations.

**Goal:** A single-threaded Java server that speaks RESP2, answers `redis-cli`, and supports `PING ECHO GET SET DEL EXISTS INCR` plus expiry (`EX PX NX`, `EXPIRE PEXPIRE TTL PTTL PERSIST`), on a plain `HashMap`.

**Architecture:** One NIO `Selector` event loop accepts clients, feeds bytes to an incremental `RespParser`, dispatches parsed commands through a `CommandRegistry` to handlers that read and write a `Keyspace`, and queues `RespWriter` output per connection. A timer tick inside the loop runs active expiry. `Keyspace` is an interface so phase 2 can swap in the persistent HAMT with every test unchanged.

**Tech Stack:** Java 17, Maven, JUnit 5, AssertJ (test), Jedis 5 (test). Zero runtime dependencies.

**Spec:** Kivo — Time-Travel Key-Value Store (Design), https://claude.ai/artifact/TgsLotWpeMFiqtkvzXV8MP (sections: Core architecture, Core logic → Expiry, Tech stack and testing, Roadmap stages 1–6).

## Global Constraints

- Java 17 (no pattern-matching switch: use `instanceof` patterns or if-chains); Maven; base package `dev.kivo`.
- Zero runtime dependencies. Test-only: JUnit 5, AssertJ, Jedis.
- Wire protocol: RESP2.
- Exactly one thread touches the keyspace: the event-loop thread.
- Keys are `String` decoded from bytes with `StandardCharsets.ISO_8859_1` (lossless, so binary keys round-trip). Values are `byte[]`.
- Default port 6379; tests use port 0 (OS-assigned) and read the bound port.
- Every task ends with `mvn -q test` green and a commit.
- Error messages match Redis's wording exactly (listed per task) so clients behave the same.

## Review Focus

1. **Client disconnects mid-command** (half a bulk string, then closes): the server must free the connection and keep serving others. → test in Task 4.
2. **Absurd length header** (`$99999999999\r\n` or `*99999999\r\n`): reply `-ERR Protocol error: invalid bulk length` (or `multibulk length`) and close; never allocate. → test in Task 2.
3. **Pipelining** (many commands in one TCP read): every command answered, in order. → test in Task 4.
4. **Large reply / slow reader**: a reply bigger than one socket write must finish via `OP_WRITE`, not be truncated. → test in Task 4.
5. **Bad expiry values** (`SET k v EX 0`, `EX -5`, `EX abc`): `-ERR invalid expire time in 'set' command` / `-ERR value is not an integer or out of range`, and the key is unchanged. → test in Task 5.

---

## File Structure

```
pom.xml
README.md                                   (short; links the rust branch)
src/main/java/dev/kivo/
  Main.java                                 entry point, parses flags into Config
  server/Config.java                        record: host, port, maxBulkBytes, tickMs
  server/KivoServer.java                    start()/stop()/port(); owns EventLoop
  net/EventLoop.java                        Selector loop, accept/read/write, timer tick
  net/Connection.java                       per-client read buffer, output queue
  protocol/RespValue.java                   sealed interface + 5 records
  protocol/RespWriter.java                  RespValue -> bytes
  protocol/RespParser.java                  bytes -> RespValue, incremental
  protocol/ProtocolException.java
  command/Command.java                      handler interface
  command/CommandRegistry.java              name -> handler, arity, dispatch
  command/ConnectionCommands.java           PING, ECHO, COMMAND
  command/StringCommands.java               GET, SET, DEL, EXISTS, INCR
  command/ExpiryCommands.java               EXPIRE, PEXPIRE, TTL, PTTL, PERSIST
  store/Keyspace.java                       interface
  store/HashMapKeyspace.java                phase-1 implementation
  store/Clock.java                          interface + SystemClock
  store/ActiveExpiry.java                   sampling sweep
src/test/java/dev/kivo/
  protocol/RespWriterTest.java
  protocol/RespParserTest.java
  command/CommandRegistryTest.java
  command/ExpiryCommandsTest.java
  store/HashMapKeyspaceTest.java
  store/ActiveExpiryTest.java
  store/ManualClock.java
  it/ServerIT.java                          Jedis + raw-socket integration tests
```

---

### Task 0: Repo reshuffle and Maven scaffold (Claude writes; Nikhil runs the git commands)

**Files:**
- Create: `pom.xml`, `README.md`, `.gitignore`, `src/main/java/dev/kivo/Main.java`

**Interfaces:**
- Produces: a building Maven project; `mvn -q test` passes with zero tests.

- [ ] **Step 1: Keep the Rust code on its own branch**

```bash
git clone https://github.com/Nikhil-Madaravena/Kivo-InMemory-Database.git
cd Kivo-InMemory-Database
git checkout -b rust
git push -u origin rust
git checkout main
git rm -r src Cargo.toml test_smoke.py data.kivo .gitignore README.md
git commit -m "chore: move Rust implementation to the rust branch"
```

Expected: `git branch -a` lists `rust` and `remotes/origin/rust`; `main` has no files.

- [ ] **Step 2: Add the scaffold files**

`pom.xml`: groupId `dev.kivo`, artifactId `kivo`, version `0.1.0`, `maven.compiler.release` 17, test deps `org.junit.jupiter:junit-jupiter:5.11.x`, `org.assertj:assertj-core:3.26.x`, `redis.clients:jedis:5.2.x`, surefire 3.x running `*Test` and `*IT`. `.gitignore`: `target/`, `*.aof`, `*.snap`, `.idea/`. `Main` prints the version and exits.

- [ ] **Step 3: Verify**

Run: `mvn -q test` then `java -cp target/classes dev.kivo.Main`
Expected: build passes; prints `kivo 0.1.0`.

- [ ] **Step 4: Commit and push**

```bash
git add . && git commit -m "chore: Java 17 Maven scaffold" && git push
```

---

### Task 1: Install real Redis and learn the target (stage 0, no code)

- [ ] **Step 1:** In WSL: `sudo apt install redis-server -y`, start `redis-server`, connect with `redis-cli`.
- [ ] **Step 2:** Run each command from the design doc's stage-0 list; note the exact reply for `GET missing`, `INCR` on a non-number, `SET k v EX 0`, and an unknown command.
- [ ] **Step 3:** In a second terminal, run `redis-cli MONITOR` and watch commands arrive. Then run `printf '*1\r\n$4\r\nPING\r\n' | nc localhost 6379` to see a raw RESP reply.
- [ ] **Step 4:** Stop real Redis (`redis-cli shutdown`) so port 6379 is free for Kivo.

Done when: you can write the RESP bytes for `SET name nik` from memory.

---

### Task 2: RESP values, writer and incremental parser

**Files:**
- Create: `protocol/RespValue.java`, `protocol/RespWriter.java`, `protocol/RespParser.java`, `protocol/ProtocolException.java`
- Test: `protocol/RespWriterTest.java`, `protocol/RespParserTest.java`

**Interfaces:**
- Produces:
  - `sealed interface RespValue permits SimpleString, ErrorReply, IntegerReply, BulkString, RespArray`
  - `record SimpleString(String value)`, `record ErrorReply(String message)`, `record IntegerReply(long value)`, `record BulkString(byte[] value)` (`value == null` means null bulk), `record RespArray(List<RespValue> items)` (`items == null` means null array)
  - Constants: `RespValue.OK` (`+OK`), `RespValue.NULL_BULK`
  - `RespWriter.write(RespValue v, ByteArrayOutputStream out)`
  - `RespParser(int maxBulkBytes)`; `RespValue tryParse(ByteBuffer buf)` returns `null` when the buffer holds an incomplete value and leaves `buf.position()` unchanged; on success advances past exactly one value. Throws `ProtocolException` on malformed input.
  - Inline commands: a line not starting with `*` is split on spaces into a `RespArray` of `BulkString`.

- [ ] **Step 1: Write failing writer tests** (`RespWriterTest`)

```java
@Test void simpleString() { assertThat(bytes(new SimpleString("OK"))).isEqualTo("+OK\r\n"); }
@Test void error()        { assertThat(bytes(new ErrorReply("ERR boom"))).isEqualTo("-ERR boom\r\n"); }
@Test void integer()      { assertThat(bytes(new IntegerReply(-42))).isEqualTo(":-42\r\n"); }
@Test void bulk()         { assertThat(bytes(new BulkString("nik".getBytes()))).isEqualTo("$3\r\nnik\r\n"); }
@Test void nullBulk()     { assertThat(bytes(RespValue.NULL_BULK)).isEqualTo("$-1\r\n"); }
@Test void array()        { assertThat(bytes(new RespArray(List.of(new IntegerReply(1), new BulkString("a".getBytes())))))
                              .isEqualTo("*2\r\n:1\r\n$1\r\na\r\n"); }
```

(`bytes(...)` is a test helper: write to a `ByteArrayOutputStream`, decode ISO-8859-1.)

- [ ] **Step 2: Write failing parser tests** (`RespParserTest`)

```java
@Test void parsesCommandArray()        // "*3\r\n$3\r\nSET\r\n$4\r\nname\r\n$3\r\nnik\r\n" -> [SET, name, nik], position at end
@Test void returnsNullWhenIncomplete() // "*3\r\n$3\r\nSE" -> null, position still 0
@Test void everySplitPointWorks()      // feed the SET command in two chunks split at each index 1..len-1: first tryParse null, after appending rest -> [SET, name, nik]
@Test void twoCommandsInOneBuffer()    // "PING" array twice -> two successive tryParse calls each return [PING]
@Test void bulkMayContainCrlf()        // "*1\r\n$4\r\na\r\nb\r\n" -> one bulk "a\r\nb"
@Test void nullBulk()                  // "$-1\r\n" -> NULL_BULK
@Test void inlineCommand()             // "PING hello\r\n" -> [PING, hello]
@Test void rejectsHugeBulkLength()     // "*1\r\n$99999999999\r\n" with maxBulkBytes 64 MiB -> ProtocolException "invalid bulk length"
@Test void rejectsHugeArrayLength()    // "*99999999\r\n" -> ProtocolException "invalid multibulk length" (limit 1,048,576)
@Test void rejectsBadTypeByte()        // "*1\r\n!x\r\n" -> ProtocolException
```

- [ ] **Step 3: Run and see them fail**

Run: `mvn -q test -Dtest='Resp*Test'`
Expected: compile errors / FAIL.

- [ ] **Step 4: Implement `RespValue`, `RespWriter`, `RespParser`**

Parser approach: remember the start position; parse recursively; if any read runs out of bytes, reset `position` to the start and return `null`. Check a length against the limit before allocating.

- [ ] **Step 5: Run and see them pass**

Run: `mvn -q test -Dtest='Resp*Test'`
Expected: all PASS.

- [ ] **Step 6: Commit**

```bash
git add src && git commit -m "feat(protocol): RESP2 values, writer and incremental parser"
```

---

### Task 3: Command framework, Keyspace and string commands

**Files:**
- Create: `command/Command.java`, `command/CommandRegistry.java`, `command/ConnectionCommands.java`, `command/StringCommands.java`, `store/Keyspace.java`, `store/HashMapKeyspace.java`, `store/Clock.java`
- Test: `store/HashMapKeyspaceTest.java`, `command/CommandRegistryTest.java`

**Interfaces:**
- Consumes: `RespValue` family from Task 2.
- Produces:
  - `interface Clock { long nowMs(); }`, `final class SystemClock implements Clock`
  - `interface Keyspace { byte[] get(String key); void set(String key, byte[] value, long expiresAtMs); boolean delete(String key); boolean exists(String key); long expiresAt(String key); boolean setExpiresAt(String key, long expiresAtMs); int size(); }` — `expiresAtMs = -1` means no expiry; `expiresAt` returns `-1` for none and `-2` for missing key. Reads of an expired key behave as missing and remove it (lazy expiry).
  - `HashMapKeyspace(Clock clock)`
  - `@FunctionalInterface interface Command { RespValue execute(List<byte[]> args, Keyspace ks); }` — `args.get(0)` is the command name.
  - `CommandRegistry`: `void register(String name, int arity, Command c)` (Redis arity rule: positive = exact count including the name, negative = at least `-arity`); `RespValue dispatch(RespArray request, Keyspace ks)`.
  - Registry built by `CommandRegistry.defaults()`.

- [ ] **Step 1: Write failing tests**

```java
// CommandRegistryTest (uses HashMapKeyspace + ManualClock)
@Test void pong()            { assertThat(run("PING")).isEqualTo(new SimpleString("PONG")); }
@Test void echo()            { assertThat(run("ECHO", "hi")).isEqualTo(bulk("hi")); }
@Test void caseInsensitive() { assertThat(run("ping")).isEqualTo(new SimpleString("PONG")); }
@Test void setThenGet()      { run("SET", "k", "v"); assertThat(run("GET", "k")).isEqualTo(bulk("v")); }
@Test void getMissing()      { assertThat(run("GET", "nope")).isEqualTo(RespValue.NULL_BULK); }
@Test void delCountsRemoved(){ run("SET", "a", "1"); assertThat(run("DEL", "a", "b")).isEqualTo(new IntegerReply(1)); }
@Test void existsCounts()    { run("SET", "a", "1"); assertThat(run("EXISTS", "a", "a", "b")).isEqualTo(new IntegerReply(2)); }
@Test void incrFromMissing() { assertThat(run("INCR", "n")).isEqualTo(new IntegerReply(1)); }
@Test void incrNotInteger()  { run("SET", "n", "x"); assertThat(run("INCR", "n")).isEqualTo(new ErrorReply("ERR value is not an integer or out of range")); }
@Test void incrOverflow()    { run("SET", "n", "9223372036854775807"); assertThat(run("INCR", "n")).isEqualTo(new ErrorReply("ERR increment or decrement would overflow")); }
@Test void unknownCommand()  { assertThat(run("FOO", "a")).isEqualTo(new ErrorReply("ERR unknown command 'FOO', with args beginning with: 'a' ")); }
@Test void wrongArity()      { assertThat(run("GET")).isEqualTo(new ErrorReply("ERR wrong number of arguments for 'get' command")); }
@Test void commandStub()     { assertThat(run("COMMAND", "DOCS")).isEqualTo(new RespArray(List.of())); } // redis-cli sends this on connect
```

`HashMapKeyspaceTest`: set/get/delete/exists/size round-trips; a key whose `expiresAtMs <= clock.nowMs()` reads as missing and `size()` drops after the read.

- [ ] **Step 2: Run and see them fail** — `mvn -q test -Dtest='CommandRegistryTest,HashMapKeyspaceTest'` → FAIL.
- [ ] **Step 3: Implement** the interfaces above. `SET` in this task ignores options (Task 6 adds them).
- [ ] **Step 4: Run and see them pass** — same command → PASS.
- [ ] **Step 5: Commit** — `git commit -am "feat(command): registry, keyspace and string commands"` (add new files first).

---

### Task 4: NIO event loop server

**Files:**
- Create: `net/EventLoop.java`, `net/Connection.java`, `server/Config.java`, `server/KivoServer.java`; Modify: `Main.java`
- Test: `it/ServerIT.java`

**Interfaces:**
- Consumes: `RespParser`, `RespWriter`, `CommandRegistry`, `Keyspace`.
- Produces:
  - `record Config(String host, int port, int maxBulkBytes, int tickMs)`; `Config.defaults()` = `127.0.0.1`, `6379`, `64 * 1024 * 1024`, `100`.
  - `KivoServer(Config cfg, Clock clock)`; `void start()` (binds, starts the loop on a thread named `kivo-event-loop`, returns once bound); `int port()`; `void stop()` (closes everything, joins the thread).
  - `EventLoop` exposes `void onTick(Runnable task)` — run on every tick, on the loop thread.
  - `Main` flags: `--port`, `--host`.

- [ ] **Step 1: Write failing integration tests** (`ServerIT`, server started on port 0 in `@BeforeEach`)

```java
@Test void jedisPing()                // new Jedis(host, port).ping() == "PONG"
@Test void setGetOverTheWire()        // jedis.set("k","v"); jedis.get("k") == "v"
@Test void fiftyClientsAtOnce()       // 50 threads each SET/GET their own key 100 times; all values correct
@Test void pipelinedThousand()        // jedis.pipelined(): 1000 INCR on one key; last reply == 1000
@Test void oneByteAtATime()           // raw Socket writes "*1\r\n$4\r\nPING\r\n" byte by byte with flush; reads "+PONG\r\n"
@Test void disconnectMidCommand()     // raw socket sends "*2\r\n$3\r\nGET\r\n$5\r\nab" then closes; a fresh Jedis still PINGs fine
@Test void hugeReplyIsComplete()      // SET a 5 MiB value, GET it back, bytes equal
@Test void protocolErrorClosesClient()// raw socket sends "*1\r\n$99999999999\r\n"; reads "-ERR Protocol error: invalid bulk length\r\n" then EOF
```

- [ ] **Step 2: Run and see them fail** — `mvn -q test -Dtest=ServerIT` → FAIL.
- [ ] **Step 3: Implement** `EventLoop` with one `Selector`: `OP_ACCEPT` registers a `Connection`; `OP_READ` appends to its buffer and calls `tryParse` in a loop until `null`, dispatching each; replies go to the connection's output queue and `OP_WRITE` is enabled until the queue drains. `selector.select(tickMs)` gives the timer tick. Read `-1` or `IOException` closes only that connection.
- [ ] **Step 4: Run and see them pass**; then manual check: `mvn -q package && java -cp target/classes dev.kivo.Main` and `redis-cli PING` / `SET` / `GET` from WSL.
- [ ] **Step 5: Commit** — `"feat(net): NIO single-threaded event loop"`.

---

### Task 5: Expiry

**Files:**
- Create: `command/ExpiryCommands.java`, `store/ActiveExpiry.java`; Modify: `command/StringCommands.java` (SET options), `server/KivoServer.java` (register sweep on tick)
- Test: `command/ExpiryCommandsTest.java`, `store/ActiveExpiryTest.java`, `store/ManualClock.java`

**Interfaces:**
- Consumes: `Keyspace.expiresAt / setExpiresAt`, `EventLoop.onTick`.
- Produces:
  - `SET key value [EX seconds | PX ms] [NX]`; `NX` reply when key exists = `NULL_BULK`.
  - `EXPIRE key seconds`, `PEXPIRE key ms` → `:1` set, `:0` missing key. `TTL` / `PTTL` → remaining (TTL rounds up like Redis), `-1` no expiry, `-2` missing. `PERSIST` → `:1` removed, `:0` otherwise.
  - Keyspace gains `List<String> sampleKeysWithExpiry(int n)`.
  - `ActiveExpiry(Keyspace ks, Clock clock)`; `int runCycle(long budgetMs)` returns keys removed. Algorithm (Redis's): sample 20 keys with an expiry, delete the expired ones, repeat while more than 25% of the sample was expired and the budget (default 25 ms) is left.

- [ ] **Step 1: Write failing tests**

```java
@Test void setEx()             // SET k v EX 10; TTL k == 10; clock +10_000; GET k == NULL_BULK
@Test void setPx()             // SET k v PX 1500; PTTL k == 1500
@Test void setNx()             // SET k v NX -> OK; SET k w NX -> NULL_BULK; GET k == "v"
@Test void setOverwritesTtl()  // SET k v EX 10; SET k w; TTL k == -1
@Test void ttlMissing()        // TTL nope == -2
@Test void expireAndPersist()  // EXPIRE k 5 -> 1; PERSIST k -> 1; TTL k == -1
@Test void badExpiry()         // SET k v EX 0 and EX -5 -> "ERR invalid expire time in 'set' command"; EX abc -> "ERR value is not an integer or out of range"; GET k unchanged
@Test void sweepRemovesExpired()  // ActiveExpiryTest: 1000 keys with 1s TTL, clock +2s, runCycle(25) until 0 -> size() == 0 with no reads
@Test void sweepKeepsLiveKeys()   // 1000 expired + 1000 live; after cycles size() == 1000
```

- [ ] **Step 2: Run and see them fail.**
- [ ] **Step 3: Implement**; register `activeExpiry.runCycle(25)` with `onTick`.
- [ ] **Step 4: Run and see them pass**; manual check in `redis-cli`: `SET otp 1234 EX 10`, watch `TTL otp` count down, then `GET otp` → `(nil)`.
- [ ] **Step 5: Commit** — `"feat(store): lazy and active expiry"`.

---

### Task 6: Phase-1 wrap-up

**Files:** Modify: `README.md`

- [ ] **Step 1:** README: what Kivo is (one paragraph), how to build and run, commands supported so far, link to the `rust` branch, link to the design doc.
- [ ] **Step 2:** Run `redis-benchmark -p 6379 -t set,get -n 100000 -q` from WSL; record the numbers in the README with your machine's specs.
- [ ] **Step 3:** `mvn -q verify` green; commit `"docs: phase 1 README and first benchmark"`; push.

Done when: phase 1 is pushed, all tests pass, and you can explain the parser, the event loop and expiry without looking at the code.
