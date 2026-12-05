package dev.kivo;

/** Entry point. For now it only prints the version; Task 4 adds the server. */
public final class Main {
    public static final String VERSION = "0.1.0";

    private Main() {}

    public static void main(String[] args) {
        System.out.println("kivo " + VERSION);
    }
}
