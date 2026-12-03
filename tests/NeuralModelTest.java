package studio.rico;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NeuralModelTest {
    private static final byte[] DATA = {97, 98, 99};
    private static final NeuralModel MODEL = new NeuralModel("fixture", "tiny.gguf", DATA.length,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");

    private static void install(File root, byte[] bytes, boolean cancel) throws Exception {
        NeuralModel.install(root, MODEL, new ByteArrayInputStream(bytes), new AtomicBoolean(cancel), s -> {});
    }

    private static void rejected(File directory, byte[] bytes, boolean canceled) throws Exception {
        try {
            install(directory, bytes, canceled);
            throw new AssertionError("Invalid import accepted");
        } catch (IOException expected) {
            if (new File(directory, MODEL.filename + ".partial").exists())
                throw new AssertionError("Partial file left behind");
            if (!Arrays.equals(Files.readAllBytes(new File(directory, MODEL.filename).toPath()), DATA))
                throw new AssertionError("Failed replacement damaged the installed model");
        }
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory(new File(args[0]).toPath(), "models-");
        File root = directory.toFile();
        Files.write(directory.resolve(MODEL.filename + ".partial"), new byte[]{9});
        install(root, DATA, false);
        rejected(root, new byte[]{1, 2, 3}, false);
        rejected(root, new byte[]{1}, false);
        rejected(root, new byte[]{1, 2, 3, 4}, false);
        rejected(root, DATA, true);
        install(root, DATA, false);
        if (!Arrays.equals(Files.readAllBytes(directory.resolve(MODEL.filename)), DATA)) throw new AssertionError();
        System.out.println("Verified checked import, interruption recovery, replacement, checksum, size and cancellation.");
    }
}
