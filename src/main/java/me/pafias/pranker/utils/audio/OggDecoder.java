package me.pafias.pranker.utils.audio;

import com.jcraft.jogg.Packet;
import com.jcraft.jogg.Page;
import com.jcraft.jogg.StreamState;
import com.jcraft.jogg.SyncState;
import com.jcraft.jorbis.Block;
import com.jcraft.jorbis.Comment;
import com.jcraft.jorbis.DspState;
import com.jcraft.jorbis.Info;

import java.io.IOException;
import java.io.InputStream;

/**
 * Decodes Ogg Vorbis audio into 48kHz mono 16-bit PCM (the format Simple Voice Chat expects).
 */
public final class OggDecoder {

    public static final int TARGET_SAMPLE_RATE = 48000;
    private static final int BUFFER_SIZE = 4096;

    private OggDecoder() {
    }

    public static short[] decode(InputStream in) throws IOException {
        final SyncState oy = new SyncState();
        final StreamState os = new StreamState();
        final Page og = new Page();
        final Packet op = new Packet();
        final Info vi = new Info();
        final Comment vc = new Comment();
        final DspState vd = new DspState();
        final Block vb = new Block(vd);

        try {
            oy.init();

            // First page + header packet
            int index = oy.buffer(BUFFER_SIZE);
            int bytes = in.read(oy.data, index, BUFFER_SIZE);
            oy.wrote(Math.max(bytes, 0));
            if (oy.pageout(og) != 1)
                throw new IOException("Input is not an Ogg bitstream");

            os.init(og.serialno());
            vi.init();
            vc.init();
            if (os.pagein(og) < 0 || os.packetout(op) != 1 || vi.synthesis_headerin(vc, op) < 0)
                throw new IOException("Input does not contain Vorbis audio data");

            // Remaining two header packets (comments + codebooks)
            int headers = 0;
            while (headers < 2) {
                while (headers < 2) {
                    int result = oy.pageout(og);
                    if (result == 0) break;
                    if (result == 1) {
                        os.pagein(og);
                        while (headers < 2) {
                            result = os.packetout(op);
                            if (result == 0) break;
                            if (result == -1) throw new IOException("Corrupt secondary Vorbis header");
                            vi.synthesis_headerin(vc, op);
                            headers++;
                        }
                    }
                }
                index = oy.buffer(BUFFER_SIZE);
                bytes = in.read(oy.data, index, BUFFER_SIZE);
                if (bytes <= 0 && headers < 2)
                    throw new IOException("End of file before finding all Vorbis headers");
                oy.wrote(Math.max(bytes, 0));
            }

            vd.synthesis_init(vi);
            vb.init(vd);

            final int channels = vi.channels;
            final float[][][] pcmHolder = new float[1][][];
            final int[] pcmIndex = new int[channels];
            float[] mono = new float[vi.rate * 10];
            int monoLength = 0;

            boolean eos = false;
            while (!eos) {
                while (!eos) {
                    int result = oy.pageout(og);
                    if (result == 0) break;
                    if (result == -1) continue; // missing or corrupt data, skip
                    os.pagein(og);
                    while (true) {
                        result = os.packetout(op);
                        if (result == 0) break;
                        if (result == -1) continue;
                        if (vb.synthesis(op) == 0)
                            vd.synthesis_blockin(vb);
                        int samples;
                        while ((samples = vd.synthesis_pcmout(pcmHolder, pcmIndex)) > 0) {
                            final float[][] pcm = pcmHolder[0];
                            if (monoLength + samples > mono.length) {
                                final float[] grown = new float[Math.max(mono.length * 2, monoLength + samples)];
                                System.arraycopy(mono, 0, grown, 0, monoLength);
                                mono = grown;
                            }
                            for (int i = 0; i < samples; i++) {
                                float sum = 0;
                                for (int c = 0; c < channels; c++)
                                    sum += pcm[c][pcmIndex[c] + i];
                                mono[monoLength++] = sum / channels;
                            }
                            vd.synthesis_read(samples);
                        }
                    }
                    if (og.eos() != 0) eos = true;
                }
                if (!eos) {
                    index = oy.buffer(BUFFER_SIZE);
                    bytes = in.read(oy.data, index, BUFFER_SIZE);
                    if (bytes <= 0) eos = true;
                    else oy.wrote(bytes);
                }
            }

            return resample(mono, monoLength, vi.rate);
        } finally {
            os.clear();
            vb.clear();
            vd.clear();
            vi.clear();
            oy.clear();
            in.close();
        }
    }

    /**
     * Linear-interpolation resample to {@link #TARGET_SAMPLE_RATE} and conversion to 16-bit.
     */
    private static short[] resample(float[] in, int length, int sourceRate) {
        if (length == 0) return new short[0];
        final double ratio = (double) sourceRate / TARGET_SAMPLE_RATE;
        final int outLength = (int) (length / ratio);
        final short[] out = new short[outLength];
        for (int i = 0; i < outLength; i++) {
            final double pos = i * ratio;
            final int i0 = (int) pos;
            final int i1 = Math.min(i0 + 1, length - 1);
            final double frac = pos - i0;
            final double sample = in[i0] + (in[i1] - in[i0]) * frac;
            out[i] = (short) Math.round(Math.max(-1.0, Math.min(1.0, sample)) * Short.MAX_VALUE);
        }
        return out;
    }

}
