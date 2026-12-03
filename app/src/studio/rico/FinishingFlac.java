package studio.rico;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Encodes PCM16 using the device's FLAC codec and writes a native FLAC stream. */
final class FinishingFlac {
    static void write(OutputStream stream, Audio.Pcm pcm) throws IOException {
        MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, pcm.rate, pcm.channels);
        format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
        format.setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5);
        MediaCodec encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC);
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();
            encode(encoder, stream, pcm);
        } finally {
            encoder.release();
        }
    }

    private static void encode(MediaCodec encoder, OutputStream stream, Audio.Pcm pcm) throws IOException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean sentEnd = false, wroteHeader = false;
        int offset = 0;
        byte[] scratch = new byte[32768];
        long lastProgress = SystemClock.elapsedRealtime();
        while (true) {
            if (!sentEnd) {
                int input = encoder.dequeueInputBuffer(0);
                if (input >= 0) {
                    ByteBuffer buffer = encoder.getInputBuffer(input);
                    if (buffer == null) throw new IOException("FLAC encoder has no input buffer.");
                    buffer.clear();
                    buffer.order(ByteOrder.LITTLE_ENDIAN);
                    int count = Math.min(buffer.remaining() / (2 * pcm.channels) * pcm.channels,
                            pcm.samples.length - offset);
                    sentEnd = offset == pcm.samples.length;
                    if (!sentEnd && count == 0) throw new IOException("FLAC input buffer is too small.");
                    buffer.asShortBuffer().put(pcm.samples, offset, count);
                    long timeUs = (long) (offset / pcm.channels) * 1_000_000 / pcm.rate;
                    encoder.queueInputBuffer(input, 0, count * 2, timeUs,
                            sentEnd ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    offset += count;
                    lastProgress = SystemClock.elapsedRealtime();
                }
            }
            int output = encoder.dequeueOutputBuffer(info, 2000);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !wroteHeader) {
                ByteBuffer config = encoder.getOutputFormat().getByteBuffer("csd-0");
                if (config != null) {
                    header(stream, config.duplicate(), pcm.frames());
                    wroteHeader = true;
                }
            } else if (output >= 0) {
                try {
                    if (info.size > 0) {
                        ByteBuffer encoded = encoder.getOutputBuffer(output);
                        if (encoded == null) throw new IOException("FLAC encoder lost its output buffer.");
                        encoded.position(info.offset).limit(info.offset + info.size);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            if (!wroteHeader) {
                                header(stream, encoded, pcm.frames());
                                wroteHeader = true;
                            }
                        } else {
                            if (!wroteHeader) throw new IOException("FLAC encoder omitted stream information.");
                            while (encoded.hasRemaining()) {
                                int n = Math.min(encoded.remaining(), scratch.length);
                                encoded.get(scratch, 0, n);
                                stream.write(scratch, 0, n);
                            }
                        }
                    }
                } finally {
                    encoder.releaseOutputBuffer(output, false);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    if (!wroteHeader) throw new IOException("FLAC encoder returned an empty file.");
                    return;
                }
                lastProgress = SystemClock.elapsedRealtime();
            }
            if (SystemClock.elapsedRealtime() - lastProgress > 15000) throw new IOException("FLAC encoder timed out.");
        }
    }

    // Android's encoder can provide native metadata or the bare 34-byte STREAMINFO block.
    private static void header(OutputStream stream, ByteBuffer config, int frames) throws IOException {
        config.order(ByteOrder.BIG_ENDIAN);
        if (config.remaining() != 34) {
            if (config.remaining() < 42 || config.getInt() != 0x664c6143 ||
                    (config.getInt() & 0x7fffffff) != 34) throw new IOException("Unsupported FLAC codec header.");
        }
        byte[] streamInfo = new byte[34];
        config.get(streamInfo);
        // The streaming encoder starts with an unknown length. The renderer already knows it.
        streamInfo[13] &= (byte) 0xf0;
        streamInfo[14] = (byte) (frames >>> 24);
        streamInfo[15] = (byte) (frames >>> 16);
        streamInfo[16] = (byte) (frames >>> 8);
        streamInfo[17] = (byte) frames;
        stream.write(new byte[]{'f', 'L', 'a', 'C', (byte) 0x80, 0, 0, 34});
        stream.write(streamInfo);
    }
}
