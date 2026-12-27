import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class LinkageSupport {
    private LinkageSupport() {
    }

    static Logger logger(String[] args, Class<?> consumer) throws Exception {
        if (Runtime.version().feature() != 17 || args.length != 2) {
            throw new IllegalStateException("Expected Java 17 and a verified SLF4J API JAR");
        }
        Path api = Path.of(args[0]);
        requireOrigin(Logger.class, api);
        requireOrigin(LoggerFactory.class, api);
        return LoggerFactory.getLogger(consumer);
    }

    static void verdict(String[] args, String outcome) throws IOException {
        Files.writeString(Path.of(args[1]), outcome, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static void requireOrigin(Class<?> type, Path api) throws Exception {
        var source = type.getProtectionDomain().getCodeSource();
        if (source == null || !Files.isSameFile(Path.of(source.getLocation().toURI()), api)) {
            throw new IllegalStateException("Wrong SLF4J class origin");
        }
    }
}
