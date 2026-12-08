package net.programmierecke.radiodroid2.visualizer;

import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.util.Arrays;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

import nl.neerdael.projectm.core.DeviceProfile;
import nl.neerdael.projectm.core.DisplayInfo;
import nl.neerdael.projectm.core.ProjectMCore;
import nl.neerdael.projectm.core.ProjectMJNI;
import nl.neerdael.projectm.core.QualityController;
import nl.neerdael.projectm.core.VisualizerRenderer;

/**
 * The "MilkDrop" screensaver look: the projectM engine (from the ProjectM-Android project)
 * playing its bundled MilkDrop presets, driven by the audio the app is playing.
 *
 * The engine draws into its own OpenGL surface. It is fed once per frame with the samples that
 * are audible at that moment (see {@link AudioTap} and {@link AudibleCursor}), and the engine's
 * own {@link QualityController} lowers or raises the render resolution to hold the frame rate.
 * This is wired the way the engine's own apps wire it.
 *
 * Create it on the main thread; {@link #resume()}, {@link #pause()} and {@link #close()} follow
 * the screen it is shown on.
 */
public final class MilkDropVisualizer {
    private static final String TAG = "MilkDropVisualizer";

    private static final int GLES_3 = 0x30000;
    /** The engine takes at most this many samples per frame and keeps only the newest. */
    private static final int WINDOW_SAMPLES = 576;
    /** Seconds each preset stays before the engine blends to the next. */
    private static final int PRESET_SECONDS = 30;

    // The engine is native, process-wide state: it starts with the first MilkDrop screen and
    // stays up, so its compiled shaders survive closing and reopening the screensaver.
    private static boolean engineStarted = false;
    /** Render height the engine settled on last time, so reopening starts there. */
    private static int lastAutoHeight = 0;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioTap tap = AudioTap.getInstance();
    private final DisplayInfo display;
    private final nl.neerdael.projectm.core.VisualizerView view;
    private final QualityController quality;
    private final VisualizerRenderer renderer;
    private final int transitionSeconds;

    private long budgetGeneration = 0;
    private boolean showing = false;
    private boolean closed = false;

