package net.programmierecke.radiodroid2.visualizer;

/**
 * Turns a window of mono samples into a small number of logarithmically spaced frequency bands
 * with levels between 0 and 1, ready to be drawn as bars.
 */
public final class SpectrumAnalyzer {
    public static final int FFT_SIZE = 2048;

    private static final float MIN_FREQUENCY = 40f;
    private static final float MAX_FREQUENCY = 16000f;
    /** Level (dB below full scale) that maps to an empty bar. */
    private static final float FLOOR_DB = -66f;
    /** Lift applied per octave above 100 Hz, because music carries far less energy up there. */
    private static final float TILT_DB_PER_OCTAVE = 3.5f;

    private final int bandCount;
    private final float[] window = new float[FFT_SIZE];
    private final float[] real = new float[FFT_SIZE];
    private final float[] imag = new float[FFT_SIZE];
    private final float[] cos = new float[FFT_SIZE / 2];
    private final float[] sin = new float[FFT_SIZE / 2];
    private final int[] bitReverse = new int[FFT_SIZE];
    private final float[] bandFrequencies;

    public SpectrumAnalyzer(int bandCount) {
        this.bandCount = bandCount;
        this.bandFrequencies = new float[bandCount + 1];

        for (int i = 0; i < FFT_SIZE; i++) {
            window[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (FFT_SIZE - 1)));
        }
        for (int i = 0; i < FFT_SIZE / 2; i++) {
            cos[i] = (float) Math.cos(-2.0 * Math.PI * i / FFT_SIZE);
            sin[i] = (float) Math.sin(-2.0 * Math.PI * i / FFT_SIZE);
        }
        final int bits = Integer.numberOfTrailingZeros(FFT_SIZE);
        for (int i = 0; i < FFT_SIZE; i++) {
            bitReverse[i] = Integer.reverse(i) >>> (32 - bits);
        }
        final double ratio = Math.pow(MAX_FREQUENCY / MIN_FREQUENCY, 1.0 / bandCount);
        for (int i = 0; i <= bandCount; i++) {
            bandFrequencies[i] = (float) (MIN_FREQUENCY * Math.pow(ratio, i));
        }
    }

    public int getBandCount() {
        return bandCount;
    }

    /** Centre frequency of a band in Hz. */
    public float getBandCentre(int band) {
        return (float) Math.sqrt(bandFrequencies[band] * bandFrequencies[band + 1]);
    }

    /**
     * @param samples    exactly {@link #FFT_SIZE} mono samples in the range -1..1
     * @param sampleRate sample rate of {@code samples} in Hz
     * @param out        receives one level (0..1) per band
     */
    public void analyze(float[] samples, int sampleRate, float[] out) {
        for (int i = 0; i < FFT_SIZE; i++) {
            real[bitReverse[i]] = samples[i] * window[i];
        }
        java.util.Arrays.fill(imag, 0f);

        for (int size = 2; size <= FFT_SIZE; size <<= 1) {
            final int half = size >> 1;
            final int step = FFT_SIZE / size;
            for (int start = 0; start < FFT_SIZE; start += size) {
                for (int k = 0, t = 0; k < half; k++, t += step) {
                    final int a = start + k;
                    final int b = a + half;
                    final float wr = cos[t];
                    final float wi = sin[t];
                    final float xr = real[b] * wr - imag[b] * wi;
                    final float xi = real[b] * wi + imag[b] * wr;
                    real[b] = real[a] - xr;
                    imag[b] = imag[a] - xi;
                    real[a] += xr;
                    imag[a] += xi;
                }
            }
        }

        final float binWidth = (float) sampleRate / FFT_SIZE;
        final int maxBin = FFT_SIZE / 2 - 1;
        // A full-scale sine through a Hann window peaks at FFT_SIZE / 4.
        final float norm = 4f / FFT_SIZE;

        for (int band = 0; band < bandCount; band++) {
            final float lowBin = bandFrequencies[band] / binWidth;
            final float highBin = bandFrequencies[band + 1] / binWidth;
            float magnitude;
            final int first = (int) Math.ceil(lowBin);
            final int last = (int) Math.floor(highBin);
            if (first > last) {
                // Band is narrower than one bin (low frequencies): interpolate between neighbours.
                final float centre = (lowBin + highBin) / 2f;
                final int i0 = Math.min(maxBin, Math.max(1, (int) Math.floor(centre)));
                final int i1 = Math.min(maxBin, i0 + 1);
                final float frac = Math.min(1f, Math.max(0f, centre - i0));
                magnitude = magnitudeAt(i0) * (1f - frac) + magnitudeAt(i1) * frac;
            } else {
                magnitude = 0f;
                for (int i = Math.max(1, first); i <= Math.min(maxBin, last); i++) {
                    magnitude = Math.max(magnitude, magnitudeAt(i));
                }
            }

            final float amplitude = magnitude * norm;
            float db = amplitude > 1e-9f ? (float) (20.0 * Math.log10(amplitude)) : -180f;
            final float centreFrequency = getBandCentre(band);
            if (centreFrequency > 100f) {
                db += TILT_DB_PER_OCTAVE * (float) (Math.log(centreFrequency / 100f) / Math.log(2.0));
            }
            final float level = (db - FLOOR_DB) / -FLOOR_DB;
            out[band] = level < 0f ? 0f : Math.min(level, 1.5f);
        }
    }

    private float magnitudeAt(int bin) {
        return (float) Math.sqrt(real[bin] * real[bin] + imag[bin] * imag[bin]);
    }
}
