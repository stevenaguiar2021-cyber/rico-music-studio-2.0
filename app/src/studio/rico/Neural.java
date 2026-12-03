package studio.rico;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** The child process owns all native inference allocations. Only completed, verified files become models. */
final class Neural {
    static final String MODEL_BASE = "https://huggingface.co/Serveurperso/ACE-Step-1.5-GGUF/resolve/666ac70204440867d8c01ba4b119cc79c95b370a/";
    static final NeuralModel[] MODELS = {
            new NeuralModel("Music model", "acestep-v15-turbo-Q4_K_M.gguf", 1445710272L,
                    "55b4d8514850f3d0f82536f37e99673aaf48df802b5ae5b153eea32a2e2daa5e"),
            new NeuralModel("Text encoder", "Qwen3-Embedding-0.6B-Q8_0.gguf", 784144960L,
                    "972f23255e46adfe744a0eb9a0039f3c63988f65753b0968d776e8b27168c321"),
            new NeuralModel("Audio decoder", "vae-BF16.gguf", 337420928L,
                    "0599862ac5d15cd308e1d2e368373aea6c02e25ebd1737ad4a4562a0901b0ef8")
    };

    final File models;
    private final File executable;
    private final Context context;
    private static final long MIB = 1024L * 1024L;

    Neural(Context context) {
        this.context = context.getApplicationContext();
        models = new File(context.getFilesDir(), "models");
        executable = new File(context.getApplicationInfo().nativeLibraryDir, "librico_synth.so");
    }

    boolean hasEngine() { return executable.canExecute(); }
    boolean installed(NeuralModel model) { return new File(models, model.filename).length() == model.bytes; }

    private static void checkCancel(AtomicBoolean stop) throws IOException {
        if (stop.get()) throw new IOException("Canceled.");
    }

    static final class Recipe {
        final String caption, lyrics, key;
        final int seed, tempo;
        Recipe(String caption, String lyrics, int seed, int tempo, String key) {
            this.caption = caption;
            this.lyrics = lyrics;
            this.seed = seed;
            this.tempo = tempo;
            this.key = key;
        }
    }

    private void checkDevice(boolean starting, int duration) throws IOException {
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        // Workstation high-water mark was 1.8 GiB. Keep headroom above Android's own low-memory threshold.
        long headroomMiB = duration == 6 ? 2304 : duration == 12 ? 3072 : 4096;
        if (memory.lowMemory || (starting && memory.availMem - memory.threshold < headroomMiB * MIB))
            throw new IOException("The neural engine needs more available memory. Close other apps and retry.");
        if (Build.VERSION.SDK_INT >= 29 && context.getSystemService(PowerManager.class).getCurrentThermalStatus()
                >= PowerManager.THERMAL_STATUS_SEVERE)
            throw new IOException("The tablet is hot. Let it cool before generating.");
    }

    Audio.Pcm generate(Recipe recipe, int duration, AtomicBoolean stop,
                       Consumer<String> status) throws Exception {
        if (duration != 6 && duration != 12 && duration != 24) throw new IOException("Unsupported take length.");
        if (!hasEngine()) throw new IOException("This build has no compatible neural engine.");
        for (NeuralModel m : MODELS) if (!installed(m)) throw new IOException("Import " + m.title + " first.");
        checkCancel(stop);
        checkDevice(true, duration);
        File job = Files.createTempDirectory(context.getCacheDir().toPath(), "neural-").toFile();
        Process child = null;
        try {
            JSONObject request = new JSONObject();
            request.put("caption", recipe.caption).put("lyrics", recipe.lyrics.isEmpty() ? "[Instrumental]" : recipe.lyrics);
            request.put("bpm", recipe.tempo).put("duration", duration).put("keyscale", recipe.key).put("timesignature", "4");
            request.put("seed", recipe.seed).put("synth_model", MODELS[0].filename);
            request.put("inference_steps", 8).put("output_format", "wav16");
            File input = new File(job, "draft.json");
            Files.write(input.toPath(), request.toString().getBytes(StandardCharsets.UTF_8));
            ProcessBuilder builder = new ProcessBuilder(executable.toString(), "--models", models.toString(),
                    "--request", input.toString(), "--device", "CPU");
            builder.environment().put("RICO_PARENT_PID", Integer.toString(android.os.Process.myPid()));
            builder.directory(job).redirectErrorStream(true).redirectOutput(new File("/dev/null"));
            long start = SystemClock.elapsedRealtime();
            child = builder.start();
            child.getOutputStream().close();
            long nextReport = 0;
            while (!child.waitFor(1, TimeUnit.SECONDS)) {
                checkCancel(stop);
                checkDevice(false, duration);
                long seconds = (SystemClock.elapsedRealtime() - start) / 1000;
                int limitMinutes = duration == 6 ? 30 : duration == 12 ? 45 : 60;
                if (seconds >= limitMinutes * 60L) throw new IOException("The " + limitMinutes + "-minute generation limit was reached.");
                if (seconds >= nextReport) {
                    status.accept(String.format(Locale.ROOT, "Creating neural draft · %d:%02d elapsed", seconds / 60, seconds % 60));
                    nextReport = seconds + 5;
                }
            }
            checkCancel(stop);
            if (child.exitValue() != 0)
                throw new IOException("The on-device engine stopped (exit " + child.exitValue() + "). Check free memory and model files.");
            Audio.Pcm pcm;
            try (FileInputStream output = new FileInputStream(new File(job, "draft0.wav"))) {
                pcm = Audio.read(output);
            }
            if (pcm.channels == 2 && pcm.rate == 48000 && pcm.frames() == duration * 48000) {
                for (short sample : pcm.samples) {
                    if (sample == 0) continue;
                    long elapsed = (SystemClock.elapsedRealtime() - start) / 1000;
                    String report = duration + " seconds of stereo audio at 48 kHz in " + elapsed + " seconds";
                    File metric = new File(job, "peak-rss-kib");
                    if (metric.length() > 0 && metric.length() <= 32) {
                        String value = new String(Files.readAllBytes(metric.toPath()), StandardCharsets.US_ASCII).trim();
                        if (value.matches("[0-9]{1,12}")) report += " · peak engine memory " + Long.parseLong(value) / 1024 + " MiB";
                    }
                    context.getSharedPreferences("neural", 0).edit().putString("lastRun", report).apply();
                    return pcm;
                }
            }
            throw new IOException("The engine produced an invalid or silent draft.");
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
                child.waitFor();
            }
            File[] files = job.listFiles();
            if (files != null) for (File file : files) file.delete();
            job.delete();
        }
    }
}
