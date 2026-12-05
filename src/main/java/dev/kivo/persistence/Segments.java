package dev.kivo.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** AOF segment files: {@code kivo-00000000000000000042.aof} holds records from lsn 42 on. */
final class Segments {
    private static final Pattern NAME = Pattern.compile("kivo-(\\d{20})\\.aof");

    record Segment(long startLsn, Path path) {}

    private Segments() {}

    static Path path(Path dir, long startLsn) {
        return dir.resolve(String.format("kivo-%020d.aof", startLsn));
    }

    static List<Segment> list(Path dir) throws IOException {
        List<Segment> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.forEach(p -> {
                Matcher m = NAME.matcher(p.getFileName().toString());
                if (m.matches()) {
                    out.add(new Segment(Long.parseLong(m.group(1)), p));
                }
            });
        }
        out.sort(Comparator.comparingLong(Segment::startLsn));
        return out;
    }
}
