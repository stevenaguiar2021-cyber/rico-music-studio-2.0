package studio.rico;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Format 0, 480 ticks per quarter note. Custom samples export as pad triggers. */
final class FinishingMidi {
    private static final int[] GM_DRUMS = {36, 38, 42, 46, 39, 45, 50, 82, 37, 49, 60, 76};
    private static final int[] BASS_NOTES = {36, 40, 43, 45};

    interface Pattern {
        int mask(int bar, int pad);
        int velocity(int bar, int pad, int step);
    }

    static void write(OutputStream output, int tempo, int swing, int bars,
                      String[] pads, Pattern pattern) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream track = new DataOutputStream(bytes);
        int micros = Math.round(60_000_000f / tempo);
        track.write(new byte[]{0, (byte) 0xff, 0x51, 3, (byte) (micros >>> 16),
                (byte) (micros >>> 8), (byte) micros});
        track.write(new byte[]{0, (byte) 0xff, 0x58, 4, 4, 2, 24, 8});
        track.write(new byte[]{0, (byte) 0xc0, 33}); // Fingered electric bass on channel 1.
        int last = 0;
        int[] channel = new int[16], key = new int[16];
        for (int pad = 0; pad < pads.length; pad++) {
            int voice = -1;
            if (pads[pad].startsWith("kit:")) voice = Integer.parseInt(pads[pad].substring(4));
            channel[pad] = voice >= 12 ? 0 : 9;
            key[pad] = voice < 0 ? 35 + pad : voice < 12 ? GM_DRUMS[voice] : BASS_NOTES[voice - 12];
        }
        for (int bar = 0; bar < bars; bar++) {
            for (int step = 0; step < 16; step++) {
                int tick = (bar * 16 + step) * 120 + ((step & 1) == 0 ? 0 : Math.round(120 * swing / 100f));
                for (int press = 0; press < 2; press++) {
                    int eventTick = tick + press * 24;
                    for (int pad = 0; pad < pads.length; pad++) {
                        if ((pattern.mask(bar, pad) & (1 << step)) == 0) continue;
                        variable(track, eventTick - last);
                        last = eventTick;
                        track.writeByte((press == 0 ? 0x90 : 0x80) | channel[pad]);
                        track.writeByte(key[pad]);
                        track.writeByte(press == 0 ? pattern.velocity(bar, pad, step) : 0);
                    }
                }
            }
        }
        variable(track, bars * 1920 - last);
        track.write(new byte[]{(byte) 0xff, 0x2f, 0});
        DataOutputStream file = new DataOutputStream(output);
        file.writeInt(0x4d546864);
        file.writeInt(6);
        file.writeShort(0);
        file.writeShort(1);
        file.writeShort(480);
        file.writeInt(0x4d54726b);
        file.writeInt(bytes.size());
        bytes.writeTo(file);
        file.flush();
    }

    private static void variable(DataOutputStream stream, int value) throws IOException {
        int shift = 0;
        while ((value >>> (shift + 7)) != 0) shift += 7;
        while (shift > 0) {
            stream.writeByte(((value >>> shift) & 127) | 128);
            shift -= 7;
        }
        stream.writeByte(value & 127);
    }
}
