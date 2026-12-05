# Kivo

A Redis-compatible, in-memory key-value store written in Java that never forgets.
You can read any key, or the whole database, as it was at any moment in the recent past,
and you can roll back mistakes.

```
127.0.0.1:6379> SET price 100
127.0.0.1:6379> SET price 120
127.0.0.1:6379> SET price 90
127.0.0.1:6379> GET price
"90"
127.0.0.1:6379> AT -2m GET price
"120"
127.0.0.1:6379> HISTORY price
1) 1) (integer) 1  2) (integer) 1796454288877  3) "100"
2) 1) (integer) 2  2) (integer) 1796454290002  3) "120"
3) 1) (integer) 3  2) (integer) 1796454291104  3) "90"
127.0.0.1:6379> FLUSHALL
127.0.0.1:6379> ROLLBACK -30s        # everything is back
```

It speaks RESP2, so `redis-cli`, `redis-benchmark` and any Redis client (Jedis, ioredis,
redis-py) work against it unchanged. It is plain Java 17 with **zero runtime dependencies**.

The earlier Rust implementation lives on the [`rust`](../../tree/rust) branch.

## Build and run

Requires Java 17+ and Maven.

```bash
mvn -q package
java -jar target/kivo-0.1.0.jar
# kivo 0.1.0 listening on 127.0.0.1:6379, GUI at http://127.0.0.1:7379/, data in data
redis-cli PING
```

Then open **http://127.0.0.1:7379/** for the GUI: a key browser, each key's history with
"restore this" buttons, and a timeline you can drag back to see the whole database as it was.
From any point on the timeline you can diff it with now, or roll the database back to it.

| Flag | Default | Meaning |
| --- | --- | --- |
| `--port` | 6379 | RESP port |
| `--host` | 127.0.0.1 | bind address |
| `--admin-port` | 7379 | HTTP admin API and GUI, `-1` to disable |
| `--dir` | `data` | where the AOF and snapshots go |
| `--appendonly` | yes | `no` = in-memory only |
| `--appendfsync` | everysec | `always`, `everysec` or `no` |
| `--history-retention` | 15m | how far back time travel reaches (`30s`, `2h`, ...) |
| `--history-max-entries` | 1000000 | cap on kept versions |
| `--snapshot-interval` | 60s | how often the oldest kept version is snapshotted |

## Commands

| Group | Commands |
| --- | --- |
| Strings | `GET` `SET` (`EX` `PX` `EXAT` `PXAT` `NX` `XX` `KEEPTTL` `GET`) `GETDEL` `MGET` `MSET` `INCR` `DECR` `INCRBY` `DECRBY` `APPEND` `STRLEN` |
| Keys | `DEL` `UNLINK` `EXISTS` `TYPE` `KEYS` `DBSIZE` `FLUSHALL` `FLUSHDB` |
| Expiry | `EXPIRE` `PEXPIRE` `EXPIREAT` `PEXPIREAT` (`NX` `XX` `GT` `LT`) `TTL` `PTTL` `PERSIST` |
| Hashes | `HSET` `HMSET` `HSETNX` `HGET` `HMGET` `HDEL` `HGETALL` `HEXISTS` `HLEN` `HKEYS` `HVALS` `HINCRBY` |
| Sets | `SADD` `SREM` `SMEMBERS` `SISMEMBER` `SCARD` `SPOP` |
| Lists | `LPUSH` `RPUSH` `LPOP` `RPOP` `LLEN` `LRANGE` `LINDEX` `LSET` |
| Sorted sets | `ZADD` (`NX` `XX` `CH`) `ZREM` `ZSCORE` `ZCARD` `ZINCRBY` `ZRANK` `ZRANGE` `ZRANGEBYSCORE` |
| Transactions | `MULTI` `EXEC` `DISCARD` |
| Server | `PING` `ECHO` `INFO` `TIME` `SELECT 0` `CONFIG GET` `CLIENT` `COMMAND` |
| **Time travel** | `AT` `HISTORY` `ROLLBACK` `DIFF` |

### Time travel

