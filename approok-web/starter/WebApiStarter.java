import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Run from approok-web/starter with JDK 21 or 25.
 * java WebApiStarter.java greeting-service /greetings greetings.zip
 */
final class WebApiStarter {
    public static void main(String[] args) throws IOException, NoSuchAlgorithmException {
        if (args.length != 3 || !args[0].matches("[a-z][a-z0-9-]{0,62}")
                || !args[1].matches("(/[a-z][a-z0-9-]*)+")) {
            throw new IllegalArgumentException("Usage: java WebApiStarter.java greeting-service /greetings new.zip");
        }
        var sources = Path.of("../src/test/java/example/webapi");
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            add(zip, "pom.xml", Path.of("pom.xml.in"), args[0], args[1]);
            add(zip, "README.md", Path.of("README.md.in"), args[0], args[1]);
            add(zip, "src/main/java/example/webapi/GreetingServer.java",
                    sources.resolve("GreetingServer.java"), args[0], args[1]);
            add(zip, "src/test/java/example/webapi/GreetingServerTest.java",
                    sources.resolve("GreetingServerTest.java"), args[0], args[1]);
        }
        var archive = bytes.toByteArray();
        var digest = MessageDigest.getInstance("SHA-256").digest(archive);
        Files.write(Path.of(args[2]), archive, StandardOpenOption.CREATE_NEW);
        System.out.printf("WebApiStarter service=%s route=%s zip=%s sha256=%s%n",
                args[0], args[1], args[2], HexFormat.of().formatHex(digest));
    }

    private static void add(ZipOutputStream zip, String name, Path template, String service, String route)
            throws IOException {
        String content = Files.readString(template).replace("\r\n", "\n")
                .replace("greeting-service", service).replace("/greetings", route);
        var entry = new ZipEntry(name);
        entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
        zip.putNextEntry(entry);
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
