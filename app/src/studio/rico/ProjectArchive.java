package studio.rico;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONException;

/** Portable editable project. Only the current state and its referenced original audio travel. */
final class ProjectArchive {
    private static Set<String> sources(Project project) {
        Set<String> ids = new LinkedHashSet<>();
        for (Project.Clip clip : project.clips) ids.add(clip.source);
        return ids;
    }

    static void write(Project.Store store, Project project, OutputStream stream) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(stream)) {
            zip.setLevel(1);
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(project.encode().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            for (String id : sources(project)) {
                zip.putNextEntry(new ZipEntry(id + ".wav"));
                Files.copy(store.original(project.id, id).toPath(), zip);
                zip.closeEntry();
            }
        }
    }

    private static void copy(InputStream input, OutputStream output, int limit) throws IOException {
        byte[] buffer = new byte[65536];
        int count, total = 0;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > limit) throw new IOException("A project archive entry exceeds its size limit.");
            output.write(buffer, 0, count);
        }
    }

    static Project read(Project.Store store, InputStream input) throws IOException {
        if (!store.root.isDirectory() && !store.root.mkdirs()) throw new IOException("Cannot open projects.");
        File pending = Files.createTempDirectory(store.root.toPath(), ".restore-").toFile();
        try (ZipInputStream zip = new ZipInputStream(input)) {
            ZipEntry entry = zip.getNextEntry();
            if (entry == null || !entry.getName().equals("project.json"))
                throw new IOException("Choose a GPT Music Studio project backup.");
            ByteArrayOutputStream state = new ByteArrayOutputStream();
            copy(zip, state, 65536);
            Project project = Project.decode(Project.newId(), state.toString("UTF-8"));
            Set<String> expected = sources(project);
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (!name.endsWith(".wav") || !expected.remove(name.substring(0, name.length() - 4)))
                    throw new IOException("The backup contains an unexpected file.");
                File file = new File(pending, name);
                try (OutputStream out = Files.newOutputStream(file.toPath())) {
                    copy(zip, out, Audio.MAX_WAV_BYTES + 8);
                }
                try (InputStream wav = Files.newInputStream(file.toPath())) { Audio.read(wav); }
            }
            if (!expected.isEmpty()) throw new IOException("The backup is missing original audio.");
            Files.write(new File(pending, "project.json").toPath(), project.encode().getBytes(StandardCharsets.UTF_8));
            Files.move(pending.toPath(), new File(store.root, project.id).toPath(), StandardCopyOption.ATOMIC_MOVE);
            return project;
        } catch (JSONException invalid) {
            throw new IOException("The project format is invalid or newer than this app.", invalid);
        } finally {
            File[] files = pending.listFiles();
            if (files != null) for (File file : files) file.delete();
            pending.delete();
        }
    }
}
