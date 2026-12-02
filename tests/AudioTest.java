package studio.rico;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class AudioTest {
    private static int assertions;
    private static void check(boolean condition, String description) {
        assertions++;
        if (!condition) throw new AssertionError(description);
    }

    private static byte[] wav(Audio.Pcm input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Audio.write(out, input);
        return out.toByteArray();
    }

    private static byte[] extensiblePcm(byte[] canonical, int channels) {
        ByteBuffer wav = ByteBuffer.allocate(canonical.length + 24).order(ByteOrder.LITTLE_ENDIAN);
        wav.put(canonical, 0, 36);
        wav.putInt(4, wav.capacity() - 8);
        wav.putInt(16, 40);
        wav.putShort(20, (short) 0xfffe);
        wav.putShort((short) 22);
        wav.putShort((short) 16);
        wav.putInt(channels == 1 ? 4 : 3);
        wav.put(new byte[]{1, 0, 0, 0, 0, 0, 16, 0, (byte) 0x80, 0, 0, (byte) 0xaa, 0, 0x38, (byte) 0x9b, 0x71});
        wav.put(canonical, 36, canonical.length - 36);
        return wav.array();
    }

    private static void rejected(byte[] data, String description) throws IOException {
        boolean rejected = false;
        try {
            Audio.read(new ByteArrayInputStream(data));
        } catch (IOException error) {
            rejected = true;
        }
        check(rejected, description);
    }

    public static void main(String[] args) throws IOException {
        Audio.Pcm original = new Audio.Pcm(44100, 2, new short[]{1, 2, 3, 4, 5, 6, 7, 8});
        byte[] encoded = wav(original);
        Audio.Pcm decoded = Audio.read(new ByteArrayInputStream(encoded));
        check(decoded.rate == 44100 && decoded.channels == 2, "WAV rate and channels round trip");
        check(Arrays.equals(original.samples, decoded.samples), "WAV samples round trip");
        for (int i = 0; i < encoded.length; i++) {
            rejected(Arrays.copyOf(encoded, i), "truncated WAV at byte " + i);
        }
        byte[] tooLarge = encoded.clone();
        Arrays.fill(tooLarge, 4, 8, (byte) 0xff);
        rejected(tooLarge, "unsigned RIFF length above bounds");
        byte[] compressed = encoded.clone();
        compressed[20] = 3;
        rejected(compressed, "non-PCM format");
        byte[] trailingTruncated = Arrays.copyOf(encoded, encoded.length + 8);
        trailingTruncated[4] += 12;
        trailingTruncated[encoded.length + 4] = 4;
        rejected(trailingTruncated, "missing bytes in trailing metadata");
        byte[] splitFrame = encoded.clone();
        splitFrame[40]--;
        rejected(splitFrame, "data block with incomplete stereo frame");

        byte[] extended = extensiblePcm(encoded, 2);
        Audio.Pcm extendedStereo = Audio.read(new ByteArrayInputStream(extended));
        check(Arrays.equals(extendedStereo.samples, original.samples) && extendedStereo.channels == 2,
                "editor-exported extensible PCM keeps both channels");
        byte[] mono = wav(new Audio.Pcm(48000, 1, new short[]{4, -9}));
        check(Audio.read(new ByteArrayInputStream(extensiblePcm(mono, 1))).channels == 1,
                "extensible mono imports");
        byte[] nonPcmSubtype = extended.clone();
        nonPcmSubtype[44] = 3;
        rejected(nonPcmSubtype, "extensible float subtype");
        byte[] invalidExtension = extended.clone();
        invalidExtension[36] = 23;
        rejected(invalidExtension, "extension exceeding chunk size");
        byte[] invalidBits = extended.clone();
        invalidBits[38] = 17;
        rejected(invalidBits, "invalid extensible precision");

        Audio.Edit edit = new Audio.Edit();
        edit.from = 250;
        edit.to = 750;
        edit.reverse = true;
        Audio.Pcm changed = Audio.edit(original, edit);
        check(Arrays.equals(changed.samples, new short[]{5, 6, 3, 4}), "trim and reverse keep channels");
        check(Arrays.equals(original.samples, new short[]{1, 2, 3, 4, 5, 6, 7, 8}), "source unchanged");
        edit.fade = true;
        check(Arrays.equals(Audio.edit(original, edit).samples, new short[4]), "fade removes edge discontinuity");
        edit.fade = false;
        edit.speed = 50;
        check(Audio.edit(original, edit).frames() == 4, "speed changes length");
        edit.normalize = true;
        check(Audio.edit(original, edit).samples[1] == 29000, "normalization peak");
        check(Audio.stepFrame(16, 120, 60) == 96000, "bar timing at 120 BPM");
        check(Audio.stepFrame(1, 120, 50) == 9000 && Audio.stepFrame(2, 120, 50) == 12000,
                "swing delays odd steps only");
        check(Audio.stepFrame(127, 137, 0) == Math.round(127 * 720000.0 / 137),
                "absolute scheduling avoids cumulative rounding drift");
        float[] gain = {40000, -40000, 1, -1};
        check(Arrays.equals(Audio.finish(gain).samples, new short[]{29000, -29000, 1, -1}),
                "headroom prevents PCM saturation");
        for (int i = 0; i < Audio.STARTER.length; i++) {
            Audio.Pcm kit = Audio.starter(i);
            check(kit.samples[0] == 0 && kit.samples[kit.samples.length - 1] == 0, "kit endpoint fade");
            check(Arrays.equals(kit.samples, Audio.starter(i).samples), "kit has a reproducible seed");
            int max = 0;
            for (short sample : kit.samples) max = Math.max(max, Math.abs((int) sample));
            check(max > 1000 && max < 30000, "kit peak in range");
        }
        short[] impulse = new short[48000];
        impulse[0] = 24000;
        Audio.Edit echo = new Audio.Edit();
        echo.echo = 100;
        Audio.Pcm wet = Audio.edit(new Audio.Pcm(48000, 1, impulse), echo);
        check(wet.samples[8640] > 9000 && wet.samples[8639] == 0, "180 ms echo timing");
        check(wet.samples[17280] > 1000 && wet.samples[17280] < wet.samples[8640], "delay feedback decays");
        Arrays.fill(impulse, (short) 28000);
        Audio.Edit compressor = new Audio.Edit();
        compressor.compression = 100;
        Audio.Pcm compressedTone = Audio.edit(new Audio.Pcm(48000, 1, impulse), compressor);
        check(compressedTone.samples[10000] < 19000, "linked compressor attenuates a steady loud signal");
        float[] cutoff = new float[2000];
        Audio.layer(cutoff, new Audio.Pcm(48000, 1, impulse), 0, 1000, 1, 1);
        check(cutoff[1998] == 0 && cutoff[0] == 28000, "mix fades a cropped region at the end");
        int frames = Audio.stepFrame(64, 120, 0);
        float[] mix = new float[frames * 2];
        for (int step = 0; step < 64; step += 4) {
            Audio.layer(mix, Audio.starter(0), Audio.stepFrame(step, 120, 0), Audio.RATE, 0.8f, 0.8f);
        }
        Audio.Pcm fixture = Audio.finish(mix);
        check(fixture.frames() == 384000, "eight-second render");
        check(fixture.samples[24] != 0, "beat fixture produces measurable audio");
        Files.write(Path.of(args[0]), wav(fixture));
        System.out.println(assertions + " audio assertions passed.");
    }
}
