package net.programmierecke.radiodroid2.visualizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import androidx.media3.common.C;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

class VisualizerAudioTest {
    private static final int SAMPLE_RATE = 44100;

    private static float[] sine(float frequency, float amplitude) {
        final float[] samples = new float[SpectrumAnalyzer.FFT_SIZE];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = amplitude * (float) Math.sin(2 * Math.PI * frequency * i / SAMPLE_RATE);
        }
        return samples;
    }

    private static int loudestBand(float[] levels) {
        int best = 0;
        for (int i = 1; i < levels.length; i++) {
            if (levels[i] > levels[best]) {
                best = i;
            }
        }
        return best;
    }

    @Test
    void toneLandsInTheBandThatContainsIt() {
        final SpectrumAnalyzer analyzer = new SpectrumAnalyzer(56);
        final float[] levels = new float[56];

        for (float frequency : new float[]{60f, 440f, 1000f, 5000f, 12000f}) {
            analyzer.analyze(sine(frequency, 0.5f), SAMPLE_RATE, levels);
            final float centre = analyzer.getBandCentre(loudestBand(levels));
            // Bands are about 11 % wide; allow the neighbouring band either side.
            assertTrue(centre > frequency * 0.75f && centre < frequency * 1.33f,
                    frequency + " Hz showed up in the band centred on " + centre + " Hz");
        }
    }

    @Test
    void silenceIsEmptyAndLouderIsTaller() {
        final SpectrumAnalyzer analyzer = new SpectrumAnalyzer(56);
        final float[] silent = new float[56];
        final float[] quiet = new float[56];
        final float[] loud = new float[56];

        analyzer.analyze(new float[SpectrumAnalyzer.FFT_SIZE], SAMPLE_RATE, silent);
        analyzer.analyze(sine(1000f, 0.05f), SAMPLE_RATE, quiet);
        analyzer.analyze(sine(1000f, 0.8f), SAMPLE_RATE, loud);

        for (float level : silent) {
            assertEquals(0f, level, 0f);
        }
        final int band = loudestBand(loud);
        assertTrue(quiet[band] > 0f);
        assertTrue(loud[band] > quiet[band]);
    }

    @Test
    void tapDownmixesStereoAndOnlyCapturesWhenActive() {
        final AudioTap tap = new AudioTap();
        tap.flush(SAMPLE_RATE, 2, C.ENCODING_PCM_16BIT);

        final ByteBuffer pcm = ByteBuffer.allocate(4 * 4).order(ByteOrder.nativeOrder());
        // Four stereo frames: left +16384, right 0  ->  mono +0.25
        for (int i = 0; i < 4; i++) {
            pcm.putShort((short) 16384).putShort((short) 0);
        }
        pcm.flip();

        tap.handleBuffer(pcm.asReadOnlyBuffer());
        assertEquals(0, tap.getWritePosition(), "nothing is captured while inactive");

        tap.setActive(true);
        tap.handleBuffer(pcm.asReadOnlyBuffer());
        assertEquals(4, tap.getWritePosition());
        assertEquals(16, pcm.remaining(), "the player's buffer must be left untouched");

        final float[] out = new float[6];
        tap.read(out, 4);
        // Two positions before the start of the stream read as silence, then the four frames.
        assertEquals(0f, out[0], 0f);
        assertEquals(0f, out[1], 0f);
        for (int i = 2; i < 6; i++) {
            assertEquals(0.25f, out[i], 1e-4f);
        }
    }

    @Test
    void tapKeepsOnlyTheMostRecentAudio() {
        final AudioTap tap = new AudioTap();
        final float[] block = new float[AudioTap.CAPACITY];
        java.util.Arrays.fill(block, 0.1f);
        tap.writeMono(block);
        java.util.Arrays.fill(block, 0.2f);
        tap.writeMono(java.util.Arrays.copyOf(block, 100));

        final float[] out = new float[200];
        tap.read(out, tap.getWritePosition());
        assertEquals(0.1f, out[0], 1e-6f);
        assertEquals(0.1f, out[99], 1e-6f);
        assertEquals(0.2f, out[100], 1e-6f);
        assertEquals(0.2f, out[199], 1e-6f);

        // Audio that has already been overwritten reads back as silence, not as stale data.
        tap.read(out, 150);
        assertEquals(0f, out[0], 0f);
    }

    @Test
    void cursorTrailsTheNewestAudioByTheOutputLatency() {
        final AudioTap tap = new AudioTap();
        tap.flush(SAMPLE_RATE, 1, C.ENCODING_PCM_16BIT);
        final AudibleCursor cursor = new AudibleCursor(tap);

        assertFalse(cursor.advance(0.016f, System.nanoTime()), "no audio yet");

        tap.writeMono(new float[SAMPLE_RATE]);
        assertTrue(cursor.advance(0.016f, System.nanoTime()));
        final long behind = tap.getWritePosition() - cursor.getPosition();
        assertEquals(AudibleCursor.OUTPUT_LATENCY_SECONDS * SAMPLE_RATE, behind, 2f);

        // Between bursts from the player the cursor keeps moving at the playback rate.
        final long before = cursor.getPosition();
        assertTrue(cursor.advance(0.02f, System.nanoTime()));
        final long moved = cursor.getPosition() - before;
        assertTrue(moved > 0 && moved <= 0.02f * SAMPLE_RATE + 1, "moved " + moved + " samples");

        // ...and gives up once the player has been quiet for a while.
        assertFalse(cursor.advance(0.016f, System.nanoTime() + 2 * AudibleCursor.STALE_NANOS));
    }

    @Test
    void waveformEncoderCentresSilenceAndLiftsQuietAudioOnlySoFar() {
        final WaveformEncoder encoder = new WaveformEncoder();
        final byte[] out = new byte[4];

        encoder.encode(new float[4], out, 0.033f);
        for (byte b : out) {
            assertEquals(128, b & 0xFF);
        }

        // Very quiet audio is turned up, but by no more than MAX_GAIN.
        encoder.encode(new float[]{0.01f, -0.01f, 0f, 0.01f}, out, 0.033f);
        assertEquals(128 + Math.round(0.01f * WaveformEncoder.MAX_GAIN * 128f), out[0] & 0xFF);
        assertEquals(128 - Math.round(0.01f * WaveformEncoder.MAX_GAIN * 128f), out[1] & 0xFF);

        // Full-scale audio uses the whole range without wrapping round.
        encoder.encode(new float[]{1f, -1f, 0.5f, 0f}, out, 0.033f);
        assertTrue((out[0] & 0xFF) >= 254, "peak was " + (out[0] & 0xFF));
        assertTrue((out[1] & 0xFF) <= 2, "trough was " + (out[1] & 0xFF));
        assertEquals(128, out[3] & 0xFF);

        // Right after a loud moment a quiet one stays quiet (the gain recovers over seconds).
        encoder.encode(new float[]{0.01f, 0f, 0f, 0f}, out, 0.033f);
        assertTrue((out[0] & 0xFF) <= 130, "quiet sample became " + (out[0] & 0xFF));

        // Out-of-range input is clipped, not wrapped.
        encoder.encode(new float[]{3f, -3f, 0f, 0f}, out, 0.033f);
        encoder.encode(new float[]{9f, -9f, 0f, 0f}, out, 0.033f);
        assertTrue((out[0] & 0xFF) >= 254);
        assertTrue((out[1] & 0xFF) <= 2);
    }

    @Test
    void frameRateCapPicksTheNearestDivisionOfTheRefreshRate() {
        assertEquals(2, MilkDropVisualizer.frameDivisor(60f, 30));
        assertEquals(1, MilkDropVisualizer.frameDivisor(60f, 60));
        assertEquals(2, MilkDropVisualizer.frameDivisor(50f, 30));
        assertEquals(4, MilkDropVisualizer.frameDivisor(120f, 30));
        assertEquals(1, MilkDropVisualizer.frameDivisor(30f, 30));
    }

    @Test
    void moodsStepRoundInACircleAndUnknownOnesMeanAllPresets() {
        String mood = MilkDropMoods.ALL;
        final String[] forward = {MilkDropMoods.CHILL, MilkDropMoods.NORMAL,
                MilkDropMoods.INTENSE, MilkDropMoods.ALL};
        for (String expected : forward) {
            mood = MilkDropMoods.next(mood);
            assertEquals(expected, mood);
        }
        final String[] backward = {MilkDropMoods.INTENSE, MilkDropMoods.NORMAL,
                MilkDropMoods.CHILL, MilkDropMoods.ALL};
        for (String expected : backward) {
            mood = MilkDropMoods.previous(mood);
            assertEquals(expected, mood);
        }

        assertEquals(4, MilkDropMoods.count());
        assertEquals(1, MilkDropMoods.indexOf(MilkDropMoods.CHILL));
        assertEquals(MilkDropMoods.CHILL, MilkDropMoods.valid("chill"));
        assertEquals(MilkDropMoods.ALL, MilkDropMoods.valid("jazz"));
        assertEquals(MilkDropMoods.ALL, MilkDropMoods.valid(null));
        assertEquals(MilkDropMoods.CHILL, MilkDropMoods.next("jazz"));
    }
}
