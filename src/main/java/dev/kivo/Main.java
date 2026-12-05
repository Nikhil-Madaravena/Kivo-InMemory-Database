package dev.kivo;

import dev.kivo.server.Config;
import dev.kivo.server.KivoServer;
import dev.kivo.store.SystemClock;

/** Entry point: {@code java -jar kivo.jar [--host 127.0.0.1] [--port 6379]}. */
public final class Main {
    public static final String VERSION = "0.1.0";

    private Main() {}

    public static void main(String[] args) {
        Config cfg = Config.defaults();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--version")) {
                System.out.println("kivo " + VERSION);
                return;
            }
            if (i + 1 >= args.length) {
                usage("missing value for " + a);
            }
            String v = args[++i];
            switch (a) {
                case "--port" -> cfg = cfg.withPort(Integer.parseInt(v));
                case "--host" -> cfg = cfg.withHost(v);
                default -> usage("unknown flag " + a);
            }
        }
        KivoServer server = new KivoServer(cfg, new SystemClock());
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "kivo-shutdown"));
        System.out.println("kivo " + VERSION + " listening on " + cfg.host() + ":" + server.port());
    }

    private static void usage(String problem) {
        System.err.println("kivo: " + problem);
        System.err.println("usage: kivo [--host H] [--port P] [--version]");
        System.exit(2);
    }
}
