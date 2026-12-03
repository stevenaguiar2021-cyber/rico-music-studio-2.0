package studio.rico;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class NeuralModel {
    private static final long MIB = 1024L * 1024L;
    final String title, filename, sha256;
    final long bytes;

    NeuralModel(String title, String filename, long bytes, String sha256) {
        this.title = title;
        this.filename = filename;
        this.bytes = bytes;
        this.sha256 = sha256;
    }
    // The picker supplies a stream only. Destination names and expected contents come from our catalog.
    static void install(File models, NeuralModel model, InputStream source, AtomicBoolean canceled, Consumer<String> status) throws Exception {
        if (source == null) throw new IOException("Android could not open this file.");
        if (!models.isDirectory() && !models.mkdirs()) throw new IOException("Model storage is unavailable.");
        // Serial worker and process-wide lock allow us to reuse a staging file after a killed import.
        synchronized (NeuralModel.class) {
            File staged = new File(models, model.filename + ".partial");
            try {
                if (staged.exists() && !staged.delete()) throw new IOException("Could not clear an interrupted import.");
                if (models.getUsableSpace() < model.bytes + 32 * MIB)
                    throw new IOException("Free at least " + (model.bytes / MIB + 33) + " MiB before importing.");
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[256 * 1024];
                long total = 0, nextUpdate = 0;
                try (FileOutputStream output = new FileOutputStream(staged)) {
                    int count;
                    while ((count = source.read(buffer)) != -1) {
                        if (canceled.get()) throw new IOException("Canceled.");
                        total += count;
                        if (total > model.bytes) throw wrongModel(model);
                        digest.update(buffer, 0, count);
                        output.write(buffer, 0, count);
                        if (total >= nextUpdate) {
                            status.accept("Checking " + model.title + " · " + total / MIB + " / " + model.bytes / MIB + " MiB");
                            nextUpdate = total + 16 * MIB;
                        }
                    }
                    if (total != model.bytes || !MessageDigest.isEqual(hex(model.sha256), digest.digest()))
                        throw wrongModel(model);
                    output.getFD().sync();
                }
                if (canceled.get()) throw new IOException("Canceled.");
                Files.move(staged.toPath(), new File(models, model.filename).toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                staged.delete();
            }
        }
    }

    private static IOException wrongModel(NeuralModel m) {
        return new IOException("File verification failed. Select the downloaded " + m.filename + ".");
    }

    private static byte[] hex(String checksum) {
        byte[] bytes = new byte[checksum.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(checksum.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }

}
