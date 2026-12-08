package net.programmierecke.radiodroid2.visualizer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * Full-screen music visualiser drawn from the audio the app is currently playing
 * (see {@link AudioTap}). Three looks are available; with {@link #setStyle(Style)} set to
 * {@code null} the view rotates through them.
 */
public class VisualizerView extends View {
    public enum Style {BARS, RADIAL, WAVE}

    private static final int BANDS = 56;
    private static final float CYCLE_SECONDS = 180f;
    private static final float FADE_SECONDS = 0.8f;
    private static final int WAVE_POINTS = 480;

    private final AudioTap tap = AudioTap.getInstance();
    private final AudibleCursor cursor = new AudibleCursor(tap);
    private final SpectrumAnalyzer analyzer = new SpectrumAnalyzer(BANDS);

    private final float[] samples = new float[SpectrumAnalyzer.FFT_SIZE];
    private final float[] raw = new float[BANDS];
    private final float[] levels = new float[BANDS];
    private final float[] peaks = new float[BANDS];
    private final float[] spokeCos = new float[BANDS * 2];
    private final float[] spokeSin = new float[BANDS * 2];
    private final float[] hsv = new float[]{0f, 0.72f, 1f};

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path wavePath = new Path();

    private boolean running = false;
    private boolean cycle = true;
    private Style style = Style.BARS;
    private float styleSeconds = 0f;
    /** 1 = fully visible. Dips to 0 and back while switching looks. */
    private float fade = 1f;
    private boolean fadingOut = false;

    private long lastFrameNanos = 0;
    private float gain = 0.6f;
    private float waveGain = 1f;
    private float bass = 0f;
    private float hue = 200f;
    private float clock = 0f;
    private boolean live = false;

    public VisualizerView(Context context) {
        this(context, null);
    }

    public VisualizerView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        final int spokes = BANDS * 2;
        for (int i = 0; i < spokes; i++) {
            final double angle = -Math.PI / 2 + (i + 0.5) * 2 * Math.PI / spokes;
            spokeCos[i] = (float) Math.cos(angle);
            spokeSin[i] = (float) Math.sin(angle);
        }
    }

    /** @param style the look to show, or {@code null} to rotate through all of them */
    public void setStyle(@Nullable Style style) {
        cycle = style == null;
        if (style != null) {
            this.style = style;
        }
        styleSeconds = 0f;
        fade = 1f;
        fadingOut = false;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        lastFrameNanos = 0;
        cursor.reset();
        tap.setActive(true);
        postInvalidateOnAnimation();
    }

    public void stop() {
        running = false;
        tap.setActive(false);
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        final long now = System.nanoTime();
        final float dt = lastFrameNanos == 0 ? 1f / 60f : Math.min(0.1f, (now - lastFrameNanos) / 1e9f);
        lastFrameNanos = now;

        update(dt, now);

        final int w = getWidth();
        final int h = getHeight();
        if (w > 0 && h > 0) {
            switch (style) {
                case RADIAL:
                    drawRadial(canvas, w, h);
                    break;
                case WAVE:
                    drawWave(canvas, w, h);
                    break;
                case BARS:
                default:
                    drawBars(canvas, w, h);
                    break;
            }
        }

        if (running) {
            postInvalidateOnAnimation();
        }
    }

    private void update(float dt, long now) {
        clock += dt;
        hue = (hue + dt * 6f) % 360f;

        // With no fresh audio for a while, fall back to a slow idle animation.
        live = cursor.advance(dt, now);

        if (live) {
            tap.read(samples, cursor.getPosition());
            analyzer.analyze(samples, tap.getSampleRate(), raw);
        } else {
            // Nothing to analyse (paused, buffering, or a player we cannot tap): breathe gently.
            for (int i = 0; i < samples.length; i++) {
                samples[i] = 0.25f * (float) Math.sin(clock * 1.3 + i * (2 * Math.PI / samples.length) * 2);
            }
            for (int i = 0; i < BANDS; i++) {
                raw[i] = gain * (0.16f + 0.10f * (float) Math.sin(clock * 0.9 + i * 0.22));
            }
        }

        // Automatic gain: quiet and loud stations should both fill the picture.
        float max = 0f;
        for (int i = 0; i < BANDS; i++) {
            max = Math.max(max, raw[i]);
        }
        gain = Math.max(0.35f, Math.max(max, gain - 0.05f * dt));
        final float scale = 0.95f / gain;

        float bassSum = 0f;
        for (int i = 0; i < BANDS; i++) {
            float target = Math.min(1f, raw[i] * scale);
            target = target * target * (3f - 2f * target) * 0.35f + target * 0.65f;
            if (target > levels[i]) {
                levels[i] += (target - levels[i]) * Math.min(1f, dt * 28f);
            } else {
                levels[i] = Math.max(target, levels[i] - dt * 1.5f);
            }
            if (levels[i] >= peaks[i]) {
                peaks[i] = levels[i];
            } else {
                peaks[i] = Math.max(levels[i], peaks[i] - dt * 0.35f);
            }
            if (i < 7) {
                bassSum += levels[i];
            }
        }
        final float bassNow = bassSum / 7f;
        bass += (bassNow - bass) * Math.min(1f, dt * (bassNow > bass ? 24f : 6f));

        float waveMax = 0.02f;
        for (float s : samples) {
            waveMax = Math.max(waveMax, Math.abs(s));
        }
        final float wantedWaveGain = Math.min(8f, 0.9f / waveMax);
        waveGain += (wantedWaveGain - waveGain) * Math.min(1f, dt * (wantedWaveGain < waveGain ? 20f : 0.8f));

        if (cycle) {
            styleSeconds += dt;
            if (!fadingOut && fade >= 1f && styleSeconds > CYCLE_SECONDS) {
                fadingOut = true;
            }
            if (fadingOut) {
                fade -= dt / FADE_SECONDS;
                if (fade <= 0f) {
                    fade = 0f;
                    fadingOut = false;
                    styleSeconds = 0f;
                    final Style[] all = Style.values();
                    style = all[(style.ordinal() + 1) % all.length];
                }
            } else if (fade < 1f) {
                fade = Math.min(1f, fade + dt / FADE_SECONDS);
            }
        }
    }

    private int colour(float hueDegrees, float value, int alpha) {
        hsv[0] = ((hueDegrees % 360f) + 360f) % 360f;
        hsv[2] = value;
        return Color.HSVToColor(Math.round(alpha * fade), hsv);
    }

    private void drawBars(Canvas canvas, int w, int h) {
        final float left = w * 0.08f;
        final float right = w * 0.92f;
        final float baseline = h * 0.80f;
        final float maxHeight = h * 0.50f;
        final float slot = (right - left) / BANDS;
        final float barWidth = slot * 0.70f;
        final float radius = barWidth * 0.25f;
        final float minHeight = Math.max(2f, h * 0.004f);
        final float capHeight = Math.max(2f, h * 0.005f);

        for (int i = 0; i < BANDS; i++) {
            final float x = left + i * slot + (slot - barWidth) / 2f;
            final float barHeight = Math.max(minHeight, levels[i] * maxHeight);
            final float barHue = hue + i * (150f / BANDS);

            fillPaint.setColor(colour(barHue, 1f, 255));
            rect.set(x, baseline - barHeight, x + barWidth, baseline);
            canvas.drawRoundRect(rect, radius, radius, fillPaint);

            // Soft reflection under the baseline.
            fillPaint.setColor(colour(barHue, 1f, 46));
            rect.set(x, baseline + capHeight * 2f, x + barWidth, baseline + capHeight * 2f + barHeight * 0.28f);
            canvas.drawRoundRect(rect, radius, radius, fillPaint);

            // Falling peak marker.
            final float peakY = baseline - Math.max(minHeight, peaks[i] * maxHeight) - capHeight * 2.5f;
            fillPaint.setColor(colour(barHue, 1f, 200));
            rect.set(x, peakY, x + barWidth, peakY + capHeight);
            canvas.drawRect(rect, fillPaint);
        }
    }

    private void drawRadial(Canvas canvas, int w, int h) {
        final float cx = w / 2f;
        final float cy = h * 0.55f;
        final float inner = h * 0.16f * (1f + bass * 0.14f);
        final float maxLength = h * 0.24f;
        final int spokes = BANDS * 2;
        final float thickness = (float) (2 * Math.PI * inner / spokes) * 0.55f;

        strokePaint.setStrokeWidth(thickness);
        for (int i = 0; i < spokes; i++) {
            final int band = i < BANDS ? i : spokes - 1 - i;
            final float length = Math.max(thickness * 0.5f, levels[band] * maxLength);
            strokePaint.setColor(colour(hue + band * (200f / BANDS), 1f, 255));
            canvas.drawLine(cx + spokeCos[i] * inner, cy + spokeSin[i] * inner,
                    cx + spokeCos[i] * (inner + length), cy + spokeSin[i] * (inner + length), strokePaint);
        }

        strokePaint.setStrokeWidth(Math.max(2f, h * 0.004f));
        strokePaint.setColor(colour(hue + 40f, 1f, 150));
        canvas.drawCircle(cx, cy, inner - thickness * 1.6f, strokePaint);
        fillPaint.setColor(colour(hue + 40f, 1f, Math.round(18 + 70 * bass)));
        canvas.drawCircle(cx, cy, (inner - thickness * 1.6f) * (0.55f + 0.35f * bass), fillPaint);
    }

    private void drawWave(Canvas canvas, int w, int h) {
        final float cy = h * 0.56f;
        final float amplitude = h * 0.24f;
        final float left = w * 0.05f;
        final float right = w * 0.95f;

        // Start on a rising zero crossing so the trace holds still instead of crawling sideways.
        final int span = samples.length / 2;
        int start = 0;
        if (live) {
            for (int i = 1; i < span; i++) {
                if (samples[i - 1] <= 0f && samples[i] > 0f) {
                    start = i;
                    break;
                }
            }
        }

        wavePath.rewind();
        for (int p = 0; p <= WAVE_POINTS; p++) {
            final float position = (float) p / WAVE_POINTS;
            final float index = start + position * (span - 1);
            final int i0 = (int) index;
            final int i1 = Math.min(samples.length - 1, i0 + 1);
            final float frac = index - i0;
            float value = (samples[i0] * (1f - frac) + samples[i1] * frac) * waveGain;
            value = Math.max(-1.15f, Math.min(1.15f, value));
            // Taper the ends so the trace meets the screen edges cleanly.
            final float taper = (float) Math.sin(Math.PI * position);
            final float x = left + position * (right - left);
            final float y = cy - value * amplitude * (0.25f + 0.75f * taper);
            if (p == 0) {
                wavePath.moveTo(x, y);
            } else {
                wavePath.lineTo(x, y);
            }
        }

        final float thin = Math.max(3f, h * 0.0045f);
        strokePaint.setStrokeWidth(thin * 5f);
        strokePaint.setColor(colour(hue, 1f, 46));
        canvas.drawPath(wavePath, strokePaint);
        strokePaint.setStrokeWidth(thin * 2.4f);
        strokePaint.setColor(colour(hue + 20f, 1f, 90));
        canvas.drawPath(wavePath, strokePaint);
        strokePaint.setStrokeWidth(thin);
        strokePaint.setColor(colour(hue + 40f, 1f, 255));
        canvas.drawPath(wavePath, strokePaint);

        // A low row of bars keeps some sense of the spectrum under the trace.
        final float baseline = h * 0.93f;
        final float slot = (right - left) / BANDS;
        for (int i = 0; i < BANDS; i++) {
            final float x = left + i * slot + slot * 0.2f;
            final float barHeight = Math.max(2f, levels[i] * h * 0.07f);
            fillPaint.setColor(colour(hue + i * (150f / BANDS), 1f, 110));
            canvas.drawRect(x, baseline - barHeight, x + slot * 0.6f, baseline, fillPaint);
        }
    }
}
