package studio.rico;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.sound.midi.*;

public final class FinishingMidiTest {
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("MIDI event mismatch");
    }

    public static void main(String[] args) throws Exception {
        String[] pads = new String[16];
        for (int i = 0; i < 16; i++) pads[i] = "kit:" + i;
        pads[1] = "user-recording";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FinishingMidi.write(out, 125, 45, 2, pads, new FinishingMidi.Pattern() {
            public int mask(int bar, int pad) {
                if (bar == 0 && pad == 0) return 1;
                if (bar == 0 && pad == 1) return 2;
                if (bar == 1 && pad == 15) return 0x8000;
                return 0;
            }
            public int velocity(int bar, int pad, int step) { return 60 + step; }
        });
        Sequence sequence = MidiSystem.getSequence(new ByteArrayInputStream(out.toByteArray()));
        require(sequence.getDivisionType() == Sequence.PPQ && sequence.getResolution() == 480);
        require(sequence.getTickLength() == 3840 && sequence.getMicrosecondLength() == 3840000);
        int[][] expected = {{0,9,36,60}, {174,9,36,61}, {3774,0,45,75}};
        int on = 0, off = 0;
        for (int i = 0; i < sequence.getTracks()[0].size(); i++) {
            MidiEvent event = sequence.getTracks()[0].get(i);
            if (!(event.getMessage() instanceof ShortMessage)) continue;
            ShortMessage msg = (ShortMessage) event.getMessage();
            if (msg.getCommand() == ShortMessage.NOTE_ON) {
                int[] reference = expected[on++];
                require(event.getTick() == reference[0] && msg.getChannel() == reference[1]
                        && msg.getData1() == reference[2] && msg.getData2() == reference[3]);
            } else if (msg.getCommand() == ShortMessage.NOTE_OFF) {
                int[] reference = expected[off++];
                require(event.getTick() == reference[0] + 24 && msg.getChannel() == reference[1]
                        && msg.getData1() == reference[2]);
            }
        }
        require(on == 3 && off == 3);
        System.out.println("MIDI timing, swung hits, velocities, channels, bar variations and duration verified.");
    }
}
