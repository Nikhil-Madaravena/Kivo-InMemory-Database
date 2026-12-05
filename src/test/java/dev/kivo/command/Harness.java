package dev.kivo.command;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.KivoDb;
import dev.kivo.store.ManualClock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Runs commands the way the server does (handler + commit) on a KivoDb with a manual clock. */
public final class Harness {
    public final ManualClock clock;
    public final KivoDb db;
    public final RequestHandler handler;
    private final Session session = new Session(1);

    public Harness() {
        this(new ManualClock(1_000_000));
    }

    public Harness(ManualClock clock) {
        this.clock = clock;
        this.db = new KivoDb(clock, 1_000_000);
        this.handler = new RequestHandler(CommandRegistry.defaults(), db);
    }

    public RespValue run(String... words) {
        List<RespValue> items = new ArrayList<>();
        for (String w : words) {
            items.add(bulk(w));
        }
        try {
            return handler.handle(session, new RespArray(items));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static BulkString bulk(String s) {
        return new BulkString(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    public static RespArray array(RespValue... items) {
        return new RespArray(List.of(items));
    }

    public static RespArray bulks(String... words) {
        List<RespValue> items = new ArrayList<>();
        for (String w : words) {
            items.add(bulk(w));
        }
        return new RespArray(items);
    }
}
