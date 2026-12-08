package net.programmierecke.radiodroid2.visualizer;

/**
 * Packs mono samples into the 8-bit unsigned waveform the projectM engine takes (128 = silence).
 *
 * Eight bits are not many, so a quiet station is turned up to use them. The gain follows the
 * loudest moment of the last several seconds rather than each short window on its own: MilkDrop
 * presets react to how loud a moment is compared with the recent past, and scaling every window
 * to full range would make a quiet passage and a drum hit look the same.
 */
final class WaveformEncoder {
    /** Near-silence is never turned up by more than this. */
    static final float MAX_GAIN = 8f;
    private static final float HEADROOM = 0.99f;
    /** How long the gain takes to come back up after a loud moment. */
    private static final float RELEASE_SECONDS = 10f;

    static final byte SILENCE = (byte) 128;

    private float envelope = 0f;

    /**
     * @param samples mono samples, nominally -1..1
     * @param out     receives one byte per sample
     * @param dt      seconds since the previous call
     */
    void encode(float[] samples, byte[] out, float dt) {
        float peak = 0f;
        for (float sample : samples) {
            peak = Math.max(peak, Math.abs(sample));
        }
        if (peak >= envelope) {
            envelope = peak;
        } else {
            envelope = Math.max(peak, envelope * (float) Math.exp(-dt / RELEASE_SECONDS));
        }

        final float gain = HEADROOM / Math.max(envelope, HEADROOM / MAX_GAIN);
        for (int i = 0; i < samples.length; i++) {
            final int value = Math.round(128f + samples[i] * gain * 128f);
            out[i] = (byte) Math.max(0, Math.min(255, value));
        }
    }
}
