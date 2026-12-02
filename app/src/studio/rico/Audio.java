package studio.rico;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Random;

final class Audio {
    static final int RATE = 48000;
    static final int CLIP_SECONDS = 60;
    static final int MAX_WAV_BYTES = 24_000_000;

    static final class Pcm {
        final int rate;
        final int channels;
        final short[] samples;

        Pcm(int rate, int channels, short[] samples) {
            this.rate = rate;
            this.channels = channels;
            this.samples = samples;
        }

        int frames() { return samples.length / channels; }
    }

    static Pcm read(InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream));
        if (in.readInt() != 0x52494646) throw invalid();
        long remaining = size(in);
        if (remaining < 4 || remaining > MAX_WAV_BYTES || in.readInt() != 0x57415645) throw invalid();
        remaining -= 4;
        int rate = 0;
        int channels = 0;
        Pcm pcm = null;
        while (remaining >= 8) {
            int type = in.readInt();
            long count = size(in);
            long padded = count + (count & 1);
            remaining -= 8;
            if (padded > remaining) throw invalid();
            if (type == 0x666d7420 && rate == 0) {
                if (count < 16) throw invalid();
                int format = le16(in);
                channels = le16(in);
                long hz = size(in);
                long byteRate = size(in);
                int block = le16(in);
                int bits = le16(in);
                if (channels < 1 || channels > 2 || hz < 8000 || hz > 96000 ||
                        block != channels * 2 || bits != 16 || byteRate != hz * block) throw invalid();
                int headerSize = 16;
                if (format == 0xfffe) {
                    readPcmExtension(in, count);
                    headerSize = 40;
                } else if (format != 1) {
                    throw invalid();
                }
                rate = (int) hz;
                skip(in, padded - headerSize);
            } else if (type == 0x64617461 && pcm == null) {
                if (rate == 0 || count < channels * 2 || count % (channels * 2) != 0 ||
                        count > CLIP_SECONDS * (long) rate * 2 * channels) throw invalid();
                short[] samples = new short[(int) count / 2];
                for (int i = 0; i < samples.length; i++) samples[i] = (short) le16(in);
                pcm = new Pcm(rate, channels, samples);
            } else {
                skip(in, padded);
            }
            remaining -= padded;
        }
        if (pcm == null || remaining != 0) throw invalid();
        return pcm;
    }

    private static void readPcmExtension(DataInputStream in, long count) throws IOException {
        if (count < 40) throw invalid();
        int extra = le16(in);
        int validBits = le16(in);
        if (extra < 22 || 18 + extra > count || validBits < 1 || validBits > 16) throw invalid();
        in.readInt(); // Channel mask. Preserve the mono or stereo stream's sample order.
        // KSDATAFORMAT_SUBTYPE_PCM: 00000001-0000-0010-8000-00aa00389b71.
        if (size(in) != 1 || le16(in) != 0 || le16(in) != 0x0010 ||
                in.readLong() != 0x800000aa00389b71L) throw invalid();
    }

    private static void skip(DataInputStream in, long count) throws IOException {
        if (count == 0) return;
        byte[] buffer = new byte[4096];
        while (count > 0) {
            int length = (int) Math.min(buffer.length, count);
            in.readFully(buffer, 0, length);
            count -= length;
        }
    }

    private static IOException invalid() {
        return new IOException("Choose a mono or stereo 16-bit PCM WAV up to 60 seconds.");
    }

    private static long size(DataInputStream in) throws IOException {
        return Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
    }

    private static int le16(DataInputStream in) throws IOException {
        return Short.toUnsignedInt(Short.reverseBytes(in.readShort()));
    }

    static void write(OutputStream stream, Pcm pcm) throws IOException {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
        int bytes = pcm.samples.length * 2;
        out.writeInt(0x52494646);
        out.writeInt(Integer.reverseBytes(36 + bytes));
        out.writeInt(0x57415645);
        out.writeInt(0x666d7420);
        out.writeInt(Integer.reverseBytes(16));
        out.writeShort(Short.reverseBytes((short) 1));
        out.writeShort(Short.reverseBytes((short) pcm.channels));
        out.writeInt(Integer.reverseBytes(pcm.rate));
        out.writeInt(Integer.reverseBytes(pcm.rate * pcm.channels * 2));
        out.writeShort(Short.reverseBytes((short) (pcm.channels * 2)));
        out.writeShort(Short.reverseBytes((short) 16));
        out.writeInt(0x64617461);
        out.writeInt(Integer.reverseBytes(bytes));
        for (short sample : pcm.samples) out.writeShort(Short.reverseBytes(sample));
        out.flush();
    }

    static short sample(double value) {
        return (short) Math.max(-32768, Math.min(32767, Math.round(value)));
    }

    static final class Edit {
        int from = 0;
        int to = 1000;
        int gain = 100;
        int speed = 100;
        boolean reverse;
        boolean fade;
        boolean normalize;
        boolean warm;
        int echo;
        int drive;
        int compression;

        Edit copy() {
            Edit result = new Edit();
            result.from = from;
            result.to = to;
            result.gain = gain;
            result.speed = speed;
            result.reverse = reverse;
            result.fade = fade;
            result.normalize = normalize;
            result.warm = warm;
            result.echo = echo;
            result.drive = drive;
            result.compression = compression;
            return result;
        }
    }

    static Pcm edit(Pcm source, Edit edit) {
        int first = (int) ((long) source.frames() * edit.from / 1000);
        int end = (int) ((long) source.frames() * edit.to / 1000);
        end = Math.max(first + 1, end);
        int frames = end - first;
        int length = (int) Math.min((long) source.rate * CLIP_SECONDS,
                Math.max(1L, (frames * 100L + edit.speed - 1) / edit.speed));
        int channels = source.channels;
        short[] output = new short[length * channels];
        double[] filter = new double[channels];
        double alpha = 1 - Math.exp(-2 * Math.PI * 2500 / source.rate);
        double gain = edit.gain / 100.0;
        if (edit.normalize) {
            int peak = 1;
            for (int i = first * channels; i < end * channels; i++) {
                peak = Math.max(peak, Math.abs((int) source.samples[i]));
            }
            gain *= 29000.0 / peak;
        }
        int fadeFrames = Math.max(1, Math.min(source.rate / 16, length / 2));
        for (int i = 0; i < length; i++) {
            double position = Math.min(frames - 1.0, i * edit.speed / 100.0);
            if (edit.reverse) position = frames - 1.0 - position;
            int index = first + (int) position;
            int next = Math.min(end - 1, index + 1);
            double fraction = position - (int) position;
            double envelope = edit.fade ? Math.min(1, Math.min(i, length - 1 - i) / (double) fadeFrames) : 1;
            for (int c = 0; c < channels; c++) {
                double value = source.samples[index * channels + c] * (1 - fraction) +
                        source.samples[next * channels + c] * fraction;
                if (edit.warm) {
                    filter[c] += alpha * (value - filter[c]);
                    value = 0.25 * value + 0.75 * filter[c];
                }
                output[i * channels + c] = sample(value * gain * envelope);
            }
        }
        if (edit.echo > 0 || edit.drive > 0 || edit.compression > 0) {
            effects(output, source.rate, channels, edit);
        }
        return new Pcm(source.rate, channels, output);
    }

    private static void effects(short[] pcm, int rate, int channels, Edit edit) {
        // Stereo-linked peak envelope, normalized soft saturation, and a short feedback delay.
        float[] delay = edit.echo > 0 ? new float[rate * 18 / 100 * channels] : null;
        double attack = 1 - Math.exp(-1.0 / (rate * .008));
        double release = 1 - Math.exp(-1.0 / (rate * .09));
        double threshold = .45;
        double ratio = 1 + 5 * edit.compression / 100.0;
        double drive = 1 + 4 * edit.drive / 100.0;
        double shape = Math.tanh(drive);
        double echo = .45 * edit.echo / 100.0;
        double envelope = 0;
        int frames = pcm.length / channels;
        int tail = Math.max(1, Math.min(rate / 125, frames / 2));
        for (int frame = 0; frame < frames; frame++) {
            int index = frame * channels;
            double peak = Math.max(Math.abs((int) pcm[index]),
                    Math.abs((int) pcm[index + channels - 1])) / 32768.0;
            envelope += (peak - envelope) * (peak > envelope ? attack : release);
            double gain = envelope > threshold
                    ? (threshold + (envelope - threshold) / ratio) / envelope : 1;
            double tailGain = delay == null ? 1 : Math.min(1, (frames - 1 - frame) / (double) tail);
            for (int channel = 0; channel < channels; channel++) {
                int slot = index + channel;
                double signal = pcm[slot] / 32768.0 * gain;
                if (edit.drive > 0) signal = Math.tanh(signal * drive) / shape;
                if (delay != null) {
                    int tap = slot % delay.length;
                    double delayed = delay[tap];
                    delay[tap] = (float) (signal + delayed * .28);
                    signal = signal * (1 - echo * .5) + delayed * echo;
                }
                pcm[slot] = sample(signal * 32768 * tailGain);
            }
        }
    }

    static final String[] STARTER = {"Kick","Snare","Closed hat","Open hat","Clap","Low tom",
            "High tom","Shaker","Rim","Crash","Percussion","Wood","Bass C","Bass E","Bass G","Bass A"};

    static Pcm starter(int voice) {
        int[] milliseconds = {360,210,65,290,220,275,195,100,95,850,155,120,410,410,410,410};
        double[] tones = {52,175,0,0,0,105,165,0,780,0,370,550,65.41,82.41,98,110};
        double[] noiseLevel = {.03,.8,1,1,1,.08,.06,1,.23,1,.2,.05,0,0,0,0};
        int length = RATE * milliseconds[voice] / 1000;
        short[] samples = new short[length];
        Random random = new Random(2417L + voice);
        double phase = 0;
        double lastNoise = 0;
        for (int i = 0; i < length; i++) {
            double seconds = i / (double) RATE;
            double sweep = voice == 0 ? 104 * Math.exp(-seconds * 43) : 25 * Math.exp(-seconds * 29);
            phase += 2 * Math.PI * (tones[voice] + (voice < 12 ? sweep : 0)) / RATE;
            double noise = random.nextDouble() * 2 - 1;
            double high = (noise - lastNoise) / 2;
            lastNoise = noise;
            if (voice == 4) high *= i < 1600 ? .25 + .75 * Math.pow(Math.cos(i * .014), 6) : .5;
            double tone = Math.sin(phase) + (voice >= 12 ? .2 * Math.sin(phase * 2) : 0);
            double envelope = Math.min(1, i / 90.0) * Math.min(1, (length - 1 - i) / 220.0)
                    * Math.exp(-3.7 * i / length);
            double value = (tone * (1 - noiseLevel[voice]) + high * noiseLevel[voice]) * envelope;
            samples[i] = sample(value * (voice == 0 ? 28500 : 19000));
        }
        return new Pcm(RATE, 1, samples);
    }

    static int stepFrame(int step, int tempo, int swing) {
        return (int) Math.round((step + ((step & 1) == 1 ? swing / 100.0 : 0)) * RATE * 15.0 / tempo);
    }

    static void layer(float[] destination, Pcm source, int offset, int maxFrames, float left, float right) {
        long sourceFrames = (long) source.frames() * RATE / source.rate;
        int frames = (int) Math.min(Math.min(maxFrames, destination.length / 2 - offset), sourceFrames);
        int tail = sourceFrames > frames ? Math.max(1, Math.min(RATE / 125, frames / 2)) : 0;
        for (int i = 0; i < frames; i++) {
            float cutoff = tail == 0 ? 1 : Math.min(1, (frames - 1 - i) / (float) tail);
            long position = (long) i * source.rate;
            int index = (int) (position / RATE);
            int next = Math.min(source.frames() - 1, index + 1);
            float u = (position % RATE) / (float) RATE;
            int slot = (offset + i) * 2;
            int c = source.channels;
            destination[slot] += (source.samples[index * c] * (1 - u) + source.samples[next * c] * u) * left * cutoff;
            destination[slot + 1] += (source.samples[index * c + c - 1] * (1 - u)
                    + source.samples[next * c + c - 1] * u) * right * cutoff;
        }
    }

    static Pcm finish(float[] mix) {
        float peak = 29000;
        for (float value : mix) peak = Math.max(peak, Math.abs(value));
        short[] pcm = new short[mix.length];
        double scale = 29000.0 / peak;
        for (int i = 0; i < mix.length; i++) pcm[i] = sample(mix[i] * scale);
        return new Pcm(RATE, 2, pcm);
    }
}
