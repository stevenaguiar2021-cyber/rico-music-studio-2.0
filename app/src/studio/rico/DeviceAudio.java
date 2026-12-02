package studio.rico;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.SoundPool;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

final class DeviceAudio {
    private static final AudioAttributes MEDIA = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private final File cache;
    private final SoundPool pads;
    private final Map<String, Integer> ids = new HashMap<>();
    private final Set<Integer> ready = new HashSet<>();
    private final Set<Integer> queued = new HashSet<>();
    private final int[] voices = new int[16];
    private int voice;
    private MediaPlayer transport;

    DeviceAudio(Context context) {
        cache = context.getCacheDir();
        pads = new SoundPool.Builder().setMaxStreams(12).setAudioAttributes(MEDIA).build();
        pads.setOnLoadCompleteListener((pool, id, status) -> {
            if (status != 0) {
                ids.values().remove(id);
                queued.remove(id);
                return;
            }
            ready.add(id);
            if (queued.remove(id)) playSound(id);
        });
    }

    static Audio.Pcm record(AtomicBoolean stop) throws IOException {
        int minimum = AudioRecord.getMinBufferSize(Audio.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IOException("48 kHz microphone capture is unavailable on this device.");
        AudioRecord input = new AudioRecord(MediaRecorder.AudioSource.MIC, Audio.RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(4096, minimum * 2));
        try {
            if (input.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Microphone is unavailable.");
            short[] pcm = new short[Audio.RATE * Audio.CLIP_SECONDS];
            int written = 0;
            input.startRecording();
            if (input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Microphone could not start.");
            }
            while (!stop.get() && written < pcm.length) {
                int count = input.read(pcm, written, Math.min(960, pcm.length - written));
                if (count <= 0) throw new IOException("Microphone capture stopped unexpectedly.");
                written += count;
            }
            if (written == 0) throw new IOException("The recording was too short.");
            return new Audio.Pcm(Audio.RATE, 1, Arrays.copyOf(pcm, written));
        } finally {
            if (input.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) input.stop();
            input.release();
        }
    }

    File previewFile() { return new File(cache, "preview.wav"); }
    File padFile(String name) { return new File(cache, "pad-" + name + ".wav"); }

    static void write(File target, Audio.Pcm audio) throws IOException {
        Project.Store.writeAtomic(new AtomicFile(target), out -> Audio.write(out, audio));
    }

    void play(File file, Runnable finished, Runnable failed) throws IOException {
        stopTransport();
        MediaPlayer player = new MediaPlayer();
        transport = player;
        try {
            player.setAudioAttributes(MEDIA);
            try (FileInputStream input = new FileInputStream(file)) {
                player.setDataSource(input.getFD());
            }
            player.setOnPreparedListener(p -> { if (transport == p) p.start(); });
            player.setOnCompletionListener(p -> { if (transport == p) { stopTransport(); finished.run(); } });
            player.setOnErrorListener((p, what, extra) -> {
                if (transport == p) { stopTransport(); failed.run(); }
                return true;
            });
            player.prepareAsync();
        } catch (IOException | RuntimeException e) {
            stopTransport();
            throw e;
        }
    }

    boolean hit(String key) {
        Integer id = ids.get(key);
        if (id == null) return false;
        if (ready.contains(id)) playSound(id);
        else queued.add(id);
        return true;
    }

    void loadPad(String key, File file) throws IOException {
        if (hit(key)) return;
        if (ids.size() >= 32) {
            String first = ids.keySet().iterator().next();
            int old = ids.remove(first);
            ready.remove(old);
            queued.remove(old);
            pads.unload(old);
        }
        try (FileInputStream input = new FileInputStream(file)) {
            int id = pads.load(input.getFD(), 0, file.length(), 1);
            if (id == 0) throw new IOException("The pad sound could not be loaded.");
            ids.put(key, id);
            queued.add(id);
        }
    }

    private void playSound(int id) {
        voices[voice] = pads.play(id, .76f, .76f, 1, 0, 1);
        voice = (voice + 1) % voices.length;
    }

    void stopTransport() {
        if (transport != null) {
            transport.release();
            transport = null;
        }
    }

    void stopAll() {
        stopTransport();
        queued.clear();
        for (int id : voices) if (id != 0) pads.stop(id);
    }

    void close() {
        stopAll();
        pads.release();
    }
}
