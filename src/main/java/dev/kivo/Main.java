package dev.kivo;

import dev.kivo.server.Config;
import dev.kivo.server.KivoServer;
import dev.kivo.store.SystemClock;

/** Entry point. Run with {@code --help} for the flags. */
public final class Main {
    public static final String VERSION = "0.1.0";

    private static final String USAGE = """
            usage: kivo [flags]
              --host H                 bind address (default 127.0.0.1)
              --port P                 RESP port (default 6379)
              --admin-port P           HTTP admin API + GUI port, -1 to disable (default 7379)
              --dir D                  data directory for AOF + snapshots (default ./data)
              --appendonly yes|no      persistence on/off (default yes)
              --appendfsync always|everysec|no   (default everysec)
              --history-retention T    how far back time travel reaches, e.g. 15m, 2h (default 15m)
              --history-max-entries N  cap on kept versions (default 1000000)
              --snapshot-interval T    how often to snapshot, e.g. 60s (default 60s)
              --version                print the version
            """;

    private Main() {}

    public static void main(String[] args) {
        Config cfg = Config.defaults();
        try {
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if (a.equals("--version")) {
                    System.out.println("kivo " + VERSION);
                    return;
                }
                if (a.equals("--help") || a.equals("-h")) {
                    System.out.print(USAGE);
                    return;
                }
                if (i + 1 >= args.length) {
                    usage("missing value for " + a);
                }
                String v = args[++i];
                cfg = switch (a) {
                    case "--port" -> cfg.withPort(Integer.parseInt(v));
                    case "--host" -> cfg.withHost(v);
                    case "--admin-port" -> cfg.withAdminPort(Integer.parseInt(v));
                    case "--dir" -> cfg.withDir(v);
                    case "--appendonly" -> v.equals("no") ? cfg.withDir(null) : cfg;
                    case "--appendfsync" -> cfg.withAppendFsync(v);
                    case "--history-retention" -> cfg.withRetentionMs(duration(v));
                    case "--history-max-entries" -> cfg.withMaxHistoryEntries(Integer.parseInt(v));
                    case "--snapshot-interval" -> cfg.withSnapshotIntervalMs(duration(v));
                    default -> {
                        usage("unknown flag " + a);
                        yield cfg;
                    }
                };
            }
        } catch (IllegalArgumentException e) {
            usage(e.getMessage());
        }
        KivoServer server = new KivoServer(cfg, new SystemClock());
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "kivo-shutdown"));
        System.out.println("kivo " + VERSION + " listening on " + cfg.host() + ":" + server.port()
                + (server.adminPort() > 0 ? ", GUI at http://" + cfg.host() + ":" + server.adminPort() + "/" : "")
                + (cfg.dir() != null ? ", data in " + cfg.dir() : ", persistence off"));
    }

    /** "15m" -> 900000. Units: ms, s, m, h, d; a bare number is seconds. */
    static long duration(String s) {
        int i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i))) {
            i++;
        }
        if (i == 0) {
            throw new IllegalArgumentException("bad duration " + s);
        }
        long n = Long.parseLong(s.substring(0, i));
        return n * switch (s.substring(i)) {
            case "ms" -> 1L;
            case "", "s" -> 1000L;
            case "m" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d" -> 86_400_000L;
            default -> throw new IllegalArgumentException("bad duration unit in " + s);
        };
    }

    private static void usage(String problem) {
        System.err.println("kivo: " + problem);
        System.err.print(USAGE);
        System.exit(2);
    }
}
