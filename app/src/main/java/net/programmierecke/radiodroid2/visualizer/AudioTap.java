package net.programmierecke.radiodroid2.visualizer;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.TeeAudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Receives a copy of the decoded PCM that ExoPlayer is about to play and keeps the most recent
 * couple of seconds as mono samples, so the screensaver visualiser can draw them.
 *
 * The copy happens inside the player (no RECORD_AUDIO permission, no microphone). While nothing
 * is listening ({@link #setActive(boolean)} false) incoming buffers are dropped immediately, so
 * normal playback pays almost nothing for this.
 */
@OptIn(markerClass = UnstableApi.class)
public final class AudioTap implements TeeAudioProcessor.AudioBufferSink {
    /** Ring buffer length in samples. Must be a power of two. About 1.4 s at 48 kHz. */
    static final int CAPACITY = 1 << 16;
    private static final int MASK = CAPACITY - 1;

    private static final AudioTap INSTANCE = new AudioTap();

    public static AudioTap getInstance() {
        return INSTANCE;
    }

    private final Object lock = new Object();
    private final float[] ring = new float[CAPACITY];

    private long writePosition = 0;
    private long lastWriteNanos = 0;

    private volatile boolean active = false;
    private volatile int sampleRate = 44100;
    private volatile int channelCount = 2;
    private volatile int encoding = C.ENCODING_PCM_16BIT;

    AudioTap() {
    }

    /** Turn capturing on while a visualiser is on screen, off otherwise. */
    public void setActive(boolean active) {
        this.active = active;
    }

    public boolean isActive() {
        return active;
    }

    public int getSampleRate() {
        return sampleRate;
    }

    /** Total number of mono samples written since the app started. */
    public long getWritePosition() {
        synchronized (lock) {
            return writePosition;
        }
    }

    /** System.nanoTime() of the most recent write, or 0 if nothing was ever written. */
    public long getLastWriteNanos() {
        synchronized (lock) {
            return lastWriteNanos;
        }
    }

    @Override
    public void flush(int sampleRateHz, int channelCount, int encoding) {
        this.sampleRate = sampleRateHz > 0 ? sampleRateHz : 44100;
        this.channelCount = Math.max(1, channelCount);
        this.encoding = encoding;
    }

    @Override
    public void handleBuffer(ByteBuffer buffer) {
        if (!active) {
            return;
        }

        final int bytesPerSample = bytesPerSample(encoding);
        if (bytesPerSample == 0) {
            return;
        }

        // The buffer handed to us is read-only and shared with the player: work on a duplicate
        // so its position is left alone.
        final ByteBuffer data = buffer.duplicate().order(ByteOrder.nativeOrder());
        final int channels = channelCount;
        final int frameSize = bytesPerSample * channels;
        final int frames = data.remaining() / frameSize;
        if (frames <= 0) {
            return;
        }

        synchronized (lock) {
            long pos = writePosition;
            for (int f = 0; f < frames; f++) {
                float sum = 0f;
                for (int c = 0; c < channels; c++) {
                    sum += readSample(data, encoding);
                }
                ring[(int) (pos & MASK)] = sum / channels;
                pos++;
            }
            writePosition = pos;
            lastWriteNanos = System.nanoTime();
        }
    }

    /**
     * Copies {@code out.length} samples ending at {@code endPosition} (exclusive) into {@code out}.
     * Positions that are not in the buffer (too old, or not written yet) are filled with silence.
     */
    public void read(float[] out, long endPosition) {
        synchronized (lock) {
            final long oldest = Math.max(0, writePosition - CAPACITY);
            long pos = endPosition - out.length;
            for (int i = 0; i < out.length; i++, pos++) {
                out[i] = (pos >= oldest && pos < writePosition) ? ring[(int) (pos & MASK)] : 0f;
            }
        }
    }

    /** Test helper: write mono float samples directly. */
    void writeMono(float[] samples) {
        synchronized (lock) {
            long pos = writePosition;
            for (float s : samples) {
                ring[(int) (pos & MASK)] = s;
                pos++;
            }
            writePosition = pos;
            lastWriteNanos = System.nanoTime();
        }
    }

    private static int bytesPerSample(int encoding) {
        switch (encoding) {
            case C.ENCODING_PCM_8BIT:
                return 1;
            case C.ENCODING_PCM_16BIT:
                return 2;
            case C.ENCODING_PCM_24BIT:
                return 3;
            case C.ENCODING_PCM_32BIT:
            case C.ENCODING_PCM_FLOAT:
                return 4;
            default:
                return 0;
        }
    }

    private static float readSample(ByteBuffer data, int encoding) {
        switch (encoding) {
            case C.ENCODING_PCM_8BIT:
                return ((data.get() & 0xFF) - 128) / 128f;
            case C.ENCODING_PCM_16BIT:
                return data.getShort() / 32768f;
            case C.ENCODING_PCM_24BIT: {
                int b0 = data.get() & 0xFF;
                int b1 = data.get() & 0xFF;
                int b2 = data.get();
                int value = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
                        ? (b2 << 16) | (b1 << 8) | b0
                        : (((byte) b0) << 16) | (b1 << 8) | (b2 & 0xFF);
                return value / 8388608f;
            }
            case C.ENCODING_PCM_32BIT:
                return data.getInt() / 2147483648f;
            case C.ENCODING_PCM_FLOAT:
                return data.getFloat();
            default:
                return 0f;
        }
    }
}
