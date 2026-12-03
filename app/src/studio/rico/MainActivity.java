package studio.rico;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;

import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final int BACK = 0xff181716, PANEL = 0xff252320, LINE = 0xff4a4235;
    private static final int GOLD = 0xffdabb78, WHITE = 0xfff7f2e8, MUTED = 0xffc3b9aa, RED = 0xffff9987;
    private static final int MIC = 10, PROBE = 11, IMPORT = 12, EXPORT = 13;
    private static final String[] ROUTES = {"Home", "Sound Lab", "Beats", "Arrange", "Library", "Projects"};
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<String> pendingPads = new HashSet<>();
    private final ArrayDeque<String> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private Project.Store store;
    private Project project;
    private DeviceAudio device;
    private Neural neural;
    private AtomicBoolean neuralCancel;
    private Neural.Recipe savedDraftRecipe;
    private String savedDraftId;
    private static final int MODEL_IMPORT = 50;
    private ScrollView scroll;
    private LinearLayout body;
    private TextView status;
    private String message = "";
    private String route = "Home";
    private String selected;
    private String pendingExport;
    private boolean producer;
    private boolean busy;
    private boolean destroyed;
    private boolean foreground;
    private int pad;
    private int editBar;
    private AtomicBoolean recording;
    private float[] peaks;
    private String peaksKey;
    private String loadingPeaks;
    private long lastTap;
    private java.util.function.IntConsumer setTapTempo;

    static { System.loadLibrary("rico_probe"); }
    private static native int[] probeAudio();

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().getDecorView().setSystemUiVisibility(0);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        store = new Project.Store(new File(getFilesDir(), "projects"));
        device = new DeviceAudio(this);
        neural = new Neural(this);
        producer = getPreferences(0).getBoolean("producer", false);
        backupProjectId = saved == null ? null : saved.getString("backupProjectId");
        pendingExport = saved == null ? null : saved.getString("pendingExport");
        try {
            String id = getPreferences(0).getString("project", "");
            if (Project.validId(id)) {
                open(store.load(id));
            } else {
                Project.Store.Catalog catalog = store.list();
                if (!catalog.projects.isEmpty()) open(catalog.projects.get(0));
                else if (catalog.unreadable == 0) create("First Session");
                else route = "Projects";
            }
        } catch (IOException error) {
            message = error.getMessage();
            route = "Projects";
        }
        render(false);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        render(true);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("backupProjectId", backupProjectId);
        state.putString("pendingExport", pendingExport);
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
    }

    @Override protected void onStop() {
        foreground = false;
        if (recording != null) recording.set(true);
        if (neuralCancel != null) neuralCancel.set(true);
        device.stopAll();
        super.onStop();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        worker.shutdown();
        device.close();
        super.onDestroy();
    }

    private void open(Project next) {
        savedDraftId = null;
        savedDraftRecipe = null;
        project = next;
        editBar = 0;
        selected = next.clips.isEmpty() ? null : next.clips.get(0).id;
        undo.clear();
        redo.clear();
        device.stopAll();
        getPreferences(0).edit().putString("project", next.id).apply();
    }

    private void create(String name) throws IOException {
        Project next = new Project(Project.newId(), Project.limitedName(name));
        store.save(next);
        open(next);
    }

    private void update(String notice, Runnable action) {
        String before = project.encode();
        action.run();
        if (before.equals(project.encode())) return;
        try {
            store.save(project);
            if (undo.size() == 32) undo.removeLast();
            undo.push(before);
            redo.clear();
            inform(notice);
        } catch (IOException error) {
            restore(before);
            inform(error.getMessage());
        }
        render(true);
    }

    private void restore(String state) {
        try {
            project = Project.decode(project.id, state);
        } catch (org.json.JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void history(ArrayDeque<String> from, ArrayDeque<String> to, String notice) {
        if (from.isEmpty()) return;
        String before = project.encode();
        restore(from.peek());
        try {
            store.save(project);
            from.pop();
            to.push(before);
            inform(notice);
        } catch (IOException error) {
            restore(before);
            inform(error.getMessage());
        }
        render(true);
    }

    private void inform(String value) {
        message = value == null || value.isEmpty() ? "Audio operation failed." : value;
        if (status != null) status.setText(message);
    }

    private void go(String destination) {
        if (busy) return;
        route = destination;
        render(false);
    }

    private <T> void task(String title, Callable<T> operation, Consumer<T> done) {
        if (busy) return;
        busy = true;
        inform(title);
        render(true);
        worker.execute(() -> {
            try {
                T result = operation.call();
                runOnUiThread(() -> {
                    if (destroyed) return;
                    busy = false;
                    recording = null;
                    neuralCancel = null;
                    done.accept(result);
                    render(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (destroyed) return;
                    busy = false;
                    recording = null;
                    neuralCancel = null;
                    String detail = error instanceof java.io.EOFException ? "The WAV is incomplete."
                            : error.getMessage();
                    inform(detail);
                    render(true);
                });
            }
        });
    }

    private void render(boolean preserveScroll) {
        int position = preserveScroll && scroll != null ? scroll.getScrollY() : 0;
        LinearLayout root = column();
        root.setBackgroundColor(BACK);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int left, top, right, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets edges = insets.getInsets(WindowInsets.Type.systemBars() |
                        WindowInsets.Type.displayCutout());
                left = edges.left; top = edges.top; right = edges.right; bottom = edges.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft(); top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight(); bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(left, top, right, bottom);
            return insets;
        });
        LinearLayout header = row();
        header.setPadding(dp(16), dp(5), dp(16), 0);
        TextView brand = text("GPT\nMUSIC STUDIO", 17, GOLD, true);
        brand.setLineSpacing(0, .91f);
        header.addView(brand, weight());
        header.addView(button(producer ? "Producer mode" : "Easy mode", false, () -> {
            producer = !producer;
            getPreferences(0).edit().putBoolean("producer", producer).apply();
            render(true);
        }));
        root.addView(header);

        LinearLayout nav = column();
        nav.setPadding(dp(12), 0, dp(12), 0);
        int width = getResources().getConfiguration().screenWidthDp;
        int perRow = width >= 670 ? 6 : 3;
        for (int first = 0; first < ROUTES.length; first += perRow) {
            LinearLayout group = row();
            for (int i = first; i < first + perRow; i++) {
                String item = ROUTES[i];
                Button control = button(item, route.equals(item), () -> go(item));
                control.setSelected(route.equals(item));
                group.addView(control, weight());
            }
            nav.addView(group);
        }
        root.addView(nav);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = column();
        body.setPadding(dp(18), dp(8), dp(18), dp(22));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (project == null && !route.equals("Projects")) route = "Projects";
        switch (route) {
            case "Home": home(); break;
            case "Neural": neuralScreen(); break;
            case "Sound Lab": lab(); break;
            case "Beats": beats(); break;
            case "Arrange": arrangement(); break;
            case "Library": library(); break;
            default: projects(); break;
        }
        status = text(message.isEmpty() ? "Ready" : message, 13, recording == null ? MUTED : RED, false);
        status.setPadding(dp(19), dp(7), dp(19), dp(9));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);
        root.setKeepScreenOn(neuralCancel != null);
        setContentView(root);
        root.requestApplyInsets();
        ScrollView current = scroll;
        current.post(() -> current.scrollTo(0, position));
    }

    private void home() {
        heading(project.name, "Your offline workspace");
        LinearLayout launch = card();
        launch.addView(text("Make it yours.", 31, WHITE, true));
        launch.addView(text("Start with a beat or turn a recording into a sound you can play.", 16, MUTED, false));
        pair(launch, button("Create Music", true, () -> composeDialog()),
                button("Record Anything", false, () -> { go("Sound Lab"); askMic(MIC); }));
        body.addView(launch);
        pair(body, button("Make a Beat", false, () -> go("Beats")),
                button("Edit Music", false, () -> go("Arrange")));
        pair(body, button("Sound Library", false, () -> go("Library")),
                button("My Projects", false, () -> go("Projects")));
        if (producer) body.addView(button("Run device audio check", false, () -> askMic(PROBE)));
    }

    private void heading(String title, String subtitle) {
        body.addView(text(title, 28, WHITE, true));
        if (!subtitle.isEmpty()) body.addView(text(subtitle, 15, MUTED, false));
    }

    private void composeDialog() {
        new AlertDialog.Builder(this).setTitle("Create Music")
                .setItems(new String[]{"Pocket groove", "Half-time groove", "On-device neural music"}, (dialog, index) -> {
                    if (index == 2) { go("Neural"); return; }
                    update("Groove created.", () -> project.compose(index));
                    go("Beats");
                    previewMix();
                }).show();
    }

    private void neuralScreen() {
        heading("On-device neural music", "Turn a description into a six-second audio draft with ACE-Step.");
        if (neuralCancel != null) {
            body.addView(button("Cancel", true, () -> {
                neuralCancel.set(true);
                inform("Canceling…");
            }, true));
            return;
        }
        int ready = 0;
        for (NeuralModel model : Neural.MODELS) if (neural.installed(model)) ready++;
        body.addView(text(ready + " of 3 model files installed", 16, WHITE, true));
        if (!neural.hasEngine()) {
            body.addView(text("Install the ARM64 edition on a compatible tablet to generate music.", 16, MUTED, false));
        } else if (ready == 3) {
            body.addView(button("Generate 6-second draft", true, this::neuralPrompt));
            body.addView(text("Keep GPT Music Studio open while generating. The finished draft appears in Sound Lab.", 15, MUTED, false));
        } else {
            body.addView(text("Download and import the three model files once (2.57 GB total). After setup, drafts run offline.", 15, MUTED, false));
        }
        if (ready == 3 && savedDraftRecipe != null && project.clip(savedDraftId) != null)
            body.addView(button("Make a longer take", false, this::longerTake));
        body.addView(button("Manage models", false, this::neuralModels));
        String lastRun = getSharedPreferences("neural", 0).getString("lastRun", "");
        if (!lastRun.isEmpty()) body.addView(text("Last generation · " + lastRun, 15, MUTED, false));
    }

    private void neuralModels() {
        String[] labels = new String[Neural.MODELS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = Neural.MODELS[i].title;
        new AlertDialog.Builder(this).setTitle("Manage models").setItems(labels, (d, index) -> {
            NeuralModel model = Neural.MODELS[index];
            AlertDialog.Builder choice = new AlertDialog.Builder(this).setTitle(model.title)
                    .setMessage(model.filename + "\n" + model.bytes / (1024 * 1024) + " MiB · " +
                            (neural.installed(model) ? "Installed" : "Download in your browser, then return here to import."))
                    .setPositiveButton("Import file", (dialog, which) -> {
                        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("*/*");
                        startActivityForResult(picker, MODEL_IMPORT + index);
                    })
                    .setNeutralButton("Download", (dialog, which) -> {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Neural.MODEL_BASE + model.filename + "?download=true")));
                        } catch (android.content.ActivityNotFoundException error) {
                            inform("Install a browser or copy the model file to your tablet.");
                        }
                    });
            if (neural.installed(model)) choice.setNegativeButton("Remove", (d2, w) ->
                    new AlertDialog.Builder(this).setTitle("Remove " + model.title + "?")
                            .setMessage("Existing songs and drafts stay in your projects.")
                            .setNegativeButton("Keep", null).setPositiveButton("Remove", (d3, w3) -> {
                                inform(new File(neural.models, model.filename).delete() ? "Model removed." : "Could not remove the model.");
                                render(true);
                            }).show());
            choice.show();
        }).show();
    }

    private EditText promptField(LinearLayout fields, String label, String initial, int max) {
        fields.addView(text(label, 15, MUTED, true));
        EditText input = new EditText(this);
        input.setContentDescription(label);
        input.setText(initial);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(max)});
        fields.addView(input);
        return input;
    }

    private void neuralPrompt() {
        if (!clipRoom()) return;
        LinearLayout fields = column();
        fields.setPadding(dp(18), dp(4), dp(18), dp(8));
        EditText caption = promptField(fields, "Describe the music",
                "Instrumental neo-soul groove with warm electric piano and soft drums", 480);
        EditText lyrics = promptField(fields, "Lyrics (blank for instrumental)", "", 800);
        EditText key = promptField(fields, "Musical key", "C minor", 32);
        EditText seed = promptField(fields, "Seed for this take", "2417", 10);
        seed.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        ScrollView panel = new ScrollView(this);
        panel.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Generate at " + project.tempo + " BPM")
                .setView(panel).setNegativeButton("Cancel", null).setPositiveButton("Generate", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String prompt = caption.getText().toString().trim();
            String words = lyrics.getText().toString().trim();
            String scale = key.getText().toString().trim();
            if (prompt.isEmpty()) { caption.setError("Describe the sound first."); return; }
            if (scale.isEmpty()) { key.setError("Enter a musical key."); return; }
            int value;
            try {
                value = Integer.parseInt(seed.getText().toString());
                if (value < 0) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                seed.setError("Use a seed between 0 and 2147483647.");
                return;
            }
            dialog.dismiss();
            startNeural(new Neural.Recipe(prompt, words, value, project.tempo, scale), 6);
        }));
        dialog.show();
    }

    private void longerTake() {
        if (savedDraftRecipe == null || project.clip(savedDraftId) == null || !clipRoom()) return;
        new AlertDialog.Builder(this).setTitle("Use this draft’s settings")
                .setItems(new String[]{"Generate a 12-second take", "Generate a 24-second take"}, (d, which) ->
                        startNeural(savedDraftRecipe, which == 0 ? 12 : 24))
                .setNegativeButton("Cancel", null).show();
    }

    private void startNeural(Neural.Recipe recipe, int seconds) {
        device.stopAll();
        route = "Neural";
        AtomicBoolean cancel = new AtomicBoolean();
        neuralCancel = cancel;
        String name = (seconds == 6 ? "Neural draft " : seconds + "s neural take ") + recipe.seed;
        saveSound(name, () -> neural.generate(recipe, seconds, cancel, value -> neuralStatus(cancel, value)),
                "Starting on-device engine…", id -> {
                    if (seconds == 6) {
                        savedDraftId = id;
                        savedDraftRecipe = recipe;
                    }
                });
    }

    private void neuralStatus(AtomicBoolean job, String value) {
        runOnUiThread(() -> {
            if (!destroyed && neuralCancel == job && !job.get()) inform(value);
        });
    }

    private void lab() {
        heading("Sound Lab", selected == null ? "Record a sound or open a WAV from your tablet." : "");
        if (recording != null) {
            body.addView(button("Stop recording", true, () -> {
                recording.set(true);
                inform("Saving recording…");
            }, true));
        } else {
            pair(body, button("Record", true, () -> askMic(MIC)), button("Import WAV", false, this::openImport));
        }
        Project.Clip clip = selected == null ? null : project.clip(selected);
        if (clip == null) {
            if (!project.clips.isEmpty()) body.addView(button("Choose a recording", false, () -> go("Library")));
            return;
        }

        LinearLayout editor = card();
        editor.addView(text(clip.name, 21, WHITE, true));
        Waveform waveform = new Waveform(clip.edit.from, clip.edit.to);
        editor.addView(waveform, new LinearLayout.LayoutParams(-1, dp(94)));
        requestPeaks(clip.id, waveform);
        pair(editor, button("Original", false, () -> previewClip(clip.id, true)),
                button("Preview edit", true, () -> previewClip(clip.id, false)));
        if (clip.id.equals(savedDraftId)) editor.addView(button("Make a longer take", false, this::longerTake));
        editor.addView(slider("Trim start", 0, clip.edit.to - 1, clip.edit.from, "‰",
                value -> update("Start trimmed.", () -> clip.edit.from = value)));
        editor.addView(slider("Trim end", clip.edit.from + 1, 1000, clip.edit.to, "‰",
                value -> update("End trimmed.", () -> clip.edit.to = value)));
        pair(editor, button("Reverse", clip.edit.reverse, () -> update("Reverse changed.", () -> clip.edit.reverse ^= true)),
                button("Fade edges", clip.edit.fade, () -> update("Fades changed.", () -> clip.edit.fade ^= true)));
        pair(editor, button("Split in half", false, () -> split(clip)),
                button("Rename sound", false, () -> nameDialog("Rename sound", clip.name, value ->
                        update("Sound renamed.", () -> project.clips.set(project.clips.indexOf(clip),
                                new Project.Clip(clip.id, Project.limitedName(value), clip.source, clip.edit))))));
        pair(editor, button("Normalize", clip.edit.normalize,
                        () -> update("Normalization changed.", () -> clip.edit.normalize ^= true)),
                button("Warm tone", clip.edit.warm, () -> update("Tone changed.", () -> clip.edit.warm ^= true)));
        editor.addView(slider("Volume", 0, 200, clip.edit.gain, "%",
                value -> update("Volume changed.", () -> clip.edit.gain = value)));
        if (producer) {
            editor.addView(slider("Speed and pitch", 50, 200, clip.edit.speed, "%",
                    value -> update("Speed changed.", () -> clip.edit.speed = value)));
            editor.addView(slider("Tempo, keep pitch", 50, 200, clip.edit.tempoPercent, "%",
                    value -> update("Tempo changed.", () -> clip.edit.tempoPercent = value)));
            editor.addView(slider("Tune, keep tempo", -12, 12, clip.edit.pitchSemitones, " semitones",
                    value -> update("Tuning changed.", () -> clip.edit.pitchSemitones = value)));
            editor.addView(slider("Reduce noise between notes", 0, 100, clip.edit.gate, "%",
                    value -> update("Noise reduction changed.", () -> clip.edit.gate = value)));
            editor.addView(slider("Room reverb", 0, 100, clip.edit.reverb, "%",
                    value -> update("Room reverb changed.", () -> clip.edit.reverb = value)));
            editor.addView(slider("Echo", 0, 100, clip.edit.echo, "%",
                    value -> update("Echo changed.", () -> clip.edit.echo = value)));
            editor.addView(slider("Saturation", 0, 100, clip.edit.drive, "%",
                    value -> update("Saturation changed.", () -> clip.edit.drive = value)));
            editor.addView(slider("Compression", 0, 100, clip.edit.compression, "%",
                    value -> update("Compression changed.", () -> clip.edit.compression = value)));
        }
        pair(editor, button("Sound presets", false, () -> soundPresets(clip)),
                button("Smart Chop", false, () -> smartChop(clip)));
        body.addView(editor);
        pair(body, button("Assign to pad", true, () -> assignDialog(clip)),
                button("Add to arrangement", false, () -> addRegion(clip)));
        pair(body, button("Magic Edit", false, () -> magicDialog(clip)),
                button("Stop playback", false, this::stopAudio));
        body.addView(button("Save to personal library", false, () -> saveToLibrary(clip)));
        historyButtons();
    }

    private void beats() {
        editBar = Math.min(editBar, project.bars - 1);
        Project.Pattern pattern = project.patternAt(editBar);
        heading("Beat Machine", project.tempo + " BPM   ·   " + project.bars + " bars");
        pair(body, button("Play beat", true, this::previewMix), button("Stop", false, this::stopAudio));
        for (int first = 0; first < 16; first += 4) {
            LinearLayout group = row();
            for (int i = first; i < first + 4; i++) {
                int index = i;
                Button hit = button((i + 1) + "  " + soundName(project.pads[i]), pad == i, () -> {
                    hitPad(index);
                    if (pad != index) {
                        pad = index;
                        render(true);
                    }
                });
                hit.setContentDescription("Pad " + (i + 1) + ", " + soundName(project.pads[i]));
                group.addView(hit, weight());
            }
            body.addView(group);
        }
        pair(body, button("Record pad performance", false, this::recordPadPerformance),
                button("Snap · 1/" + (16 / project.recordGrid), false, () ->
                        new AlertDialog.Builder(this).setTitle("Snap pad hits to")
                                .setItems(new String[]{"Sixteenth notes", "Eighth notes", "Quarter notes"},
                                        (dialog, choice) -> update("Recording grid changed.", () -> project.recordGrid = 1 << choice))
                                .show()));
        LinearLayout seq = card();
        seq.addView(text("Pattern " + (project.patternByBar[editBar] + 1) + " · " + soundName(project.pads[pad]), 19, WHITE, true));
        seq.addView(button("Edit bar " + (editBar + 1), false, this::chooseBeatBar));
        int stepsPerRow = getResources().getConfiguration().screenWidthDp >= 464 ? 8 : 4;
        for (int first = 0; first < 16; first += stepsPerRow) {
            LinearLayout group = row();
            for (int i = first; i < first + stepsPerRow; i++) {
                int step = i;
                boolean set = (pattern.steps[pad] & (1 << step)) != 0;
                Button control = button(Integer.toString(i + 1), set,
                        () -> update("Step " + (step + 1) + " changed.", () -> pattern.steps[pad] ^= 1 << step));
                control.setContentDescription("Step " + (i + 1) + (set ? ", on" : ", off"));
                control.setPadding(0, 0, 0, 0);
                LinearLayout.LayoutParams p = weight();
                p.setMargins(0, 0, dp(1), 0);
                group.addView(control, p);
            }
            seq.addView(group);
        }
        pair(seq, button("Choose sound", false, () -> choosePadSound(pad)), button("Clear steps", false,
                () -> update("Pad steps cleared.", () -> pattern.steps[pad] = 0)));
        setTapTempo = value -> update("Tap tempo set.", () -> project.tempo = value);
        seq.addView(slider("Tempo", 60, 180, project.tempo, " BPM",
                value -> update("Tempo set.", () -> project.tempo = value)));
        seq.addView(button("Tap tempo", false, this::tapTempo));
        if (producer) {
            seq.addView(slider("Swing", 0, 60, project.swing, "%",
                    value -> update("Swing set.", () -> project.swing = value)));
            seq.addView(button("Hit velocity", false, this::chooseVelocity, pattern.steps[pad] != 0));

        }
        pair(seq, button("Duplicate pattern", false, () -> copyBeatPattern(false),
                        project.patterns.size() < Project.MAX_BARS),
                button("Make variation", false, () -> copyBeatPattern(true),
                        project.patterns.size() < Project.MAX_BARS));
        seq.addView(button("Choose pattern for this bar", false, () -> assignPattern(editBar)));
        body.addView(seq);
        pair(body, button("Save WAV", true, () -> export(false)),
                button("Share WAV", false, () -> export(true)));
        additionalExports();
        historyButtons();
    }

    private void recordPadPerformance() {
        final Project.Pattern target = project.patternAt(editBar);
        final int tempo = project.tempo, swing = project.swing;
        final int[] captured = new int[16];
        final long barMillis = Math.round(Audio.stepFrame(16, tempo, swing) * 1000.0 / Audio.RATE);
        LinearLayout pads = column();
        TextView cue = text("Tap a pad to start one bar at " + tempo + " BPM. Hits snap to 1/" + (16 / project.recordGrid) + " notes.",
                16, WHITE, false);
        pads.addView(cue);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Record pad performance")
                .setView(pads).setNegativeButton("Cancel", null).create();
        android.os.Handler clock = new android.os.Handler(android.os.Looper.getMainLooper());
        class Take {
            long start = -1;
            final Runnable finish = () -> {
                if (!dialog.isShowing()) return;
                dialog.dismiss();
                update("Pad performance added to pattern.", () -> {
                    for (int i = 0; i < captured.length; i++) target.steps[i] |= captured[i];
                });
            };

            void tap(int padIndex, long time) {
                if (start < 0) {
                    start = time;
                    cue.setText("Recording one bar…");
                    clock.postAtTime(finish, start + barMillis);
                }
                if (time - start >= barMillis) return;
                int step = Project.nearestStep(time - start, tempo, swing, project.recordGrid);
                captured[padIndex] |= 1 << step;
                hitPad(padIndex);
            }
        }
        Take take = new Take();
        for (int first = 0; first < 16; first += 4) {
            LinearLayout group = row();
            for (int i = first; i < first + 4; i++) {
                int index = i;
                // Use the touch-down timestamp for quantization; accessibility clicks use the current clock.
                final long[] press = {-1};
                Button padButton = button((i + 1) + "  " + soundName(project.pads[i]), false, () -> {
                    long time = press[0] >= 0 ? press[0] : android.os.SystemClock.uptimeMillis();
                    press[0] = -1;
                    take.tap(index, time);
                });
                padButton.setOnTouchListener((view, event) -> {
                    if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                        press[0] = event.getEventTime();
                        view.performClick();
                        view.setPressed(true);
                        return true;
                    }
                    if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP ||
                            event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) view.setPressed(false);
                    return true;
                });
                group.addView(padButton, weight());
            }
            pads.addView(group);
        }
        dialog.setOnDismissListener(d -> clock.removeCallbacks(take.finish));
        dialog.show();
    }

    private void chooseBeatBar() {
        String[] bars = new String[project.bars];
        for (int i = 0; i < bars.length; i++)
            bars[i] = "Bar " + (i + 1) + " · Pattern " + (project.patternByBar[i] + 1);
        new AlertDialog.Builder(this).setTitle("Edit bar").setItems(bars, (dialog, index) -> {
            editBar = index;
            render(true);
        }).show();
    }

    private void assignPattern(int bar) {
        String[] names = new String[project.patterns.size()];
        for (int i = 0; i < names.length; i++) names[i] = "Pattern " + (i + 1);
        new AlertDialog.Builder(this).setTitle("Pattern for bar " + (bar + 1))
                .setItems(names, (dialog, index) -> update("Pattern assigned.", () -> project.patternByBar[bar] = index))
                .show();
    }

    private void copyBeatPattern(boolean variation) {
        update("Bar " + (editBar + 1) + (variation ? " now plays the variation." : " now plays the copy."),
                () -> project.duplicatePattern(editBar, variation));
    }

    private void chooseVelocity() {
        Project.Pattern pattern = project.patternAt(editBar);
        int mask = pattern.steps[pad];
        String[] names = new String[Integer.bitCount(mask)];
        int[] indices = new int[names.length];
        for (int step = 0, i = 0; step < 16; step++) {
            if ((mask & (1 << step)) == 0) continue;
            indices[i] = step;
            names[i++] = "Step " + (step + 1) + " · " + project.velocityAt(editBar, pad, step);
        }
        new AlertDialog.Builder(this).setTitle("Change hit velocity").setItems(names, (dialog, index) -> {
            int step = indices[index];
            final int[] velocity = {project.velocityAt(editBar, pad, step)};
            new AlertDialog.Builder(this).setTitle("Step " + (step + 1))
                    .setView(slider("Velocity", 1, 127, velocity[0], "", value -> velocity[0] = value))
                    .setPositiveButton("Apply", (d, which) -> update("Velocity applied.",
                            () -> pattern.velocities[pad][step] = (byte) velocity[0]))
                    .setNegativeButton("Cancel", null).show();
        }).show();
    }

    private void arrangement() {
        heading("Arrangement", project.name + "   ·   " + project.tempo + " BPM");
        pair(body, button("Play mix", true, this::previewMix), button("Stop", false, this::stopAudio));
        body.addView(slider("Length", 1, Project.MAX_BARS, project.bars, " bars",
                value -> update("Length changed.", () -> {
                    project.bars = value;
                    for (Project.Region region : project.regions) region.bar = Math.min(region.bar, value - 1);
                })));
        LinearLayout beat = card();
        pair(beat, text("Beat pattern", 19, WHITE, true),
                button(project.drumsMuted ? "Unmute beat" : "Mute beat", false,
                        () -> update("Beat mix updated.", () -> project.drumsMuted ^= true)));
        body.addView(beat);
        for (Project.Region region : project.regions) regionEditor(region);
        pair(body, button("Add sound", false, this::addRegionDialog),
                button("Save WAV", true, () -> export(false)));
        body.addView(button("Share WAV", false, () -> export(true)));
        additionalExports();
        body.addView(button("Arrange beat patterns", false, () -> {
            String[] bars = new String[project.bars];
            for (int i = 0; i < bars.length; i++)
                bars[i] = "Bar " + (i + 1) + " · Pattern " + (project.patternByBar[i] + 1);
            new AlertDialog.Builder(this).setTitle("Choose a bar").setItems(bars,
                    (dialog, bar) -> assignPattern(bar)).show();
        }));
        historyButtons();
    }

    private void regionEditor(Project.Region region) {
        LinearLayout card = card();
        card.addView(text(soundName(region.clip) + "  ·  Bar " + (region.bar + 1), 19, WHITE, true));
        LinearLayout positions = row();
        for (int i = 0; i < project.bars; i++) {
            int bar = i;
            Button position = button(Integer.toString(i + 1), i == region.bar,
                    () -> update("Region moved.", () -> region.bar = bar));
            position.setContentDescription("Move region to bar " + (i + 1));
            position.setPadding(0, 0, 0, 0);
            positions.addView(position, weight());
        }
        card.addView(positions);
        card.addView(slider("Level", 0, 100, region.volume, "%",
                value -> update("Region level changed.", () -> region.volume = value)));
        if (producer) {
            card.addView(slider("Step offset within bar", 0, 15, region.stepOffset, "",
                    value -> update("Region start changed.", () -> region.stepOffset = value)));
            if (region.loop) card.addView(slider("Loop crossfade", 0, 200, region.crossfadeMs, " ms",
                    value -> update("Loop crossfade changed.", () -> region.crossfadeMs = value)));
            card.addView(slider("Pan", -100, 100, region.pan, "",
                    value -> update("Region pan changed.", () -> region.pan = value)));
        }
        pair(card, button(region.solo ? "Unsolo" : "Solo", region.solo,
                        () -> update("Region solo changed.", () -> region.solo ^= true)),
                button(region.loop ? "Stop looping" : "Loop to end", region.loop,
                        () -> update("Region looping changed.", () -> region.loop ^= true)));
        pair(card, button(region.muted ? "Unmute" : "Mute", false,
                        () -> update("Region mix updated.", () -> region.muted ^= true)),
                button("Duplicate", false, () -> {
                    if (project.regions.size() >= Project.MAX_REGIONS) {
                        inform("This arrangement has reached its clip limit.");
                        return;
                    }
                    Project.Region copy = new Project.Region(region.clip, Math.min(project.bars - 1, region.bar + 1));
                    copy.volume = region.volume;
                    copy.pan = region.pan;
                    copy.muted = region.muted;
                    copy.solo = region.solo;
                    copy.loop = region.loop;
                    copy.stepOffset = region.stepOffset;
                    copy.crossfadeMs = region.crossfadeMs;
                    update("Region duplicated.", () -> project.regions.add(copy));
                }));
        pair(card, button("Edit sound", false, () -> { selected = region.clip; go("Sound Lab"); }),
                button("Remove region", false, () -> update("Region removed.", () -> project.regions.remove(region))));
        body.addView(card);
    }

    private String libraryQuery = "";
    private boolean favoritesOnly;

    private SavedItems savedSounds() { return new SavedItems(new File(getFilesDir(), "sound-library")); }

    private SavedItems versions() {
        return new SavedItems(new File(new File(store.root, project.id), "versions"));
    }

    private String favoriteKey(String id) { return "favorite." + id; }

    private boolean visibleSound(String name, String id) {
        return name.toLowerCase(Locale.ROOT).contains(libraryQuery.toLowerCase(Locale.ROOT))
                && (!favoritesOnly || getPreferences(0).getBoolean(favoriteKey(id), false));
    }

    private void toggleFavorite(String id) {
        String key = favoriteKey(id);
        getPreferences(0).edit().putBoolean(key, !getPreferences(0).getBoolean(key, false)).apply();
        render(true);
    }

    private String favoriteLabel(String id) {
        return getPreferences(0).getBoolean(favoriteKey(id), false) ? "Unfavorite" : "Favorite";
    }

    private void saveToLibrary(Project.Clip clip) {
        task("Saving edited sound…", () -> {
            Audio.Pcm audio = store.sound(project, clip.id);
            savedSounds().add(clip.name, out -> Audio.write(out, audio));
            return clip.name;
        }, name -> inform(name + " saved to your personal library."));
    }

    private void projectVersions() {
        java.util.List<SavedItems.Item> items = versions().list();
        String[] labels = new String[items.size() + 1];
        labels[0] = "Save a version";
        for (int i = 0; i < items.size(); i++) labels[i + 1] = items.get(i).name;
        new AlertDialog.Builder(this).setTitle("Project versions").setItems(labels, (dialog, index) -> {
            if (index == 0) {
                String initial = "Take " + (items.size() + 1);
                nameDialog("Name this version", initial, value -> {
                    byte[] data = project.encode().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    SavedItems target = versions();
                    task("Saving version…", () -> { target.add(value, out -> out.write(data)); return value; },
                            name -> inform("Version saved."));
                });
            } else {
                SavedItems.Item item = items.get(index - 1);
                task("Opening version…", () -> {
                    if (item.data.length() > 262144) throw new IOException("The version exceeds the project limit.");
                    String data = new String(java.nio.file.Files.readAllBytes(item.data.toPath()),
                            java.nio.charset.StandardCharsets.UTF_8);
                    return Project.decode(project.id, data);
                }, snapshot -> new AlertDialog.Builder(this).setTitle(item.name)
                        .setMessage("Restore this arrangement and its sound edits? Undo returns to your current edit.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Restore", (d, n) ->
                                update("Version restored.", () -> { project = snapshot; device.stopAll(); }))
                        .show());
            }
        }).show();
    }

    private void library() {
        heading("Sound Library", "Recordings and imports are saved to this project automatically.");
        pair(body, button(libraryQuery.isEmpty() ? "Search sounds" : "Search · " + libraryQuery, false,
                () -> nameDialog("Search sounds", libraryQuery, value -> { libraryQuery = value.trim(); render(false); })),
                button(favoritesOnly ? "Show all sounds" : "Show favorites", favoritesOnly,
                        () -> { favoritesOnly = !favoritesOnly; render(false); }));
        if (!libraryQuery.isEmpty()) body.addView(button("Clear search", false, () -> { libraryQuery = ""; render(false); }));
        if (project.clips.isEmpty()) {
            pair(body, button("Record a sound", true, () -> { go("Sound Lab"); askMic(MIC); }),
                    button("Import WAV", false, this::openImport));
        }
        for (Project.Clip clip : project.clips) {
            if (!visibleSound(clip.name, clip.id)) continue;
            LinearLayout actions = row();
            actions.addView(button(clip.name, false, () -> { selected = clip.id; go("Sound Lab"); }), weight());
            actions.addView(button("Preview", false, () -> previewClip(clip.id, false)), weight());
            actions.addView(button(favoriteLabel(clip.id), false, () -> toggleFavorite(clip.id)), weight());
            body.addView(actions);
        }
        body.addView(text("Personal sounds · all projects", 19, GOLD, true));
        for (SavedItems.Item item : savedSounds().list()) {
            String id = item.data.getParentFile().getName();
            if (!visibleSound(item.name, id)) continue;
            body.addView(text(item.name, 16, WHITE, true));
            pair(body, button("Preview", false, () -> preview("Opening sound…", () -> SavedItems.readSound(item))),
                    button(favoriteLabel(id), false, () -> toggleFavorite(id)));
            body.addView(button("Use in this project", false, () -> {
                if (clipRoom()) saveSound(item.name, () -> SavedItems.readSound(item), "Adding sound…");
            }));
        }
        body.addView(text("Starter sounds", 19, GOLD, true));
        for (int i = 0; i < Audio.STARTER.length; i++) {
            String id = "kit:" + i, name = Audio.STARTER[i];
            if (!visibleSound(name, id)) continue;
            pair(body, button(name, false, () -> previewClip(id, false)),
                    button(favoriteLabel(id), false, () -> toggleFavorite(id)));
        }
        body.addView(button("Stop playback", false, this::stopAudio));
    }

    private static final int SAVE_PROJECT = 80, OPEN_PROJECT = 81;
    private String backupProjectId;

    private void pickProjectArchive(boolean save) {
        Intent picker = new Intent(save ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType(save ? "application/zip" : "*/*");
        if (save) {
            backupProjectId = project.id;
            picker.putExtra(Intent.EXTRA_TITLE, project.name + ".gpt.zip");
        }
        startActivityForResult(picker, save ? SAVE_PROJECT : OPEN_PROJECT);
    }

    private void readWriteBackup(int request, Uri uri) {
        if (request == SAVE_PROJECT) {
            String id = backupProjectId;
            backupProjectId = null;
            if (id == null || !Project.validId(id)) { inform("Choose the project and start backup again."); return; }
            task("Backing up project and original audio…", () -> {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("Cannot write the selected backup.");
                    ProjectArchive.write(store, store.load(id), out);
                }
                return true;
            }, done -> inform("Editable project backup saved."));
        } else {
            task("Checking project backup…", () -> {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("Cannot read the selected backup.");
                    return ProjectArchive.read(store, in);
                }
            }, restored -> { open(restored); route = "Home"; inform("Backup restored as a separate project."); });
        }
    }

    private void projects() {
        heading("My Projects", "Projects save as you work.");
        if (project != null) body.addView(button("Back up current project", false, () -> pickProjectArchive(true)));
        body.addView(button("Restore a project backup", false, () -> pickProjectArchive(false)));
        body.addView(button("New project", true, () -> nameDialog("New project", "", value -> {
            try {
                create(value);
                go("Home");
                inform("Project created.");
            } catch (IOException error) { inform(error.getMessage()); }
        })));
        if (project != null) {
            body.addView(button("Project versions", false, this::projectVersions));
            body.addView(button("Rename current project", false, () -> nameDialog("Rename project", project.name,
                    value -> update("Project renamed.", () -> project.name = Project.limitedName(value)))));
        }
        Project.Store.Catalog catalog = store.list();
        if (catalog.unreadable > 0) {
            String warning = catalog.unreadable == 1 ? "One project could not be opened."
                    : catalog.unreadable + " projects could not be opened.";
            body.addView(text(warning + " Project data is preserved.", 15, RED, false));
        }
        for (Project other : catalog.projects) {
            body.addView(button(other.name, project != null && other.id.equals(project.id), () -> {
                open(other);
                go("Home");
                inform("Project opened.");
            }));
        }
    }

    private void historyButtons() {
        pair(body, button("Undo", false, () -> history(undo, redo, "Edit undone."), !busy && !undo.isEmpty()),
                button("Redo", false, () -> history(redo, undo, "Edit restored."), !busy && !redo.isEmpty()));
    }

    private String soundName(String id) {
        if (id.startsWith("kit:")) return Audio.STARTER[Integer.parseInt(id.substring(4))];
        Project.Clip clip = project.clip(id);
        return clip == null ? "Missing sound" : clip.name;
    }

    private void assignDialog(Project.Clip clip) {
        String[] names = new String[16];
        for (int i = 0; i < 16; i++) names[i] = (i + 1) + ". " + soundName(project.pads[i]);
        new AlertDialog.Builder(this).setTitle("Assign to a pad").setItems(names, (dialog, which) -> {
            pad = which;
            update("Sound assigned to pad " + (which + 1) + ".", () -> project.pads[which] = clip.id);
            go("Beats");
        }).show();
    }

    private void choosePadSound(int index) {
        int count = project.clips.size();
        String[] names = new String[count + Audio.STARTER.length];
        for (int i = 0; i < count; i++) names[i] = project.clips.get(i).name;
        System.arraycopy(Audio.STARTER, 0, names, count, Audio.STARTER.length);
        new AlertDialog.Builder(this).setTitle("Choose a pad sound").setItems(names, (dialog, which) ->
                update("Pad sound changed.", () -> project.pads[index] = which < count
                        ? project.clips.get(which).id : "kit:" + (which - count))).show();
    }

    private void addRegionDialog() {
        if (project.clips.isEmpty()) {
            go("Sound Lab");
            return;
        }
        String[] names = project.clips.stream().map(clip -> clip.name).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("Add to arrangement").setItems(names,
                (dialog, which) -> addRegion(project.clips.get(which))).show();
    }

    private void addRegion(Project.Clip clip) {
        if (project.regions.size() >= Project.MAX_REGIONS) {
            inform("This arrangement has reached its clip limit.");
            return;
        }
        update("Sound added to bar 1.", () -> project.regions.add(new Project.Region(clip.id, 0)));
        go("Arrange");
    }

    private void smartChop(Project.Clip clip) {
        if (!clipRoom()) return;
        task("Finding attacks…", () -> Audio.chopPoints(store.source(project, clip.id), clip.edit), points -> {
            int count = points.length - 1;
            if (count < 2) {
                inform("No separate hits found. Try a recording with pauses between hits.");
                return;
            }
            if (project.clips.size() + count > Project.MAX_CLIPS) {
                inform("This chop needs " + count + " free sounds in the project library.");
                return;
            }
            new AlertDialog.Builder(this).setTitle("Save " + count + " slices?")
                    .setMessage("Each slice can be played or assigned to a pad. Your recording stays in the library.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Save slices", (d, w) -> update(count + " slices saved to the library.", () -> {
                        for (int i = 0; i < count; i++) {
                            int index = clip.edit.reverse ? count - 1 - i : i;
                            Audio.Edit edit = clip.edit.copy();
                            edit.from = points[index];
                            edit.to = points[index + 1];
                            String name = Project.limitedName("Slice " + (i + 1) + " · " + clip.name);
                            project.clips.add(new Project.Clip(Project.newId(), name, clip.source, edit));
                        }
                    })).show();
        });
    }

    private void soundPresets(Project.Clip clip) {
        String[] labels = {"Make a kick", "Make a snare", "Deep bass", "Vocal chop", "Ambient texture",
                "Cinematic impact", "Vintage sound", "Clean recording"};
        new AlertDialog.Builder(this).setTitle("Sound presets").setItems(labels, (dialog, which) -> {
            Audio.Edit edit = new Audio.Edit();
            edit.from = clip.edit.from;
            edit.to = clip.edit.to;
            edit.reverse = clip.edit.reverse;
            edit.fade = true;
            edit.normalize = true;
            switch (which) {
                case 0: edit.pitchSemitones = -9; edit.warm = true; edit.compression = 60; break;
                case 1: edit.pitchSemitones = 4; edit.drive = 24; edit.compression = 55; break;
                case 2: edit.pitchSemitones = -12; edit.warm = true; edit.drive = 14; break;
                case 3: edit.tempoPercent = 142; edit.pitchSemitones = 3; edit.gate = 42; break;
                case 4: edit.tempoPercent = 68; edit.reverb = 80; edit.echo = 35; break;
                case 5: edit.pitchSemitones = -7; edit.tempoPercent = 75; edit.reverb = 55; break;
                case 6: edit.warm = true; edit.drive = 26; edit.compression = 24; break;
                case 7: edit.gate = 65; edit.compression = 12; break;
            }
            update(labels[which] + " applied.", () -> project.clips.set(project.clips.indexOf(clip),
                    new Project.Clip(clip.id, clip.name, clip.source, edit)));
        }).show();
    }

    private void split(Project.Clip clip) {
        if (!clipRoom()) return;
        if (clip.edit.to - clip.edit.from < 2) {
            inform("Widen the trim range before splitting.");
            return;
        }
        int midpoint = (clip.edit.to + clip.edit.from) / 2;
        Audio.Edit second = clip.edit.copy();
        if (clip.edit.reverse) {
            second.to = midpoint;
        } else second.from = midpoint;
        update("Split saved as a second sound in the library.", () -> {
            if (clip.edit.reverse) clip.edit.from = midpoint;
            else clip.edit.to = midpoint;
            project.clips.add(new Project.Clip(Project.newId(), Project.limitedName(clip.name + " · part 2"),
                    clip.source, second));
        });
    }

    private void magicDialog(Project.Clip clip) {
        nameDialog("Magic Edit", "", instruction -> {
            String query = instruction.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", "").trim();
            Audio.Edit edit = clip.edit.copy();
            String operation;
            switch (query) {
                case "warm up my voice":
                    operation = "Soften high frequencies";
                    edit.warm = true;
                    break;
                case "slow down this section":
                    operation = "Slow the clip tempo to 75% and keep its tuning";
                    edit.tempoPercent = 75;
                    break;
                case "make the bass deeper":
                    operation = "Lower this clip by five semitones";
                    edit.pitchSemitones = -5;
                    break;
                case "remove background noise":
                    operation = "Reduce quiet noise between notes";
                    edit.gate = 70;
                    break;
                case "add reverb to the chorus":
                case "add reverb":
                    operation = "Apply room reverb to this selected clip";
                    edit.reverb = 55;
                    break;
                case "turn this recording into a drum":
                    operation = "Lower the pitch and compress this clip for a percussion hit";
                    edit.pitchSemitones = -5;
                    edit.compression = 60;
                    edit.drive = 25;
                    edit.fade = true;
                    break;
                case "make the introduction cinematic":
                    operation = "Lower and slow this selected clip with room reverb";
                    edit.pitchSemitones = -7;
                    edit.tempoPercent = 75;
                    edit.reverb = 55;
                    break;
                case "make it louder":
                case "normalize this clip":
                    operation = "Normalize this clip to a peak below full scale";
                    edit.normalize = true;
                    edit.gain = 100;
                    break;
                case "add echo":
                case "add echo to this clip":
                    operation = "Add a short echo to this clip";
                    edit.echo = 55;
                    break;
                case "reverse this clip":
                    operation = "Reverse this clip";
                    edit.reverse = true;
                    break;
                default:
                    inform("Try “warm up my voice,” “slow down this section,” or “reverse this clip.”");
                    return;
            }
            AlertDialog confirmation = new AlertDialog.Builder(this).setTitle(operation)
                    .setNeutralButton("Preview", null)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Apply", null).show();
            confirmation.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                if (!busy) previewEdited(clip.id, edit);
            });
            confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (busy) return;
                confirmation.dismiss();
                update("Magic Edit applied.", () -> project.clips.set(project.clips.indexOf(clip),
                        new Project.Clip(clip.id, clip.name, clip.source, edit)));
            });
        });
    }

    private void nameDialog(String title, String initial, Consumer<String> action) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setText(initial);
        input.setHint(title.equals("Magic Edit") ? "Describe your edit" : title);
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("Continue", (dialog, n) ->
                        action.accept(input.getText().toString())).show();
    }

    private void askMic(int request) {
        if (busy || project == null) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            if (request == PROBE) diagnostics();
            else startRecording();
        } else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, request);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != MIC && request != PROBE) return;
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
            inform("Allow microphone access in Android Settings to record.");
        } else if (request == PROBE) diagnostics();
        else startRecording();
    }

    private void diagnostics() {
        device.stopAll();
        task("Checking microphone and speaker…", MainActivity::probeAudio, values -> {
            ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
            getSystemService(ActivityManager.class).getMemoryInfo(memory);
            String result = Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE
                    + "\n" + Build.SUPPORTED_ABIS[0] + " · " + memory.totalMem / (1024 * 1024) + " MiB RAM"
                    + "\n\n" + probeLine("Playback", values, 0) + "\n\n" + probeLine("Microphone", values, 7);
            inform("Device audio check complete.");
            new AlertDialog.Builder(this).setTitle("Device audio check").setMessage(result)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Copy report", (dialog, which) -> getSystemService(
                            android.content.ClipboardManager.class).setPrimaryClip(
                            ClipData.newPlainText("GPT Music Studio audio report", result))).show();
        });
    }

    private String probeLine(String name, int[] data, int offset) {
        if (data[offset] != 0) return name + " failed with AAudio code " + data[offset] + ".";
        return name + " · " + data[offset + 1] + " Hz\n" + data[offset + 2] + " frames/burst · "
                + data[offset + 3] + " buffer frames · " + data[offset + 5] + " transferred frames\n"
                + (data[offset + 4] == 12 ? "Low latency" : "Standard mode") + " · xrun counter "
                + data[offset + 6];
    }

    private void startRecording() {
        if (!clipRoom()) return;
        device.stopAll();
        AtomicBoolean stop = new AtomicBoolean();
        recording = stop;
        saveSound("Recording " + (project.clips.size() + 1), () -> DeviceAudio.record(stop),
                "Recording… 60-second limit");
    }

    private boolean clipRoom() {
        if (project.clips.size() < Project.MAX_CLIPS) return true;
        inform("This project has reached its recording and import limit.");
        return false;
    }

    private void saveSound(String name, Callable<Audio.Pcm> pcm, String progress) {
        saveSound(name, pcm, progress, id -> {});
    }

    private void saveSound(String name, Callable<Audio.Pcm> pcm, String progress, Consumer<String> afterSave) {
        String id = Project.newId();
        Project current = project;
        String before = current.encode();
        task(progress, () -> {
            Audio.Pcm audio = pcm.call();
            Project saved = Project.decode(current.id, before);
            store.add(saved, id, audio);
            saved.clips.add(new Project.Clip(id, Project.limitedName(name), new Audio.Edit()));
            store.save(saved);
            return saved;
        }, saved -> {
            project = saved;
            if (undo.size() == 32) undo.removeLast();
            undo.push(before);
            redo.clear();
            selected = id;
            route = "Sound Lab";
            afterSave.accept(id);
            inform("Sound saved to your project.");
        });
    }

    private void openImport() {
        if (!clipRoom()) return;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("audio/*");
        startActivityForResult(picker, IMPORT);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SAVE_PROJECT || request == OPEN_PROJECT) {
            if (result == RESULT_OK && data != null && data.getData() != null) readWriteBackup(request, data.getData());
            else backupProjectId = null;
            return;
        }
        if (request >= MODEL_IMPORT && request < MODEL_IMPORT + Neural.MODELS.length) {
            if (result != RESULT_OK || data == null || data.getData() == null || project == null) return;
            NeuralModel model = Neural.MODELS[request - MODEL_IMPORT];
            route = "Neural";
            Uri uri = data.getData();
            AtomicBoolean cancel = new AtomicBoolean();
            neuralCancel = cancel;
            task("Checking model file…", () -> {
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    NeuralModel.install(neural.models, model, input, cancel, value -> neuralStatus(cancel, value));
                }
                return model.title;
            }, name -> inform(name + " verified and installed."));
        } else if (request == IMPORT && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            String title = "Imported sound";
            try (android.database.Cursor cursor = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) title = cursor.getString(0);
            } catch (RuntimeException ignored) { }
            saveSound(title, () -> {
                try (InputStream stream = getContentResolver().openInputStream(uri)) {
                    if (stream == null) throw new IOException("The selected file could not be read.");
                    return Audio.read(stream);
                }
            }, "Opening WAV…");
        } else if (request == EXPORT) {
            String filename = pendingExport;
            pendingExport = null;
            if (result == RESULT_OK && filename != null && data != null && data.getData() != null) {
                Uri uri = data.getData();
                File file = new File(exportDirectory(), filename);
                String format = filename.endsWith(".flac") ? "FLAC" : filename.endsWith(".mid") ? "MIDI" : "WAV";
                task("Saving " + format + "…", () -> {
                    try (FileInputStream input = new FileInputStream(file);
                         OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                        if (output == null) throw new IOException("The export destination could not be opened.");
                        byte[] buffer = new byte[65536];
                        int count;
                        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                    }
                    return file;
                }, saved -> {
                    saved.delete();
                    inform(format + " saved.");
                });
            } else {
                if (filename != null) new File(exportDirectory(), filename).delete();
                inform("Export canceled.");
            }
        }
    }

    private void tapTempo() {
        long now = android.os.SystemClock.elapsedRealtime();
        long elapsed = now - lastTap;
        lastTap = now;
        if (elapsed >= 333 && elapsed <= 1000 && setTapTempo != null) {
            setTapTempo.accept(Math.min(180, (int) Math.round(60000.0 / elapsed)));
        } else inform("Tap again in time.");
    }

    private static String padKey(Project project, int index) {
        String id = project.pads[index];
        if (id.startsWith("kit:")) return id;
        Audio.Edit edit = project.clip(id).edit;
        return id + ":" + edit.from + ":" + edit.to + ":" + edit.gain + ":" + edit.speed + ":"
                + edit.reverse + ":" + edit.fade + ":" + edit.normalize + ":" + edit.warm + ":"
                + edit.echo + ":" + edit.drive + ":" + edit.compression + ":" + edit.tempoPercent
                + ":" + edit.pitchSemitones + ":" + edit.gate + ":" + edit.reverb;
    }

    private void hitPad(int index) {
        String id = project.pads[index];
        String key = padKey(project, index);
        if (device.hit(key) || !pendingPads.add(key)) return;
        Project current = project;
        String snapshot = current.encode();
        worker.execute(() -> {
            try {
                Audio.Pcm sound = store.sound(Project.decode(current.id, snapshot), id);
                int max = sound.rate * sound.channels * 2;
                if (sound.samples.length > max) {
                    Audio.Edit fade = new Audio.Edit();
                    fade.fade = true;
                    sound = Audio.edit(new Audio.Pcm(sound.rate, sound.channels,
                            java.util.Arrays.copyOf(sound.samples, max)), fade);
                }
                File file = device.padFile(Project.newId());
                DeviceAudio.write(file, sound);
                runOnUiThread(() -> {
                    pendingPads.remove(key);
                    try {
                        if (foreground && !destroyed && project.id.equals(current.id)
                                && key.equals(padKey(project, index))) {
                            device.loadPad(key, file);
                        }
                    } catch (IOException error) {
                        inform(error.getMessage());
                    } finally {
                        file.delete();
                    }
                });
            } catch (IOException | org.json.JSONException | RuntimeException error) {
                runOnUiThread(() -> {
                    pendingPads.remove(key);
                    if (!destroyed) inform(error.getMessage());
                });
            }
        });
    }

    private void stopAudio() {
        device.stopAll();
        inform("Playback stopped.");
    }

    private void previewMix() { preview("Rendering mix…", () -> store.mix(project)); }

    private void previewClip(String id, boolean original) {
        preview("Preparing sound…", () -> original ? store.source(project, id) : store.sound(project, id));
    }

    private void previewEdited(String id, Audio.Edit edit) {
        preview("Preparing edit preview…", () -> Audio.edit(store.source(project, id), edit));
    }

    private void preview(String progress, Callable<Audio.Pcm> render) {
        device.stopTransport();
        task(progress, () -> {
            File file = device.previewFile();
            DeviceAudio.write(file, render.call());
            return file;
        }, file -> {
            if (!foreground) { inform("Preview ready."); return; }
            try {
                device.play(file, () -> inform("Playback finished."), () -> inform("Playback failed."));
                inform("Playing…");
            } catch (IOException | RuntimeException error) { inform(error.getMessage()); }
        });
    }

    private File exportDirectory() { return new File(getCacheDir(), "exports"); }

    private void additionalExports() {
        pair(body, button("Save FLAC", false, () -> export(false, "flac")),
                button("Save beat MIDI", false, () -> export(false, "mid")));
    }

    private void export(boolean share) { export(share, "wav"); }

    private void export(boolean share, String extension) {
        Project current = project;
        boolean midi = extension.equals("mid");
        boolean flac = extension.equals("flac");
        String format = midi ? "MIDI" : flac ? "FLAC" : "WAV";
        String mime = midi ? "audio/midi" : flac ? "audio/flac" : "audio/wav";
        task("Rendering " + format + "…", () -> {
            File folder = exportDirectory();
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot create export folder.");
            File[] old = folder.listFiles();
            if (old != null) for (File entry : old) {
                if (entry.lastModified() < System.currentTimeMillis() - 86400000L) entry.delete();
            }
            File file = new File(folder, Project.newId() + "." + extension);
            try (OutputStream out = new java.io.BufferedOutputStream(new java.io.FileOutputStream(file))) {
                if (midi) {
                    FinishingMidi.write(out, current.tempo, current.swing, current.bars, current.pads,
                            new FinishingMidi.Pattern() {
                                public int mask(int bar, int pad) {
                                    return current.drumsMuted ? 0 : current.stepsAtBar(bar)[pad];
                                }
                                public int velocity(int bar, int pad, int step) {
                                    return current.velocityAt(bar, pad, step);
                                }
                            });
                } else {
                    Audio.Pcm mix = store.mix(current);
                    if (flac) FinishingFlac.write(out, mix);
                    else Audio.write(out, mix);
                }
            } catch (Exception error) {
                file.delete();
                throw error;
            }
            return file;
        }, file -> {
            if (!foreground) { inform("Return to the project and choose Export again."); return; }
            if (share) {
                Uri uri = new Uri.Builder().scheme("content").authority(getPackageName() + ".exports").appendPath(file.getName()).build();
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("audio/wav");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.setClipData(ClipData.newRawUri("GPT Music Studio Mix.wav", uri));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "Share WAV"));
                inform("WAV ready to share.");
            } else {
                pendingExport = file.getName();
                Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                save.addCategory(Intent.CATEGORY_OPENABLE);
                save.setType(mime);
                save.putExtra(Intent.EXTRA_TITLE, current.name + "." + extension);
                startActivityForResult(save, EXPORT);
                inform("Choose where to save the " + format + ".");
            }
        });
    }

    private void requestPeaks(String id, Waveform waveform) {
        String key = project.id + ":" + id;
        if (key.equals(peaksKey)) { waveform.setPeaks(peaks); return; }
        if (key.equals(loadingPeaks)) return;
        loadingPeaks = key;
        Project current = project;
        worker.execute(() -> {
            try {
                Audio.Pcm sound = store.source(current, id);
                float[] bins = new float[128];
                for (int i = 0; i < sound.frames(); i++) {
                    int bin = (int) ((long) i * bins.length / sound.frames());
                    for (int channel = 0; channel < sound.channels; channel++) {
                        bins[bin] = Math.max(bins[bin],
                                Math.abs((int) sound.samples[i * sound.channels + channel]) / 32768f);
                    }
                }
                runOnUiThread(() -> {
                    if (destroyed || !key.equals(loadingPeaks)) return;
                    loadingPeaks = null;
                    peaksKey = key;
                    peaks = bins;
                    if (route.equals("Sound Lab") && project == current && id.equals(selected)) {
                        waveform.setPeaks(bins);
                        if (!waveform.isAttachedToWindow()) render(true);
                    }
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    if (key.equals(loadingPeaks)) loadingPeaks = null;
                    if (!destroyed && project == current && id.equals(selected)) inform(error.getMessage());
                });
            }
        });
    }

    private final class Waveform extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int from, to;
        private float[] waveform;
        Waveform(int from, int to) {
            super(MainActivity.this);
            this.from = from; this.to = to;
            setContentDescription("Waveform with selected trim range");
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        }
        void setPeaks(float[] waveform) { this.waveform = waveform; invalidate(); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float width = getWidth(), height = getHeight();
            canvas.drawColor(BACK);
            paint.setColor(PANEL);
            canvas.drawRect(width * from / 1000f, 0, width * to / 1000f, height, paint);
            paint.setColor(LINE);
            canvas.drawLine(0, height * .5f, width, height * .5f, paint);
            if (waveform == null) return;
            paint.setStrokeWidth(Math.max(1, width / waveform.length * .5f));
            for (int i = 0; i < waveform.length; i++) {
                float x = (i + .5f) * width / waveform.length;
                float amplitude = Math.max(.5f, waveform[i] * height * .44f);
                paint.setColor(i * 1000 >= from * waveform.length && i * 1000 < to * waveform.length ? GOLD : LINE);
                canvas.drawLine(x, height * .5f - amplitude, x, height * .5f + amplitude, paint);
            }
        }
    }

    private View slider(String name, int min, int max, int value, String unit,
                        java.util.function.IntConsumer changed) {
        LinearLayout group = column();
        TextView label = text(name + "  " + value + unit, 14, WHITE, true);
        group.addView(label);
        SeekBar seek = new SeekBar(this);
        seek.setMax(max - min);
        seek.setProgress(value - min);
        seek.setContentDescription(name);
        seek.setMinimumHeight(dp(48));
        seek.setEnabled(!busy && min != max);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean touch;
            @Override public void onStartTrackingTouch(SeekBar view) { touch = true; }
            @Override public void onStopTrackingTouch(SeekBar view) {
                touch = false;
                changed.accept(view.getProgress() + min);
            }
            @Override public void onProgressChanged(SeekBar view, int progress, boolean user) {
                label.setText(name + "  " + (progress + min) + unit);
                if (user && !touch) changed.accept(progress + min);
            }
        });
        group.addView(seek);
        return group;
    }

    private LinearLayout row() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.HORIZONTAL);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    private LinearLayout column() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private void pair(LinearLayout target, View left, View right) {
        LinearLayout group = row();
        group.addView(left, weight());
        group.addView(right, weight());
        target.addView(group);
    }

    private LinearLayout card() {
        LinearLayout box = column();
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.setBackground(shape(PANEL, LINE, 15));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(10), 0, dp(5));
        box.setLayoutParams(p);
        return box;
    }

    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setPadding(dp(3), dp(4), dp(3), dp(4));
        return view;
    }

    private Button button(String label, boolean primary, Runnable action) {
        return button(label, primary, action, !busy);
    }

    private Button button(String label, boolean primary, Runnable action, boolean enabled) {
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setTextSize(13);
        view.setText(label);
        view.setTextColor(enabled ? primary ? BACK : WHITE : MUTED);
        view.setMinHeight(dp(50));
        view.setMinimumHeight(dp(50));
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable bg = shape(primary && enabled ? GOLD : PANEL, LINE, 10);
        view.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(primary ? 0x44181716 : 0x44dabb78),
                new android.graphics.drawable.InsetDrawable(bg, dp(2), dp(2), dp(2), dp(2)), null));
        view.setEnabled(enabled);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private GradientDrawable shape(int color, int stroke, int radius) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(color);
        result.setStroke(dp(1), stroke);
        result.setCornerRadius(dp(radius));
        return result;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
