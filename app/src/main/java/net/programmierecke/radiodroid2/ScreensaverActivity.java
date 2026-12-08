package net.programmierecke.radiodroid2;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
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

    private static final String TAG = "ScreensaverActivity";
    private static final String STYLE_MILKDROP = "milkdrop";

    private static final int DEFAULT_DELAY_SECONDS = 60;
    /** Close this long after playback stops, so the TV can go to its own screensaver or sleep. */
    private static final long CLOSE_WHEN_SILENT_MS = 15_000;
    /** The text swaps corners this often so nothing sits still on the panel. */
    private static final long MOVE_INFO_MS = 90_000;
    /** How long the "left/right change the pattern" hint stays up. */
    private static final long HINT_MS = 8_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable closeWhenSilent = this::finish;
    private final Runnable moveInfo = this::moveInfo;
    private final Runnable hideHint = this::hideHint;

    private VisualizerView visualizer;
    /** The MilkDrop look, when that is the chosen one and this device can run it. */
    @Nullable
    private MilkDropVisualizer milkDrop;
    private View hint;
    private View info;
    private View clock;
    private ImageView stationIcon;
    private TextView stationName;
    private TextView trackName;

    private boolean infoOnLeft = true;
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
        info = findViewById(R.id.screensaver_info);
        clock = findViewById(R.id.screensaver_clock);
        stationIcon = findViewById(R.id.screensaver_station_icon);
        stationName = findViewById(R.id.screensaver_station_name);
        trackName = findViewById(R.id.screensaver_track_name);

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);

        if (prefs.getBoolean(PREF_KEEP_SCREEN_ON, true)) {
            // Stops the TV's own screensaver and sleep timer while the visualiser is showing.
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        hint = findViewById(R.id.screensaver_hint);

        final String style = prefs.getString(PREF_STYLE, "cycle");
        if (STYLE_MILKDROP.equals(style)) {
            milkDrop = createMilkDrop();
        }
        if (milkDrop != null) {
            // The engine draws into its own surface, underneath the text.
            final FrameLayout root = findViewById(R.id.screensaver_root);
            root.addView(milkDrop.getView(), 0, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            visualizer.setVisibility(View.GONE);
            if (savedInstanceState == null) {
                hint.setVisibility(View.VISIBLE);
                handler.postDelayed(hideHint, HINT_MS);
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
    private MilkDropVisualizer createMilkDrop() {
        if (!MilkDropVisualizer.isSupported(this)) {
            Log.w(TAG, "MilkDrop needs an ARM device with OpenGL ES 3; using the built-in looks");
            return null;
        }
        try {
            return new MilkDropVisualizer(this);
        } catch (LinkageError | RuntimeException e) {
            Log.e(TAG, "MilkDrop could not start; using the built-in looks", e);
            return null;
        }
    }

    private void hideHint() {
        hint.animate().alpha(0f).setDuration(600)
                .withEndAction(() -> hint.setVisibility(View.GONE)).start();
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
        handler.postDelayed(moveInfo, MOVE_INFO_MS);
    }

    @Override
    protected void onStop() {
        LocalBroadcastManager.getInstance(this).unregisterReceiver(receiver);
        handler.removeCallbacks(closeWhenSilent);
        handler.removeCallbacks(moveInfo);
        if (milkDrop != null) {
            milkDrop.pause();
        } else {
            visualizer.stop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(hideHint);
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

    /** Fade the text out, swap the station block and the clock between corners, fade back in. */
    private void moveInfo() {
        info.animate().alpha(0f).setDuration(600).start();
        clock.animate().alpha(0f).setDuration(600).withEndAction(() -> {
            infoOnLeft = !infoOnLeft;
            setHorizontalGravity(info, infoOnLeft ? Gravity.START : Gravity.END);
            setHorizontalGravity(clock, infoOnLeft ? Gravity.END : Gravity.START);
            info.animate().alpha(1f).setDuration(600).start();
            clock.animate().alpha(1f).setDuration(600).start();
        }).start();
        handler.postDelayed(moveInfo, MOVE_INFO_MS);
    }

    private static void setHorizontalGravity(View view, int horizontal) {
        final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        params.gravity = Gravity.TOP | horizontal;
        view.setLayoutParams(params);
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
                // With MilkDrop showing, left and right step through its presets.
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        milkDrop.nextPreset();
                    } else {
                        milkDrop.previousPreset();
                    }
                }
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
