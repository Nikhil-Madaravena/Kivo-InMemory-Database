package dev.kivo.server;

/** Server settings. */
public record Config(String host, int port, int maxBulkBytes, int tickMs) {
    public static Config defaults() {
        return new Config("127.0.0.1", 6379, 64 * 1024 * 1024, 100);
    }

    public Config withPort(int p) {
        return new Config(host, p, maxBulkBytes, tickMs);
    }

    public Config withHost(String h) {
        return new Config(h, port, maxBulkBytes, tickMs);
    }
}
