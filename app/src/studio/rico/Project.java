package studio.rico;

import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

final class Project {
    static final int MAX_CLIPS = 32;
    static final int MAX_REGIONS = 12;
    static final int MAX_BARS = 8;

    static final class Clip {
        final String id;
        final String name;
        final String source;
        final Audio.Edit edit;

        Clip(String id, String name, Audio.Edit edit) {
            this(id, name, id, edit);
        }

        Clip(String id, String name, String source, Audio.Edit edit) {
            this.id = id;
            this.name = name;
            this.source = source;
            this.edit = edit;
        }
    }

    static final class Region {
        final String clip;
        int bar;
        int volume = 80;
        int pan;
        boolean muted;

        Region(String clip, int bar) {
            this.clip = clip;
            this.bar = bar;
        }
    }

    final String id;
    String name;
    int tempo = 100;
    int swing;
    int bars = 4;
    int seed = 2417;
    boolean drumsMuted;
    final List<Clip> clips = new ArrayList<>();
    final List<Region> regions = new ArrayList<>();
    final String[] pads = new String[16];
    final int[] steps = new int[16];

    Project(String id, String name) {
        this.id = id;
        this.name = name;
        for (int i = 0; i < pads.length; i++) pads[i] = "kit:" + i;
    }

    Clip clip(String id) {
        for (Clip clip : clips) if (clip.id.equals(id)) return clip;
        return null;
    }

    void compose(int style) {
        for (int i = 0; i < steps.length; i++) steps[i] = 0;
        Random random = new Random(seed);
        int kick = findPad("kit:0");
        int snare = findPad("kit:1");
        int hats = findPad("kit:2");
        steps[kick] = (1 << 0) | (1 << (style == 0 ? 7 : 8)) | (1 << (10 + random.nextInt(3)));
        steps[snare] |= style == 0 ? (1 << 4) | (1 << 12) : 1 << 8;
        steps[hats] |= style == 0 ? 0x5555 : 0x9555;
        for (int i = 0; i < 4; i++) {
            steps[findPad("kit:" + (12 + random.nextInt(4)))] |= 1 << (i * 4);
        }
    }

    private int findPad(String sound) {
        for (int i = 0; i < pads.length; i++) if (pads[i].equals(sound)) return i;
        return Integer.parseInt(sound.substring(4));
    }

