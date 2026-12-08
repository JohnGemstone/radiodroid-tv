package net.programmierecke.radiodroid2;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.preference.PreferenceManager;

import net.programmierecke.radiodroid2.service.PlayerService;
import net.programmierecke.radiodroid2.service.PlayerServiceUtil;
import net.programmierecke.radiodroid2.station.DataRadioStation;
import net.programmierecke.radiodroid2.station.live.StreamLiveInfo;
import net.programmierecke.radiodroid2.visualizer.MilkDropMoods;
import net.programmierecke.radiodroid2.visualizer.MilkDropVisualizer;
import net.programmierecke.radiodroid2.visualizer.VisualizerView;

/**
 * In-app screensaver: a full-screen music visualiser with the station and track on top.
 * {@link ActivityMain} starts it after a configurable idle time while something is playing;
 * any ordinary key press or touch closes it again. The visualiser is either one of the simple
 * built-in looks ({@link VisualizerView}) or MilkDrop presets ({@link MilkDropVisualizer}).
 */
public class ScreensaverActivity extends AppCompatActivity {
    public static final String PREF_ENABLED = "screensaver_enabled";
    public static final String PREF_DELAY = "screensaver_delay";
    public static final String PREF_KEEP_SCREEN_ON = "screensaver_keep_screen_on";
    public static final String PREF_STYLE = "screensaver_style";
    public static final String PREF_MILKDROP_MOOD = "screensaver_milkdrop_mood";

    private static final String TAG = "ScreensaverActivity";
    private static final String STYLE_MILKDROP = "milkdrop";

    private static final int DEFAULT_DELAY_SECONDS = 60;
    /** Close this long after playback stops, so the TV can go to its own screensaver or sleep. */
    private static final long CLOSE_WHEN_SILENT_MS = 15_000;
    /** How long the mood strip stays up when the screensaver opens, and after a key press. */
    private static final long MOOD_STRIP_OPENING_MS = 8_000;
    private static final long MOOD_STRIP_MS = 4_000;
    private static final int MOOD_STRIP_DIM = 0x80FFFFFF;
    private static final int MOOD_STRIP_CURRENT = 0xFFFFFFFF;
    /**
     * Holding left or right changes the mood: once when the key starts repeating (about half a
     * second in) and then again every this long while it stays down.
     */
    private static final long MOOD_REPEAT_MS = 1_200;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable closeWhenSilent = this::finish;
    private final Runnable hideMoodStrip = this::hideMoodStrip;

    private VisualizerView visualizer;
    /** The MilkDrop look, when that is the chosen one and this device can run it. */
    @Nullable
    private MilkDropVisualizer milkDrop;
    private String milkDropMood = MilkDropMoods.ALL;
    private TextView moodStrip;
    /** The left/right key that went down here and has not come up yet. */
    private int heldKey = KeyEvent.KEYCODE_UNKNOWN;
    private boolean heldKeyChangedMood = false;
    private long heldKeyMoodChangeTime = 0;
    private ImageView stationIcon;
    private TextView stationName;
    private TextView trackName;

