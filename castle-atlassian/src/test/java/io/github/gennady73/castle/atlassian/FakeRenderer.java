package io.github.gennady73.castle.atlassian;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A stand-in image renderer for tests that runs on every OS: {@code copy IN OUT} copies the
 * text, {@code random IN OUT} writes different bytes on every run.
 */
public final class FakeRenderer {

    private FakeRenderer() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[2]);
        if (args[0].equals("random")) {
            Files.writeString(out, System.nanoTime() + "-" + Math.random());
        } else {
            Files.copy(Path.of(args[1]), out);
        }
    }

    /** An image-command that runs this class with the current JVM. */
    static String command(String mode) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = Path.of(FakeRenderer.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        return "\"" + java + "\" -cp \"" + classes + "\" " + FakeRenderer.class.getName() + " " + mode + " {in} {out}";
    }
}
