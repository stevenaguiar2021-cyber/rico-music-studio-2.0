package studio.rico;

import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.util.Arrays;

public final class AndroidProjectTest {
    private static int assertions;
    private static void check(boolean condition, String description) {
        assertions++;
        if (!condition) throw new AssertionError(description);
    }

    public static void main(String[] args) throws Exception {
        File output = new File(args[0]);
        Project.Store store = new Project.Store(new File(output, "projects"));
        Project project = new Project(Project.newId(), "Integration fixture");
        String source = Project.newId(), derived = Project.newId();
        Audio.Pcm original = Audio.starter(1);
        Audio.Edit edit = new Audio.Edit();
        edit.reverse = true;
        edit.from = 70;
        edit.to = 860;
        edit.fade = true;
        project.clips.add(new Project.Clip(source, "Original", new Audio.Edit()));
        project.clips.add(new Project.Clip(derived, "Edit", source, edit));
        project.compose(0);
        project.pads[0] = derived;
        Project.Region region = new Project.Region(derived, 1);
        region.pan = -40;
        project.regions.add(region);
        store.add(project, source, original);
        store.save(project);

        Project reopened = new Project.Store(new File(output, "projects")).load(project.id);
        check(reopened.encode().equals(project.encode()), "project survives closing and reopening");
        check(Arrays.equals(store.source(reopened, derived).samples, original.samples),
                "the edited clip and original share unchanged source bytes");
        Audio.Pcm renderedEdit = store.sound(reopened, derived);
        check(renderedEdit.frames() < original.frames(), "a persisted edit trims the source");
        check(reopened.pads[0].equals(derived) && reopened.regions.get(0).bar == 1,
                "pad assignments and region positions survive reopening");

        Audio.Pcm renderedMix = store.mix(reopened);
        check(renderedMix.frames() == 460800 && renderedMix.channels == 2, "bar length and export channels");
        int peak = 0;
        for (short sample : renderedMix.samples) peak = Math.max(peak, Math.abs((int) sample));
        check(peak > 1000 && peak <= 29000, "render is audible and within PCM headroom");
        File destination = new File(output, "android-mix.wav");
        try (java.io.OutputStream stream = Files.newOutputStream(destination.toPath())) {
            Audio.write(stream, renderedMix);
        }
        try (FileInputStream stream = new FileInputStream(destination)) {
            Audio.Pcm decoded = Audio.read(stream);
            check(Arrays.equals(decoded.samples, renderedMix.samples) && decoded.rate == Audio.RATE,
                    "Android writer and decoder round trip");
        }

        try {
            Project.decode(reopened.id, reopened.encode().replace("\"version\":1", "\"version\":999"));
            throw new AssertionError("Unknown project version should fail");
        } catch (org.json.JSONException expected) {
            check(true, "unknown project versions fail without rewriting state");
        }
        Project damaged = new Project(Project.newId(), "Damaged fixture");
        store.save(damaged);
        File damagedFile = new File(new File(store.root, damaged.id), "project.json");
        byte[] invalid = {0, 1, 2};
        Files.write(damagedFile.toPath(), invalid);
        Project.Store.Catalog catalog = store.list();
        check(catalog.unreadable == 1, "catalog marks one unreadable project");
        check(catalog.projects.size() == 1 && catalog.projects.get(0).id.equals(reopened.id),
                "an unreadable project cannot hide healthy projects");
        check(Arrays.equals(Files.readAllBytes(damagedFile.toPath()), invalid),
                "catalog leaves unreadable state for recovery");
        Files.write(damagedFile.toPath(), new byte[65537]);
        try {
            store.load(damaged.id);
            throw new AssertionError("Large project state should be rejected");
        } catch (java.io.IOException expected) {
            check(expected.getMessage().contains("supported size"), "project reads enforce the file size bound");
        }
        System.out.println(assertions + " Android project assertions passed.");
    }
}