    /** The engine ships for ARM only and needs OpenGL ES 3. */
    public static boolean isSupported(Context context) {
        boolean arm = false;
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)) {
                arm = true;
                break;
            }
        }
        final ActivityManager activityManager =
                (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        return arm && activityManager != null
                && activityManager.getDeviceConfigurationInfo().reqGlEsVersion >= GLES_3;
    }

    /**
     * @param mood which presets to play, one of the {@link MilkDropMoods}
     * @throws LinkageError     if the native engine cannot be loaded on this device
     * @throws RuntimeException if the engine cannot be set up
     */
    public MilkDropVisualizer(Context context, String mood) {
        final DeviceProfile profile = DeviceProfile.detect(context);
        display = DisplayInfo.detect(context);
        transitionSeconds = profile.defaultTransitionSeconds();
        startEngine(context.getApplicationContext(), profile);
        // The engine outlives this screen, so say again each time which presets to play.
        ProjectMJNI.setMusicCategory(MilkDropMoods.valid(mood));

        view = new nl.neerdael.projectm.core.VisualizerView(context);

        final int divisor = frameDivisor(display.refreshRate, profile.defaultFrameRateCap());
        quality = new QualityController(display, profile, 0, this::applyRenderHeight);
        quality.setRenderAllocationSettings(0, transitionSeconds);
        quality.setSkipSlowPresets(profile.defaultSkipSlowPresets());
        quality.setTargetFps(display.refreshRate / divisor);
        quality.setMode(0, lastAutoHeight);

        renderer = new VisualizerRenderer(new VisualizerRenderer.BudgetStatsListener() {
            @Override
            public void onFpsSample(float fps) {
                // Only samples tagged with the reviewed render size are used, see below.
            }

            @Override
            public void onBudgetFpsSample(float fps, long generation, int width, int height) {
                main.post(() -> {
                    if (!closed && showing && generation == budgetGeneration
                            && height == quality.currentHeight()
                            && width == display.widthForHeight(height)) {
                        onFrameRate(fps);
                    }
                });
            }

            @Override
            public void onRenderBudgetRequested(long generation) {
                // A new OpenGL context: the engine waits for a render size it may allocate.
                main.post(() -> {
                    if (!closed && generation > budgetGeneration) {
                        budgetGeneration = generation;
                        quality.revalidateForResume(true);
                    }
                });
            }

            @Override
            public void onPresetChanged() {
                main.post(() -> {
                    if (!closed) {
                        quality.onPresetChanged();
                    }
                });
            }
        });

        view.start(new AudioFedRenderer());
        // The view's render mode needs the GL thread that start() creates.
        view.setFrameDivisor(divisor);
        ProjectMJNI.setForceHardCut(false);
    }

    private static synchronized void startEngine(Context app, DeviceProfile profile) {
        if (engineStarted) {
            return;
        }
        // Indexes the presets inside the APK and unpacks the texture pack once, in the background.
        ProjectMCore.init(app);

        final int meshLevel = Math.max(0,
                Math.min(profile.defaultMeshLevel(), DeviceProfile.MESH_SIZES.length - 1));
        final int[] mesh = DeviceProfile.MESH_SIZES[meshLevel];
        ProjectMJNI.setMeshSize(mesh[0], mesh[1]);
        ProjectMJNI.setAutoChange(true);
        ProjectMJNI.setBeatCuts(false);
        ProjectMJNI.setPresetDuration(PRESET_SECONDS);
        // Presets that stay black on this GPU are remembered and not shown again.
        ProjectMJNI.setBlankDetection(true);
        ProjectMJNI.setBackgroundCompile(true);
        ProjectMJNI.setShaderBinaryCache(true);
        ProjectMJNI.setTransitionMode(ProjectMJNI.TRANSITION_AUTO,
                profile.lowerBlendResolutionByDefault());
        engineStarted = true;
        Log.i(TAG, "projectM " + ProjectMJNI.getVersion() + " started");
    }

    /** The refresh rate divided by 1, 2 or 4, whichever comes closest to the wanted frame rate. */
    static int frameDivisor(float refreshRate, int cap) {
        int best = 1;
        float bestDifference = Float.MAX_VALUE;
        for (int divisor : new int[]{1, 2, 4}) {
            final float rate = refreshRate / divisor;
            if (rate < 24f && divisor > 1) {
                continue;
            }
            final float difference = Math.abs(rate - cap);
            if (difference < bestDifference) {
                bestDifference = difference;
                best = divisor;
            }
        }
        return best;
    }

    /** The surface the engine draws into; add it to the screen underneath any text. */
    public View getView() {
        return view;
    }

    public void resume() {
        if (closed || showing) {
            return;
        }
        showing = true;
        quality.revalidateForResume(false);
        view.onResume();
        tap.setActive(true);
    }

    public void pause() {
        if (!showing) {
            return;
        }
        showing = false;
        tap.setActive(false);
        view.onPause();
    }

    /**
     * Stops for good. projectM owns OpenGL objects, so it is released on the GL thread; if that
     * thread is already gone, the next start cleans up instead.
     */
    public void close() {
        if (closed) {
            return;
        }
        pause();
        closed = true;
        main.removeCallbacksAndMessages(null);
        view.queueEvent(renderer::release);
    }

    /**
     * Keeps the engine to one mood's presets ("chill", "normal", "intense") or lets it use all of
     * them. If the preset on screen does not belong to the new mood the engine replaces it at
     * once; otherwise it stays until the next change.
     */
    public void setMood(String mood) {
        ProjectMJNI.setMusicCategory(MilkDropMoods.valid(mood));
    }

    /** Jump straight to the next preset of the mood in use. */
    public void nextPreset() {
        ProjectMJNI.nextPreset(true);
    }

    /** Jump straight back to the preset before this one. */
    public void previousPreset() {
        ProjectMJNI.previousPreset(true);
    }

    /** Forward the screen's {@code onTrimMemory}: the engine shrinks before the system kills things. */
    public void onTrimMemory(int level) {
        if (closed) {
            return;
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            quality.onMemoryPressure(level);
            ProjectMJNI.onMemoryPressure();
        }
    }

    private void onFrameRate(float fps) {
        if (ProjectMJNI.getCompletedRenderBudgetGeneration() != budgetGeneration) {
            return;
        }
        // Resolution changes apply by themselves; only a preset that is too slow for this
        // device even at the lowest resolution is skipped (and remembered as such).
        if (quality.onFpsSample(fps) == QualityController.ACTION_SKIP) {
            ProjectMJNI.skipCurrentPreset();
        }
    }

    /** Called by {@link QualityController}, also while this object is still being constructed. */
    private void applyRenderHeight(int height) {
        if (quality != null && quality.wasLastChangeForMemoryPressure()) {
            ProjectMJNI.onMemoryPressure();
        }
        view.setRenderConfiguration(display.widthForHeight(height), height, 0,
                transitionSeconds, budgetGeneration);
        ProjectMJNI.setForceHardCut(false);
        if (quality != null && quality.isAuto()) {
            lastAutoHeight = quality.autoHeightToRemember();
        }
    }

    /** Hands the engine the audible slice of audio just before it draws each frame. */
    private final class AudioFedRenderer implements GLSurfaceView.Renderer {
        private final float[] window = new float[WINDOW_SAMPLES];
        private final byte[] waveform = new byte[WINDOW_SAMPLES];
        private final AudibleCursor cursor = new AudibleCursor(tap);
        private final WaveformEncoder encoder = new WaveformEncoder();
        private long lastFrameNanos = 0;

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            cursor.reset();
            lastFrameNanos = 0;
            renderer.onSurfaceCreated(gl, config);
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            renderer.onSurfaceChanged(gl, width, height);
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            final long now = System.nanoTime();
            final float dt = lastFrameNanos == 0
                    ? 1f / 30f : Math.min(0.25f, (now - lastFrameNanos) / 1e9f);
            lastFrameNanos = now;

            if (cursor.advance(dt, now)) {
                tap.read(window, cursor.getPosition());
                encoder.encode(window, waveform, dt);
            } else {
                Arrays.fill(waveform, WaveformEncoder.SILENCE);
            }
            ProjectMJNI.addWaveform(waveform, WINDOW_SAMPLES);
            renderer.onDrawFrame(gl);
        }
    }
}
