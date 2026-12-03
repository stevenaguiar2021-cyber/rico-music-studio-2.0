package studio.rico;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaCodec;
import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

public final class FinishingFlacTest {
    public static void main(String[] args) throws Exception {
        File folder = new File(args[0]);
        Audio.Pcm original;
        try (FileInputStream in = new FileInputStream(new File(folder, "android-mix.wav"))) {
            original = Audio.read(in);
        }
        File encoded = new File(folder, "android-mix.flac");
        try (FileOutputStream out = new FileOutputStream(encoded)) {
            FinishingFlac.write(out, original);
        }
        MediaExtractor reader = new MediaExtractor();
        try {
            reader.setDataSource(encoded.getPath());
            MediaFormat format = reader.getTrackFormat(0);
            if (!MediaFormat.MIMETYPE_AUDIO_FLAC.equals(format.getString(MediaFormat.KEY_MIME))
                    || format.getInteger(MediaFormat.KEY_SAMPLE_RATE) != original.rate
                    || format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) != original.channels)
                throw new AssertionError("Unexpected FLAC container format");
            reader.selectTrack(0);
            MediaCodec decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC);
            try {
                decoder.configure(format, null, null, 0);
                decoder.start();
                compare(reader, decoder, original);
            } finally {
                decoder.release();
            }
        } finally {
            reader.release();
        }
        System.out.println("Android FLAC decoded bit-for-bit to " + original.frames() + " stereo frames.");
    }

    private static void compare(MediaExtractor reader, MediaCodec decoder, Audio.Pcm original) throws Exception {
        boolean inputDone = false;
        int samples = 0;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long deadline = SystemClock.elapsedRealtime() + 90000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!inputDone) {
                int i = decoder.dequeueInputBuffer(0);
                if (i >= 0) {
                    ByteBuffer buffer = decoder.getInputBuffer(i);
                    int n = reader.readSampleData(buffer, 0);
                    inputDone = n < 0;
                    decoder.queueInputBuffer(i, 0, Math.max(0, n), Math.max(0, reader.getSampleTime()),
                            inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    if (!inputDone) reader.advance();
                }
            }
            int i = decoder.dequeueOutputBuffer(info, 2000);
            if (i < 0) continue;
            if (info.size != 0) {
                ByteBuffer buffer = decoder.getOutputBuffer(i);
                buffer.position(info.offset).limit(info.offset + info.size);
                ShortBuffer shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                while (shorts.hasRemaining()) {
                    if (samples >= original.samples.length || original.samples[samples] != shorts.get())
                        throw new AssertionError("FLAC sample mismatch at " + samples);
                    samples++;
                }
            }
            decoder.releaseOutputBuffer(i, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                if (samples != original.samples.length) throw new AssertionError("Truncated FLAC");
                return;
            }
        }
        throw new AssertionError("FLAC verification timeout");
    }
}
