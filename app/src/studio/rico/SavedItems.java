package studio.rico;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** A directory rename publishes the label and content together. Incomplete writes stay invisible. */
final class SavedItems {
    interface Writer { void write(OutputStream stream) throws IOException; }
    static final class Item {
        final File data;
        final String name;
        Item(File data, String name) { this.data = data; this.name = name; }
    }
    final File root;
    SavedItems(File root) { this.root = root; }

    List<Item> list() {
        List<Item> items = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs == null) return items;
        for (File dir : dirs) {
            if (!Project.validId(dir.getName())) continue;
            File label = new File(dir, "label"), data = new File(dir, "content");
            if (!data.isFile() || !label.isFile() || label.length() > 512) continue;
            try {
                items.add(new Item(data, new String(Files.readAllBytes(label.toPath()), StandardCharsets.UTF_8)));
            } catch (IOException ignored) { }
        }
        items.sort(Comparator.comparingLong((Item i) -> i.data.lastModified()).reversed());
        return items;
    }

    void add(String name, Writer writer) throws IOException {
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot open the collection.");
        String id = UUID.randomUUID().toString();
        File pending = new File(root, "." + id);
        if (!pending.mkdir()) throw new IOException("Cannot create the saved item.");
        File data = new File(pending, "content"), label = new File(pending, "label");
        try {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(data)) {
                writer.write(out);
                out.getFD().sync();
            }
            Files.write(label.toPath(), Project.limitedName(name).getBytes(StandardCharsets.UTF_8));
            Files.move(pending.toPath(), new File(root, id).toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            data.delete();
            label.delete();
            pending.delete();
        }
    }

    static Audio.Pcm readSound(Item item) throws IOException {
        try (FileInputStream in = new FileInputStream(item.data)) { return Audio.read(in); }
    }
}