A `<time>` is relative (`-500ms`, `-30s`, `-5m`, `-2h`, `-1d`), absolute Unix milliseconds,
`now`, or `@<lsn>` (a version number).

| Command | What it does |
| --- | --- |
| `AT <time> <read command...>` | Runs any read command (`GET`, `HGETALL`, `LRANGE`, `KEYS`, `TTL`...) against the database as it was then. Write commands are refused. |
| `HISTORY <key> [LIMIT n]` | Every change to the key still in the retention window: `[lsn, timeMs, value]`, oldest first. |
| `ROLLBACK <time>` | Makes the whole database what it was at that time. The rollback is itself a new version, so it can be undone. |
| `ROLLBACK KEY <key> <time>` | Puts back one key's value from that time. |
| `DIFF <t1> <t2>` | Keys that were added, removed or changed between two moments. |

Expiry is time-travel aware: `AT -10s GET otp` returns the OTP if it was still live ten seconds ago.

## How it works

```
client bytes → RespParser → RequestHandler → CommandRegistry → command → KivoDb
                (incremental)   (MULTI, AT, commit)                       │ new Root per write
                                                                          ▼
                     AOF writer  ◄── commit listeners ──►  History ring buffer ──► admin API / GUI
```

- **One event-loop thread** (Java NIO `Selector`) does all the parsing, command execution and
  writing, like Redis. The data layer needs no locks, and every write gets a global order for free.
- **The database is one immutable tree.** Keys live in a hand-written persistent HAMT
  (32-way hash array mapped trie). A write path-copies about 7 nodes into a new `Root` and shares
  everything else with the old one. History is just a list of `(lsn, time, root)`, so
  `ROLLBACK` is O(1) and `AT` can run any read command against an old root.
- **Lists, sorted sets and the expiry index** use a hand-written persistent treap with subtree
  sizes, which gives O(log n) push, pop, index, rank and range.
- **Expiry** lives inside the root, so a rollback restores TTLs too. An expired key reads as
  missing at any time without writing tombstones. A sweep on each 100 ms tick frees memory using
  the root's expiry index.
- **Retention**: versions older than `--history-retention` are dropped, except the one that was
  current at the boundary. When the heap is nearly full, history is trimmed first; after that,
  writes get `OOM`.
- **Durability**: every commit appends one RESP record `[lsn, time, commands]` to a segmented
  AOF, fsynced once a second by default. Commands that would not replay the same way are
  logged as their effects (`SPOP` as `SREM`, `ROLLBACK` as raw per-key writes). A background
  thread snapshots the *oldest* version still in history (no pause and no `fork`, because roots
  are immutable) and deletes the AOF segments it covers. On restart: load the snapshot, then
  replay the AOF with each record's original time, which rebuilds both the data and its history.
  A torn last record from a crash is detected and cut off.
- **Admin API and GUI**: the JDK's built-in `HttpServer` on a side thread. Reads go straight to
  immutable roots without locks. Writes are queued to the event loop. Live updates arrive by
  server-sent events.

Design doc: https://claude.ai/artifact/TgsLotWpeMFiqtkvzXV8MP

## Benchmarks

`redis-benchmark -t set,get -n 100000 -q` on an Apple M1 laptop, Java 17, default settings
(AOF on, `everysec`, history on):

| | requests/s |
| --- | --- |
| SET | 68,587 |
| GET | 176,367 |
| SET, pipelined (`-P 16`) | 201,613 |
| GET, pipelined (`-P 16`) | 1,234,568 |

Every SET there creates a new database version, and after the run all 200,005 versions were still
queryable with `AT`. Restarting replayed the 200,004-record AOF in about 0.5 s. Real Redis is
faster per write; Kivo's write cost buys the history.

## Tests

```bash
mvn -q test
```

140 tests, including: every possible TCP split point of a command, pipelining, slow readers and
5 MiB values over real sockets; HAMT, treap and sorted set checked against `HashMap`,
`ArrayList` and `TreeSet` over thousands of random operations; a **time-travel oracle test**
(random commands, with `AT` at random past times compared against a reference model); and
restart, crash (torn record), corrupted-snapshot and snapshot-pruning tests.
