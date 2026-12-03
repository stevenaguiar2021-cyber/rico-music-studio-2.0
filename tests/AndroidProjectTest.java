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

    private static void checkPatternWorkflow(Project.Store store) throws Exception {
        Project project = new Project(Project.newId(), "Pattern fixture");
        project.bars = 3;
        check(Project.nearestStep(0, 120, 0, 1) == 0 && Project.nearestStep(132, 120, 0, 1) == 1 &&
                Project.nearestStep(1990, 120, 0, 1) == 0, "finger drumming quantizes to the nearest loop step");
        check(Project.nearestStep(67, 120, 0, 1) == 1 && Project.nearestStep(67, 120, 60, 1) == 0,
                "finger drumming quantization follows the swung grid");
        check(Project.nearestStep(132, 120, 0, 2) == 2 && Project.nearestStep(132, 120, 0, 4) == 0,
                "eighth and quarter recording grids produce different recorded notes");
        project.steps[0] = 1;
        org.json.JSONObject legacy = new org.json.JSONObject(project.encode()).put("version", 1);
        legacy.remove("patterns");
        legacy.remove("barOrder");
        Project migrated = Project.decode(project.id, legacy.toString());
        check(Arrays.equals(store.mix(migrated).samples, store.mix(project).samples),
                "version one keeps its repeated pattern and gain");

        project.duplicatePattern(1, false);
        check(project.patternByBar[1] == 1 && project.patternByBar[0] == 0,
                "duplication assigns only the selected bar");
        project.stepsAtBar(1)[0] = 0;
        project.stepsAtBar(1)[1] = 1 << 8;
        project.patternAt(1).velocities[1][8] = 20;
        check(project.stepsAtBar(0)[0] == 1 && project.stepsAtBar(2)[1] == 0,
                "edits to a copied pattern cannot change the original");
        Audio.Pcm soft = store.mix(project);
        int start = Audio.stepFrame(16, project.tempo, project.swing) * 2;
        int hit = Audio.stepFrame(24, project.tempo, project.swing) * 2;
        int end = Audio.stepFrame(32, project.tempo, project.swing) * 2;
        check(peak(soft.samples, start, hit) == 0 && peak(soft.samples, hit, end) > 0,
                "only the assigned second-bar hit sounds");
        project.patternAt(1).velocities[1][8] = 100;
        Audio.Pcm loud = store.mix(project);
        check(peak(loud.samples, hit, end) >= 4 * peak(soft.samples, hit, end),
                "raising a hit's velocity changes the rendered level");
        project.patternByBar[2] = 1;
        project.duplicatePattern(2, true);
        check(!Arrays.equals(project.stepsAtBar(1), project.stepsAtBar(2)) &&
                project.velocityAt(2, 1, 8) == 100, "variation keeps velocities and edits a copied offbeat");
        Audio.Edit effects = new Audio.Edit();
        effects.tempoPercent = 82;
        effects.pitchSemitones = -4;
        effects.reverb = 20;
        effects.gate = 13;
        project.clips.add(new Project.Clip(Project.newId(), "Sound preset", effects));
        Project restored = Project.decode(project.id, project.encode());
        Audio.Edit reopenedEffects = restored.clips.get(0).edit;
        check(reopenedEffects.tempoPercent == 82 && reopenedEffects.pitchSemitones == -4 &&
                reopenedEffects.reverb == 20 && reopenedEffects.gate == 13,
                "independent tempo, pitch, reverb and gate persist");
        check(Arrays.equals(store.mix(project).samples, store.mix(restored).samples),
                "pattern order, velocities and arrangement render identically after reopening");

        org.json.JSONObject corrupt = new org.json.JSONObject(project.encode());
        corrupt.getJSONArray("barOrder").put(1, 99);
        try {
            Project.decode(project.id, corrupt.toString());
            throw new AssertionError("Missing pattern should fail");
        } catch (org.json.JSONException expected) {
            check(true, "a nonexistent arrangement pattern is rejected");
        }
    }

    private static int peak(short[] samples, int first, int limit) {
        int peak = 0;
        for (int i = first; i < limit; i++) peak = Math.max(peak, Math.abs((int) samples[i]));
        return peak;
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

        SavedItems collection = new SavedItems(new File(output, "personal"));
        collection.add("Snare / bright", out -> Audio.write(out, renderedEdit));
        check(collection.list().size() == 1 && collection.list().get(0).name.equals("Snare / bright"),
                "personal sound retains its display name");
        check(Arrays.equals(renderedEdit.samples, SavedItems.readSound(collection.list().get(0)).samples),
                "personal library round trips rendered edits");
        try {
            collection.add("Interrupted", out -> { throw new java.io.IOException("fixture"); });
        } catch (java.io.IOException expected) { }
        check(collection.list().size() == 1, "interrupted library writes stay unpublished");
        java.io.ByteArrayOutputStream archive = new java.io.ByteArrayOutputStream();
        ProjectArchive.write(store, project, archive);
        Project.Store restoredStore = new Project.Store(new File(output, "restored"));
        Project restored = ProjectArchive.read(restoredStore, new java.io.ByteArrayInputStream(archive.toByteArray()));
        check(!restored.id.equals(project.id) && restored.encode().equals(project.encode()),
                "backup preserves arrangement as a distinct project");
        check(Arrays.equals(restoredStore.source(restored, derived).samples, original.samples),
                "backup preserves original audio behind a derived clip");
        java.io.ByteArrayOutputStream incomplete = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(incomplete)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("project.json"));
            zip.write(project.encode().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        try {
            ProjectArchive.read(restoredStore, new java.io.ByteArrayInputStream(incomplete.toByteArray()));
            throw new AssertionError("incomplete backups must fail");
        } catch (java.io.IOException expected) {
            check(restoredStore.list().projects.size() == 1, "failed restore leaves existing projects intact");
        }
        checkPatternWorkflow(store);
        try {
            Project.decode(reopened.id, new org.json.JSONObject(reopened.encode()).put("version", 999).toString());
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