    String encode() {
        try {
            JSONArray sounds = new JSONArray(), arrangement = new JSONArray(), padList = new JSONArray();
            JSONArray pattern = new JSONArray();
            for (Clip clip : clips) {
                Audio.Edit e = clip.edit;
                sounds.put(new JSONObject().put("id", clip.id).put("name", clip.name)
                        .put("source", clip.source)
                        .put("from", e.from).put("to", e.to).put("gain", e.gain).put("speed", e.speed)
                        .put("reverse", e.reverse).put("fade", e.fade).put("normalize", e.normalize)
                        .put("warm", e.warm).put("echo", e.echo).put("drive", e.drive)
                        .put("compression", e.compression));
            }
            for (Region r : regions) {
                arrangement.put(new JSONObject().put("clip", r.clip).put("bar", r.bar)
                        .put("volume", r.volume).put("pan", r.pan).put("muted", r.muted));
            }
            for (int i = 0; i < pads.length; i++) {
                padList.put(pads[i]);
                pattern.put(steps[i]);
            }
            return new JSONObject().put("version", 1).put("name", name).put("tempo", tempo)
                    .put("swing", swing).put("bars", bars).put("seed", seed).put("drumsMuted", drumsMuted)
                    .put("clips", sounds).put("regions", arrangement).put("pads", padList)
                    .put("steps", pattern).toString();
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    static Project decode(String id, String state) throws JSONException {
        JSONObject root = new JSONObject(state);
        if (root.getInt("version") != 1) throw new JSONException("Unsupported project version");
        Project project = new Project(id, limitedName(root.getString("name")));
        project.tempo = range(root.getInt("tempo"), 60, 180);
        project.swing = range(root.getInt("swing"), 0, 60);
        project.bars = range(root.getInt("bars"), 1, MAX_BARS);
        project.seed = root.getInt("seed");
        project.drumsMuted = root.getBoolean("drumsMuted");
        JSONArray sounds = root.getJSONArray("clips");
        if (sounds.length() > MAX_CLIPS) throw new JSONException("Too many clips");
        for (int i = 0; i < sounds.length(); i++) {
            JSONObject sound = sounds.getJSONObject(i);
            String soundId = sound.getString("id");
            if (!validId(soundId) || project.clip(soundId) != null) throw new JSONException("Invalid clip ID");
            Audio.Edit edit = new Audio.Edit();
            edit.from = range(sound.getInt("from"), 0, 999);
            edit.to = range(sound.getInt("to"), edit.from + 1, 1000);
            edit.gain = range(sound.getInt("gain"), 0, 200);
            edit.speed = range(sound.getInt("speed"), 50, 200);
            edit.reverse = sound.getBoolean("reverse");
            edit.fade = sound.getBoolean("fade");
            edit.warm = sound.getBoolean("warm");
            edit.normalize = sound.getBoolean("normalize");
            edit.echo = range(sound.optInt("echo", 0), 0, 100);
            edit.drive = range(sound.optInt("drive", 0), 0, 100);
            edit.compression = range(sound.optInt("compression", 0), 0, 100);
            String source = sound.optString("source", soundId);
            if (!validId(source)) throw new JSONException("Invalid source ID");
            project.clips.add(new Clip(soundId, limitedName(sound.getString("name")), source, edit));
        }
        JSONArray arrangement = root.getJSONArray("regions");
        if (arrangement.length() > MAX_REGIONS) throw new JSONException("Too many regions");
        for (int i = 0; i < arrangement.length(); i++) {
            JSONObject item = arrangement.getJSONObject(i);
            String clip = item.getString("clip");
            if (project.clip(clip) == null) throw new JSONException("Missing region source");
            Region r = new Region(clip, range(item.getInt("bar"), 0, project.bars - 1));
            r.volume = range(item.getInt("volume"), 0, 100);
            r.pan = range(item.getInt("pan"), -100, 100);
            r.muted = item.getBoolean("muted");
            project.regions.add(r);
        }
        JSONArray pads = root.getJSONArray("pads"), steps = root.getJSONArray("steps");
        for (int i = 0; i < 16; i++) {
            String pad = pads.getString(i);
            if (!pad.matches("kit:(?:[0-9]|1[0-5])") && project.clip(pad) == null) {
                throw new JSONException("Missing pad source");
            }
            project.pads[i] = pad;
            project.steps[i] = range(steps.getInt(i), 0, 65535);
        }
        return project;
    }

    private static int range(int value, int minimum, int maximum) throws JSONException {
        if (value < minimum || value > maximum) throw new JSONException("Project value is out of range");
        return value;
    }

    static String limitedName(String name) {
        String normalized = name.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (normalized.isEmpty()) return "Untitled";
        return normalized.substring(0, Math.min(64, normalized.length()));
    }

    static boolean validId(String id) {
        return id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    static String newId() { return UUID.randomUUID().toString(); }

    static final class Store {
        final File root;
        Store(File root) { this.root = root; }

        private File directory(String project) {
            if (!validId(project)) throw new IllegalArgumentException("Invalid project ID");
            return new File(root, project);
        }

        private AtomicFile state(String id) {
            return new AtomicFile(new File(directory(id), "project.json"));
        }

        static final class Catalog {
            final List<Project> projects = new ArrayList<>();
            int unreadable;
        }

        Catalog list() {
            Catalog catalog = new Catalog();
            File[] dirs = root.listFiles();
            if (dirs == null) return catalog;
            for (File dir : dirs) {
                String id = dir.getName();
                if (!dir.isDirectory() || !validId(id) || !state(id).getBaseFile().isFile()) continue;
                try {
                    catalog.projects.add(load(id));
                } catch (IOException error) {
                    catalog.unreadable++;
                }
            }
            catalog.projects.sort((a, b) -> Long.compare(
                    state(b.id).getBaseFile().lastModified(), state(a.id).getBaseFile().lastModified()));
            return catalog;
        }

        Project load(String id) throws IOException {
            try (FileInputStream input = state(id).openRead()) {
                long size = input.getChannel().size();
                if (size > 65536) throw new IOException("Project file exceeds the supported size.");
                byte[] bytes = new byte[(int) size];
                new DataInputStream(input).readFully(bytes);
                return decode(id, new String(bytes, StandardCharsets.UTF_8));
            } catch (JSONException invalid) {
                throw new IOException("A project could not be opened. Its files are preserved.", invalid);
            }
        }

        void save(Project project) throws IOException {
            File dir = directory(project.id);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create project folder.");
            byte[] bytes = project.encode().getBytes(StandardCharsets.UTF_8);
            writeAtomic(state(project.id), stream -> stream.write(bytes));
        }

        File original(String project, String clip) {
            if (!validId(clip)) throw new IllegalArgumentException("Invalid clip ID");
            return new File(directory(project), clip + ".wav");
        }

        void add(Project project, String id, Audio.Pcm source) throws IOException {
            writeAtomic(new AtomicFile(original(project.id, id)), stream -> Audio.write(stream, source));
        }

        Audio.Pcm source(Project project, String id) throws IOException {
            Clip clip = project.clip(id);
            if (clip == null) throw new IOException("The clip could not be found.");
            try (FileInputStream in = new FileInputStream(original(project.id, clip.source))) {
                return Audio.read(in);
            }
        }

        Audio.Pcm sound(Project project, String id) throws IOException {
            if (id.startsWith("kit:")) return Audio.starter(Integer.parseInt(id.substring(4)));
            Clip clip = project.clip(id);
            if (clip == null) throw new IOException("The clip could not be found.");
            return Audio.edit(source(project, id), clip.edit);
        }

        Audio.Pcm mix(Project project) throws IOException {
            int frames = Audio.stepFrame(project.bars * 16, project.tempo, project.swing);
            float[] mix = new float[frames * 2];
            Map<String, Audio.Pcm> padAudio = new HashMap<>();
            if (!project.drumsMuted) {
                for (int pad = 0; pad < 16; pad++) {
                    if (project.steps[pad] == 0) continue;
                    String soundId = project.pads[pad];
                    Audio.Pcm sound = padAudio.get(soundId);
                    if (sound == null) {
                        sound = sound(project, soundId);
                        // Sequence one-shots up to two seconds to leave headroom for dense patterns.
                        int maxSamples = sound.rate * sound.channels * 2;
                        if (sound.samples.length > maxSamples) {
                            int edge = sound.rate / 125;
                            short[] samples = java.util.Arrays.copyOf(sound.samples, maxSamples);
                            for (int frame = 0; frame < edge; frame++) {
                                int index = maxSamples - (frame + 1) * sound.channels;
                                for (int channel = 0; channel < sound.channels; channel++) {
                                    samples[index + channel] = Audio.sample(
                                            samples[index + channel] * (frame / (double) edge));
                                }
                            }
                            sound = new Audio.Pcm(sound.rate, sound.channels, samples);
                        }
                        padAudio.put(soundId, sound);
                    }
                    for (int step = 0; step < project.bars * 16; step++) {
                        if ((project.steps[pad] & (1 << (step % 16))) != 0) {
                            float level = (step % 4 == 0) ? .64f : .49f;
                            Audio.layer(mix, sound, Audio.stepFrame(step, project.tempo, project.swing),
                                    Audio.RATE * 2, level, level);
                        }
                    }
                }
            }
            for (Region r : project.regions) {
                if (r.muted) continue;
                Audio.Pcm source = sound(project, r.clip);
                int offset = Audio.stepFrame(r.bar * 16, project.tempo, project.swing);
                float volume = r.volume / 100f;
                Audio.layer(mix, source, offset, frames - offset,
                        volume * (1 - Math.max(0, r.pan) / 100f),
                        volume * (1 - Math.max(0, -r.pan) / 100f));
            }
            return Audio.finish(mix);
        }

        interface Writer { void write(OutputStream stream) throws IOException; }

        static void writeAtomic(AtomicFile file, Writer writer) throws IOException {
            FileOutputStream out = file.startWrite();
            try {
                writer.write(out);
                out.getFD().sync();
                file.finishWrite(out);
            } catch (IOException | RuntimeException error) {
                file.failWrite(out);
                throw error;
            }
        }
    }
}