    private boolean sawKeyDown = false;
    private String shownIconUrl = null;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateNowPlaying();
            watchPlayback();
        }
    };

    /** Whether the screensaver is switched on. Defaults to on for TVs and off elsewhere. */
    public static boolean isEnabled(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(PREF_ENABLED, Utils.isRunningOnTV(context));
    }

    /** Idle time before the screensaver starts. */
    public static long getDelayMs(Context context) {
        final String value = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_DELAY, String.valueOf(DEFAULT_DELAY_SECONDS));
        int seconds = DEFAULT_DELAY_SECONDS;
        try {
            seconds = Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
        }
        return Math.max(5, seconds) * 1000L;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_screensaver);

        visualizer = findViewById(R.id.screensaver_visualizer);
        stationIcon = findViewById(R.id.screensaver_station_icon);
        stationName = findViewById(R.id.screensaver_station_name);
        trackName = findViewById(R.id.screensaver_track_name);

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);

        if (prefs.getBoolean(PREF_KEEP_SCREEN_ON, true)) {
            // Stops the TV's own screensaver and sleep timer while the visualiser is showing.
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        moodStrip = findViewById(R.id.screensaver_mood_strip);

        final String style = prefs.getString(PREF_STYLE, "cycle");
        if (STYLE_MILKDROP.equals(style)) {
            milkDropMood = MilkDropMoods.valid(
                    prefs.getString(PREF_MILKDROP_MOOD, MilkDropMoods.ALL));
            milkDrop = createMilkDrop(milkDropMood);
        }
        if (milkDrop != null) {
            // The engine draws into its own surface, underneath the text.
            final FrameLayout root = findViewById(R.id.screensaver_root);
            root.addView(milkDrop.getView(), 0, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            visualizer.setVisibility(View.GONE);
            if (savedInstanceState == null) {
                showMoodStrip(MOOD_STRIP_OPENING_MS, true);
            }
        } else {
            visualizer.setStyle(parseStyle(style));
        }

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        final WindowInsetsControllerCompat insets =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        insets.hide(WindowInsetsCompat.Type.systemBars());
        insets.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    /** @return the MilkDrop look, or null if this device cannot run it (the simple looks are used instead) */
    @Nullable
    private MilkDropVisualizer createMilkDrop(String mood) {
        if (!MilkDropVisualizer.isSupported(this)) {
            Log.w(TAG, "MilkDrop needs an ARM device with OpenGL ES 3; using the built-in looks");
            return null;
        }
        try {
            return new MilkDropVisualizer(this, mood);
        } catch (LinkageError | RuntimeException e) {
            Log.e(TAG, "MilkDrop could not start; using the built-in looks", e);
            return null;
        }
    }

    /**
     * Left and right while MilkDrop is showing: a short press steps to the previous or next
     * preset of the mood in use, holding the key down moves to the previous or next mood.
     */
    private void onMilkDropKey(KeyEvent event) {
        final int key = event.getKeyCode();
        final boolean right = key == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                heldKey = key;
                heldKeyChangedMood = false;
            } else if (key == heldKey && (!heldKeyChangedMood
                    || event.getEventTime() - heldKeyMoodChangeTime >= MOOD_REPEAT_MS)) {
                // The key is repeating, so it is being held.
                heldKeyChangedMood = true;
                heldKeyMoodChangeTime = event.getEventTime();
                changeMilkDropMood(right);
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP && key == heldKey) {
            // Only a press that started here, and that was not a hold, changes the preset.
            heldKey = KeyEvent.KEYCODE_UNKNOWN;
            if (!heldKeyChangedMood) {
                if (right) {
                    milkDrop.nextPreset();
                } else {
                    milkDrop.previousPreset();
                }
            }
        }
    }

    private void changeMilkDropMood(boolean forward) {
        milkDropMood = forward
                ? MilkDropMoods.next(milkDropMood) : MilkDropMoods.previous(milkDropMood);
        // Remembered, so the next time the screensaver opens it is still this mood.
        PreferenceManager.getDefaultSharedPreferences(this).edit()
                .putString(PREF_MILKDROP_MOOD, milkDropMood).apply();
        milkDrop.setMood(milkDropMood);
        showMoodStrip(MOOD_STRIP_MS, false);
    }

    /**
     * Shows "All presets · Chill · Normal · Intense" with the mood in use picked out.
     *
     * @param withHint add a line saying what left and right do
     */
    private void showMoodStrip(long durationMs, boolean withHint) {
        // Same order as MilkDropMoods steps through them.
        final int[] labels = {
                R.string.screensaver_mood_all, R.string.screensaver_mood_chill,
                R.string.screensaver_mood_normal, R.string.screensaver_mood_intense};
        final int current = MilkDropMoods.indexOf(milkDropMood);
        final SpannableStringBuilder text = new SpannableStringBuilder();
        for (int i = 0; i < labels.length; i++) {
            if (i > 0) {
                text.append("    ·    ");
            }
            final int start = text.length();
            text.append(getString(labels[i]));
            if (i == current) {
                text.setSpan(new ForegroundColorSpan(MOOD_STRIP_CURRENT), start, text.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (withHint) {
            text.append("\n").append(getString(R.string.screensaver_milkdrop_hint));
        }
        moodStrip.setText(text);

        handler.removeCallbacks(hideMoodStrip);
        moodStrip.animate().cancel();
        moodStrip.setAlpha(1f);
        moodStrip.setVisibility(View.VISIBLE);
        handler.postDelayed(hideMoodStrip, durationMs);
    }

    private void hideMoodStrip() {
        moodStrip.animate().alpha(0f).setDuration(600)
                .withEndAction(() -> moodStrip.setVisibility(View.GONE)).start();
    }

    @Nullable
    private static VisualizerView.Style parseStyle(String value) {
        if ("bars".equals(value)) {
            return VisualizerView.Style.BARS;
        } else if ("radial".equals(value)) {
            return VisualizerView.Style.RADIAL;
        } else if ("wave".equals(value)) {
            return VisualizerView.Style.WAVE;
        }
        return null;
    }

    @Override
    protected void onStart() {
        super.onStart();

        final IntentFilter filter = new IntentFilter();
        filter.addAction(PlayerService.PLAYER_SERVICE_STATE_CHANGE);
        filter.addAction(PlayerService.PLAYER_SERVICE_META_UPDATE);
        filter.addAction(PlayerService.PLAYER_SERVICE_BOUND);
        LocalBroadcastManager.getInstance(this).registerReceiver(receiver, filter);

        if (milkDrop != null) {
            milkDrop.resume();
        } else {
            visualizer.start();
        }
        updateNowPlaying();
        watchPlayback();
    }

    @Override
    protected void onStop() {
        LocalBroadcastManager.getInstance(this).unregisterReceiver(receiver);
        handler.removeCallbacks(closeWhenSilent);
        if (milkDrop != null) {
            milkDrop.pause();
        } else {
            visualizer.stop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(hideMoodStrip);
        if (milkDrop != null) {
            milkDrop.close();
        }
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (milkDrop != null) {
            milkDrop.onTrimMemory(level);
        }
    }

    private void watchPlayback() {
        handler.removeCallbacks(closeWhenSilent);
        if (!PlayerServiceUtil.isPlaying()) {
            handler.postDelayed(closeWhenSilent, CLOSE_WHEN_SILENT_MS);
        }
    }

    private void updateNowPlaying() {
        final DataRadioStation station = PlayerServiceUtil.getCurrentStation();
        final StreamLiveInfo liveInfo = PlayerServiceUtil.getMetadataLive();

        stationName.setText(station != null ? station.Name : getString(R.string.app_name));

        final String title = liveInfo.getTitle();
        trackName.setText(title);
        trackName.setVisibility(TextUtils.isEmpty(title) ? View.GONE : View.VISIBLE);

        final String iconUrl = station != null && station.hasIcon() ? station.IconUrl : null;
        if (iconUrl == null) {
            shownIconUrl = null;
            stationIcon.setImageResource(R.drawable.ic_launcher);
        } else if (!iconUrl.equals(shownIconUrl)) {
            shownIconUrl = iconUrl;
            PlayerServiceUtil.getStationIcon(stationIcon, iconUrl);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        switch (event.getKeyCode()) {
            // Keys that should keep working without closing the visualiser.
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
                return super.dispatchKeyEvent(event);
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    PlayerServiceUtil.skipToNext();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    PlayerServiceUtil.skipToPrevious();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (milkDrop == null) {
                    return closeOnKey(event);
                }
                onMilkDropKey(event);
                return true;
            default:
                return closeOnKey(event);
        }
    }

    /**
     * Any other key closes the screensaver. Close on release, and only for a press that started
     * here, so the key does not also act on the screen underneath.
     */
    private boolean closeOnKey(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            sawKeyDown = true;
        } else if (event.getAction() == KeyEvent.ACTION_UP && sawKeyDown) {
            finish();
        }
        return true;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            finish();
        }
        return true;
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }
}
