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
        producer = getPreferences(0).getBoolean("producer", false);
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
        state.putString("pendingExport", pendingExport);
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
    }

    @Override protected void onStop() {
        foreground = false;
        if (recording != null) recording.set(true);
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
        project = next;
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
                    done.accept(result);
                    render(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (destroyed) return;
                    busy = false;
                    recording = null;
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
        TextView brand = text("RICO\nMUSIC STUDIO", 17, GOLD, true);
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
        new AlertDialog.Builder(this).setTitle("Create an instrumental")
                .setItems(new String[]{"Pocket groove", "Half-time groove"}, (dialog, index) -> {
                    update("Groove created.", () -> project.compose(index));
                    go("Beats");
                    previewMix();
                }).show();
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
            editor.addView(slider("Echo", 0, 100, clip.edit.echo, "%",
                    value -> update("Echo changed.", () -> clip.edit.echo = value)));
            editor.addView(slider("Saturation", 0, 100, clip.edit.drive, "%",
                    value -> update("Saturation changed.", () -> clip.edit.drive = value)));
            editor.addView(slider("Compression", 0, 100, clip.edit.compression, "%",
                    value -> update("Compression changed.", () -> clip.edit.compression = value)));
        }
        editor.addView(button("Sound presets", false, () -> soundPresets(clip)));
        body.addView(editor);
        pair(body, button("Assign to pad", true, () -> assignDialog(clip)),
                button("Add to arrangement", false, () -> addRegion(clip)));
        pair(body, button("Magic Edit", false, () -> magicDialog(clip)),
                button("Stop playback", false, this::stopAudio));
        historyButtons();
    }

    private void beats() {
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
        LinearLayout seq = card();
        seq.addView(text("Sequence · " + soundName(project.pads[pad]), 19, WHITE, true));
        int stepsPerRow = getResources().getConfiguration().screenWidthDp >= 464 ? 8 : 4;
        for (int first = 0; first < 16; first += stepsPerRow) {
            LinearLayout group = row();
            for (int i = first; i < first + stepsPerRow; i++) {
                int step = i;
                boolean set = (project.steps[pad] & (1 << step)) != 0;
                Button control = button(Integer.toString(i + 1), set,
                        () -> update("Step " + (step + 1) + " changed.", () -> project.steps[pad] ^= 1 << step));
                control.setContentDescription("Step " + (i + 1) + (set ? ", on" : ", off"));
                control.setPadding(0, 0, 0, 0);
                LinearLayout.LayoutParams p = weight();
                p.setMargins(0, 0, dp(1), 0);
                group.addView(control, p);
            }
            seq.addView(group);
        }
        pair(seq, button("Choose sound", false, () -> choosePadSound(pad)), button("Clear steps", false,
                () -> update("Pad steps cleared.", () -> project.steps[pad] = 0)));
        setTapTempo = value -> update("Tap tempo set.", () -> project.tempo = value);
        seq.addView(slider("Tempo", 60, 180, project.tempo, " BPM",
                value -> update("Tempo set.", () -> project.tempo = value)));
        seq.addView(button("Tap tempo", false, this::tapTempo));
        if (producer) {
            seq.addView(slider("Swing", 0, 60, project.swing, "%",
                    value -> update("Swing set.", () -> project.swing = value)));
            seq.addView(button("Variation", false, () -> update("Variation created.", () -> {
                project.seed++;
                project.compose(0);
            })));
        }
        body.addView(seq);
        pair(body, button("Save WAV", true, () -> export(false)),
                button("Share WAV", false, () -> export(true)));
        historyButtons();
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
            card.addView(slider("Pan", -100, 100, region.pan, "",
                    value -> update("Region pan changed.", () -> region.pan = value)));
        }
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
                    update("Region duplicated.", () -> project.regions.add(copy));
                }));
        pair(card, button("Edit sound", false, () -> { selected = region.clip; go("Sound Lab"); }),
                button("Remove region", false, () -> update("Region removed.", () -> project.regions.remove(region))));
        body.addView(card);
    }

    private void library() {
        heading("Sound Library", "Recordings and imports are saved to this project automatically.");
        if (project.clips.isEmpty()) {
            pair(body, button("Record a sound", true, () -> { go("Sound Lab"); askMic(MIC); }),
                    button("Import WAV", false, this::openImport));
        }
        for (Project.Clip clip : project.clips) {
            pair(body, button(clip.name, false, () -> { selected = clip.id; go("Sound Lab"); }),
                    button("Preview", false, () -> previewClip(clip.id, false)));
        }
        body.addView(text("Starter sounds", 19, GOLD, true));
        for (int i = 0; i < Audio.STARTER.length; i += 2) {
            int first = i, second = i + 1;
            pair(body, button(Audio.STARTER[first], false, () -> previewClip("kit:" + first, false)),
                    button(Audio.STARTER[second], false, () -> previewClip("kit:" + second, false)));
        }
        body.addView(button("Stop playback", false, this::stopAudio));
    }

    private void projects() {
        heading("My Projects", "Projects save as you work.");
        body.addView(button("New project", true, () -> nameDialog("New project", "", value -> {
            try {
                create(value);
                go("Home");
                inform("Project created.");
            } catch (IOException error) { inform(error.getMessage()); }
        })));
        if (project != null) {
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

    private void soundPresets(Project.Clip clip) {
        String[] labels = {"Percussion hit", "Warm recording", "Spaced-out echo", "Clean recording"};
        new AlertDialog.Builder(this).setTitle("Sound presets").setItems(labels, (dialog, which) -> {
            Audio.Edit edit = clip.edit.copy();
            edit.fade = true;
            edit.normalize = true;
            edit.gain = 100;
            edit.warm = which == 1;
            edit.echo = which == 2 ? 65 : 0;
            edit.drive = which == 0 ? 38 : 0;
            edit.compression = which == 0 ? 48 : which == 1 ? 25 : 0;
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
                case "make the bass deeper":
                    operation = "Soften high frequencies";
                    edit.warm = true;
                    break;
                case "slow down this section":
                    operation = "Slow this clip to 75% speed with lower pitch";
                    edit.speed = 75;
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
        input.setHint(title.equals("Magic Edit") ? "Describe your edit" : "Project name");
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
                            ClipData.newPlainText("RICO audio report", result))).show();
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
        if (request == IMPORT && result == RESULT_OK && data != null && data.getData() != null) {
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
                task("Saving WAV…", () -> {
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
                    inform("WAV saved.");
                });
            } else inform("Export canceled.");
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
                + edit.echo + ":" + edit.drive + ":" + edit.compression;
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

    private void export(boolean share) {
        Project current = project;
        task("Rendering stereo WAV…", () -> {
            File folder = exportDirectory();
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot create export folder.");
            File[] old = folder.listFiles();
            if (old != null) for (File entry : old) {
                if (entry.lastModified() < System.currentTimeMillis() - 86400000L) entry.delete();
            }
            File file = new File(folder, Project.newId() + ".wav");
            DeviceAudio.write(file, store.mix(current));
            return file;
        }, file -> {
            if (!foreground) { inform("Return to the project and choose Export again."); return; }
            if (share) {
                Uri uri = Uri.parse("content://studio.rico.music.exports/" + file.getName());
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("audio/wav");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.setClipData(ClipData.newRawUri("RICO Mix.wav", uri));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "Share WAV"));
                inform("WAV ready to share.");
            } else {
                pendingExport = file.getName();
                Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                save.addCategory(Intent.CATEGORY_OPENABLE);
                save.setType("audio/wav");
                save.putExtra(Intent.EXTRA_TITLE, current.name + ".wav");
                startActivityForResult(save, EXPORT);
                inform("Choose where to save the WAV.");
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
