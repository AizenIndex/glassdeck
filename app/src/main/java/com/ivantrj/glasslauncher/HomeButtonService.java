package com.ivantrj.glasslauncher;

import android.accessibilityservice.AccessibilityService;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Accessibility Service powering:
 *  1. Home button & Amazon launcher redirect back to GlassDeck.
 *  2. Built-in Mouse Cursor toggle (double-press Play/Pause or Home within 450ms,
 *     mapped key, or broadcast) rendered via TYPE_ACCESSIBILITY_OVERLAY.
 *  3. Dual-mode Remote Button Remapper:
 *     - Direct keycode interception (with 6s Capture Mode for RemoteSettingsOverlay)
 *     - Branded button foreground redirect via TYPE_WINDOW_STATE_CHANGED with a
 *       4s intentional-launch bypass and 2s loop-prevention cooldown.
 */
public class HomeButtonService extends AccessibilityService {

    interface KeyCaptureListener {
        void onKeyCaptured(int keyCode);
        void onCaptureCancelled();
        void onCaptureTimedOut();
    }

    static final String ACTION_TOGGLE_CURSOR = "io.github.aizenindex.glassdeck.ACTION_TOGGLE_CURSOR";

    private static final String TAG = "GlassDeckHome";
    private static final String AMAZON_LAUNCHER = "com.amazon.tv.launcher";
    private static final int HOME_COVER_COLOR = 0xFF000000;
    private static final long HOME_COVER_TIMEOUT_MS = 2000L;
    private static final long HOME_DEBOUNCE_MS = 450L;
    private static final int HOME_LAUNCH_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP
            | Intent.FLAG_ACTIVITY_NO_ANIMATION
            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT;
    private static final long NETFLIX_CHECK_FAST_INTERVAL_MS = 80L;
    private static final long NETFLIX_CHECK_FAST_WINDOW_MS = 1500L;
    private static final long NETFLIX_CHECK_SLOW_INTERVAL_MS = 200L;
    private static final long NETFLIX_CHECK_WINDOW_MS = 3500L;
    private static final int MAX_NODE_DEPTH = 12;
    private static final int MAX_NODE_VISITS = 200;
    private static final long DOUBLE_PRESS_WINDOW_MS = 450L;
    private static final long MENU_LONG_PRESS_MS = 450L;
    private static final long REDIRECT_COOLDOWN_MS = 2000L;
    private static final long CAPTURE_TIMEOUT_MS = 6000L;
    private static final long CAPTURE_OK_GRACE_MS = 350L;

    private static volatile HomeButtonService instance;
    private static volatile KeyCaptureListener captureListener;
    private static volatile long captureStartedAtMs;
    private static final Handler staticMain = new Handler(Looper.getMainLooper());
    private static final Runnable captureTimeoutRunnable = () -> {
        KeyCaptureListener l = captureListener;
        if (l != null) {
            captureListener = null;
            l.onCaptureTimedOut();
        }
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Long> lastRedirectAtMs = new HashMap<>();
    private WindowManager windowManager;
    private View homeCoverView;
    private boolean homeCoverVisible;
    private long homeCoverShownAtMs;
    private boolean glassInForeground;
    private boolean glassResumed;
    private boolean glassHasWindowFocus;
    private boolean watchingVeneziaForNetflix;
    private boolean veneziaSessionIntentional;
    private long veneziaOpenedAtMs;
    private long lastNetflixCheckAtMs;
    private String pendingVeneziaNetflixAction;
    private String activeRedirectSource;
    private MouseCursorController cursorController;
    private AudioManager audioManager;
    private BroadcastReceiver commandReceiver;

    private final Runnable homeCoverTimeoutRunnable = this::hideHomeCoverTimeout;
    private final Runnable veneziaNetflixRecheckRunnable = this::runDeferredVeneziaNetflixCheck;

    private long lastLaunch;
    private long lastHomeKeyLaunchAtMs;
    private long lastPlayPauseDownMs;
    private long lastHomeDownMs;
    private long suppressReplayedPlayPauseUntilMs;
    private boolean playPausePairSwallowed;
    private boolean homePairSwallowed;
    private boolean menuLongPressPending;
    private boolean menuLongPressTriggered;

    private final Runnable menuLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (!menuLongPressPending) return;
            menuLongPressPending = false;
            menuLongPressTriggered = true;
            openGlass(true, true);
        }
    };

    private final Runnable singlePlayPauseRunnable = new Runnable() {
        @Override
        public void run() {
            lastPlayPauseDownMs = 0L;
            replaySinglePlayPause();
        }
    };

    private final Runnable clearPlayPauseWindowRunnable = () -> lastPlayPauseDownMs = 0L;
    private final Runnable clearHomeWindowRunnable = () -> lastHomeDownMs = 0L;

    private final Runnable singleHomeRunnable = new Runnable() {
        @Override
        public void run() {
            lastHomeDownMs = 0L;
            if (!glassInForeground && LauncherPrefs.isHideHomeFlashEnabled(HomeButtonService.this)) {
                showHomeCover();
            }
            openGlass(false, false);
        }
    };

    // ---------------------------------------------------------------- static bridge

    static boolean isRunning() {
        return instance != null;
    }

    static void notifyHomeResumed() {
        HomeButtonService svc = instance;
        if (svc != null) {
            svc.glassInForeground = true;
            svc.glassResumed = true;
        }
    }

    static void notifyHomePaused() {
        HomeButtonService svc = instance;
        if (svc != null) {
            svc.glassInForeground = false;
            svc.glassResumed = false;
        }
    }

    static void notifyHomeFocusChanged(boolean hasFocus) {
        HomeButtonService svc = instance;
        if (svc != null) {
            svc.glassHasWindowFocus = hasFocus;
            if (hasFocus) {
                svc.glassInForeground = true;
            }
        }
    }

    static void onHomeFirstFrameDrawn() {
        HomeButtonService svc = instance;
        if (svc != null) {
            svc.hideHomeCoverOnFirstFrame();
        }
    }

    static void toggleCursorNow(Context context) {
        HomeButtonService svc = instance;
        if (svc != null) {
            svc.toggleCursor();
        } else if (context != null) {
            context.sendBroadcast(new Intent(ACTION_TOGGLE_CURSOR).setPackage(context.getPackageName()));
        }
    }

    static void notifySettingsRestored(Context context) {
        HomeButtonService svc = instance;
        if (svc == null) return;
        final Context ctx = context != null ? context.getApplicationContext() : svc;
        staticMain.post(() -> {
            HomeButtonService active = instance;
            if (active == null) return;
            active.lastRedirectAtMs.clear();
            active.main.removeCallbacks(active.menuLongPressRunnable);
            active.menuLongPressPending = false;
            active.menuLongPressTriggered = false;
            active.lastPlayPauseDownMs = 0L;
            active.lastHomeDownMs = 0L;
            active.clearVeneziaNetflixCheck();
            if (!LauncherPrefs.isHideHomeFlashEnabled(ctx)) {
                active.hideHomeCoverImmediate();
            }
            if (!LauncherPrefs.isMouseEnabled(ctx)
                    && active.cursorController != null
                    && active.cursorController.isActive()) {
                active.cursorController.hide();
            }
        });
    }

    static void startKeyCapture(KeyCaptureListener listener) {
        stopKeyCapture(false);
        captureListener = listener;
        captureStartedAtMs = SystemClock.uptimeMillis();
        staticMain.postDelayed(captureTimeoutRunnable, CAPTURE_TIMEOUT_MS);
    }

    static void stopKeyCapture(boolean notifyCancel) {
        staticMain.removeCallbacks(captureTimeoutRunnable);
        KeyCaptureListener l = captureListener;
        captureListener = null;
        if (notifyCancel && l != null) {
            l.onCaptureCancelled();
        }
    }

    static boolean isServiceEnabledInSettings(Context context) {
        if (isRunning()) return true;
        try {
            String enabled = Settings.Secure.getString(
                    context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null || enabled.isEmpty()) return false;
            String flat = new ComponentName(context, HomeButtonService.class).flattenToString();
            String shortFlat = new ComponentName(context, HomeButtonService.class).flattenToShortString();
            return enabled.contains(flat) || enabled.contains(shortFlat);
        } catch (Exception ignored) {
            return false;
        }
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        cursorController = new MouseCursorController(this);
        preAttachHomeCover();

        if (commandReceiver == null) {
            commandReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent != null && ACTION_TOGGLE_CURSOR.equals(intent.getAction())) {
                        toggleCursor();
                    }
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_TOGGLE_CURSOR);
            registerReceiver(commandReceiver, filter);
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        if (instance == this) instance = null;
        main.removeCallbacks(singlePlayPauseRunnable);
        main.removeCallbacks(singleHomeRunnable);
        main.removeCallbacks(clearPlayPauseWindowRunnable);
        main.removeCallbacks(clearHomeWindowRunnable);
        main.removeCallbacks(menuLongPressRunnable);
        main.removeCallbacks(homeCoverTimeoutRunnable);
        main.removeCallbacks(veneziaNetflixRecheckRunnable);
        menuLongPressPending = false;
        menuLongPressTriggered = false;
        clearVeneziaNetflixCheck();
        detachHomeCover();
        if (cursorController != null) {
            cursorController.destroy();
            cursorController = null;
        }
        if (commandReceiver != null) {
            try {
                unregisterReceiver(commandReceiver);
            } catch (Exception ignored) {
            }
            commandReceiver = null;
        }
    }

    private void toggleCursor() {
        if (cursorController != null) {
            cursorController.toggle();
        }
    }

    // ---------------------------------------------------------------- key filtering

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        int action = event.getAction();
        long now = SystemClock.uptimeMillis();

        // 1. Key Capture Mode (from RemoteSettingsOverlay)
        KeyCaptureListener listener = captureListener;
        if (listener != null) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    stopKeyCapture(true);
                }
                return true;
            }
            boolean isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
            if (isOk && (now - captureStartedAtMs) < CAPTURE_OK_GRACE_MS) {
                return true; // swallow the press/release that opened Capture Mode
            }
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                staticMain.removeCallbacks(captureTimeoutRunnable);
                captureListener = null;
                final KeyCaptureListener cb = listener;
                final int captured = keyCode;
                main.post(() -> cb.onKeyCaptured(captured));
            }
            return true;
        }

        boolean mouseEnabled = LauncherPrefs.isMouseEnabled(this);
        String mouseTrigger = LauncherPrefs.getMouseTrigger(this);

        // 2. Allow double-press trigger to exit Cursor Mode cleanly too
        if (cursorController != null && cursorController.isActive()) {
            if (mouseEnabled && LauncherPrefs.MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE.equals(mouseTrigger)
                    && keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                return handlePlayPauseDoublePress(event, now, true);
            }
            if (mouseEnabled && LauncherPrefs.MOUSE_TRIGGER_DOUBLE_HOME.equals(mouseTrigger)
                    && keyCode == KeyEvent.KEYCODE_HOME) {
                return handleHomeDoublePress(event, now, true);
            }
            if (cursorController.handleKeyEvent(event)) {
                return true;
            }
        }

        // 3. Mouse Cursor double-press trigger (when inactive)
        if (mouseEnabled && LauncherPrefs.MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE.equals(mouseTrigger)
                && keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (now < suppressReplayedPlayPauseUntilMs) {
                return false; // let our replayed single Play/Pause pass through
            }
            return handlePlayPauseDoublePress(event, now, false);
        }
        if (mouseEnabled && LauncherPrefs.MOUSE_TRIGGER_DOUBLE_HOME.equals(mouseTrigger)
                && keyCode == KeyEvent.KEYCODE_HOME) {
            return handleHomeDoublePress(event, now, false);
        }

        // 3b. Zero-flash Instant Home via Long-Press Menu (~450ms) inside any app
        if (keyCode == KeyEvent.KEYCODE_MENU
                && LauncherPrefs.isLongPressMenuHomeEnabled(this)
                && (cursorController == null || !cursorController.isActive())
                && !glassInForeground) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.isCanceled()) {
                    menuLongPressPending = false;
                    menuLongPressTriggered = false;
                    main.removeCallbacks(menuLongPressRunnable);
                    return false;
                }
                if (event.getRepeatCount() == 0) {
                    menuLongPressTriggered = false;
                    menuLongPressPending = true;
                    main.removeCallbacks(menuLongPressRunnable);
                    main.postDelayed(menuLongPressRunnable, MENU_LONG_PRESS_MS);
                    return false; // normal short taps pass through with zero delay
                }
                return menuLongPressTriggered;
            }
            if (action == KeyEvent.ACTION_UP || event.isCanceled()) {
                menuLongPressPending = false;
                main.removeCallbacks(menuLongPressRunnable);
                if (menuLongPressTriggered) {
                    menuLongPressTriggered = false;
                    return true;
                }
                return false;
            }
        }

        // 4. Direct keycode remapper (never allow remapping Back so user can't lock out navigation)
        if (LauncherPrefs.isRemapperEnabled(this) && keyCode != KeyEvent.KEYCODE_BACK) {
            String mapped = LauncherPrefs.getKeyMappings(this).get(keyCode);
            if (mapped != null && !mapped.isEmpty()) {
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    executeAction(mapped);
                }
                return true;
            }
            // Intercept KEYCODE_ALL_APPS immediately if the Apps button is remapped
            if (keyCode == KeyEvent.KEYCODE_ALL_APPS) {
                String appsAction = LauncherPrefs.getAppButtonRedirects(this).get(LauncherPrefs.PKG_APPSTORE);
                if (appsAction != null && !appsAction.isEmpty()) {
                    if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        if (LauncherPrefs.ACTION_HOME.equals(appsAction)) {
                            openGlass(true, true);
                        } else {
                            executeAction(appsAction);
                        }
                    }
                    return true;
                }
            }
        }

        // 5. Default Home button redirect to GlassDeck
        if (keyCode == KeyEvent.KEYCODE_HOME) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (!glassInForeground && LauncherPrefs.isHideHomeFlashEnabled(this)) {
                    showHomeCover();
                }
            } else if (action == KeyEvent.ACTION_UP && !event.isCanceled()) {
                if (!glassInForeground && LauncherPrefs.isHideHomeFlashEnabled(this)) {
                    showHomeCover();
                }
                openGlass(false, false);
            }
            return true;
        }

        return false;
    }

    private boolean handlePlayPauseDoublePress(KeyEvent event, long now, boolean cursorActive) {
        int action = event.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() > 0) return true;
            main.removeCallbacks(clearPlayPauseWindowRunnable);
            if (lastPlayPauseDownMs > 0L && (now - lastPlayPauseDownMs) <= DOUBLE_PRESS_WINDOW_MS) {
                main.removeCallbacks(singlePlayPauseRunnable);
                lastPlayPauseDownMs = 0L;
                playPausePairSwallowed = true;
                toggleCursor();
            } else {
                lastPlayPauseDownMs = now;
                playPausePairSwallowed = false;
                main.removeCallbacks(singlePlayPauseRunnable);
                if (!cursorActive) {
                    main.postDelayed(singlePlayPauseRunnable, DOUBLE_PRESS_WINDOW_MS);
                } else {
                    // Clear window after timeout without disrupting active cursor
                    main.postDelayed(clearPlayPauseWindowRunnable, DOUBLE_PRESS_WINDOW_MS);
                }
            }
            return true;
        }
        if (action == KeyEvent.ACTION_UP) {
            if (playPausePairSwallowed) {
                playPausePairSwallowed = false;
            }
            return true;
        }
        return true;
    }

    private boolean handleHomeDoublePress(KeyEvent event, long now, boolean cursorActive) {
        int action = event.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() > 0) return true;
            main.removeCallbacks(clearHomeWindowRunnable);
            if (lastHomeDownMs > 0L && (now - lastHomeDownMs) <= DOUBLE_PRESS_WINDOW_MS) {
                main.removeCallbacks(singleHomeRunnable);
                lastHomeDownMs = 0L;
                homePairSwallowed = true;
                toggleCursor();
            } else {
                lastHomeDownMs = now;
                homePairSwallowed = false;
                main.removeCallbacks(singleHomeRunnable);
                if (!cursorActive) {
                    main.postDelayed(singleHomeRunnable, DOUBLE_PRESS_WINDOW_MS);
                } else {
                    main.postDelayed(clearHomeWindowRunnable, DOUBLE_PRESS_WINDOW_MS);
                }
            }
            return true;
        }
        if (action == KeyEvent.ACTION_UP) {
            if (homePairSwallowed) {
                homePairSwallowed = false;
            }
            return true;
        }
        return true;
    }

    private void replaySinglePlayPause() {
        if (audioManager == null) return;
        try {
            long t = SystemClock.uptimeMillis();
            suppressReplayedPlayPauseUntilMs = t + 250L;
            audioManager.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
            audioManager.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- window events

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int eventType = event.getEventType();
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();

        // Watch Appstore content changes for up to 3.5s (80ms fast polling for first 1.5s, then 200ms)
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (watchingVeneziaForNetflix
                    && !veneziaSessionIntentional
                    && LauncherPrefs.PKG_APPSTORE.equals(pkg)) {
                long now = SystemClock.uptimeMillis();
                long elapsed = now - veneziaOpenedAtMs;
                if (elapsed > NETFLIX_CHECK_WINDOW_MS) {
                    clearVeneziaNetflixCheck();
                    return;
                }
                String netflixAction = pendingVeneziaNetflixAction;
                if (netflixAction != null && !netflixAction.isEmpty()
                        && eventContainsText(event, "netflix")) {
                    clearVeneziaNetflixCheck();
                    triggerRedirectWithCooldown(LauncherPrefs.PKG_NETFLIX, LauncherPrefs.PKG_APPSTORE, netflixAction);
                    return;
                }
                if (now - lastNetflixCheckAtMs >= currentNetflixCheckInterval(now)) {
                    main.removeCallbacks(veneziaNetflixRecheckRunnable);
                    runDeferredVeneziaNetflixCheck();
                }
            }
            return;
        }

        boolean isWindowState = (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        boolean isWindowsChanged = (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED);
        if (!isWindowState && !isWindowsChanged) return;

        // On TYPE_WINDOWS_CHANGED, only react early to AppsGridLauncherActivity and Amazon Home
        if (isWindowsChanged) {
            CharSequence cls = event.getClassName();
            if (AMAZON_LAUNCHER.equals(pkg) && !isAmazonSettingsClass(cls) && isAmazonHomeClass(cls)) {
                handleAmazonHomeAppeared();
                return;
            }
            if (LauncherPrefs.PKG_APPSTORE.equals(pkg)
                    && LauncherPrefs.isRemapperEnabled(this)
                    && !veneziaSessionIntentional
                    && !LauncherPrefs.isIntentionalLaunch(LauncherPrefs.PKG_APPSTORE)
                    && cls != null
                    && cls.toString().toLowerCase(Locale.ROOT).contains("appsgrid")) {
                String appsAction = LauncherPrefs.getAppButtonRedirects(this).get(LauncherPrefs.PKG_APPSTORE);
                if (appsAction != null && !appsAction.isEmpty()) {
                    clearVeneziaNetflixCheck();
                    if (LauncherPrefs.ACTION_HOME.equals(appsAction)) {
                        openGlass(true, true);
                    } else {
                        triggerRedirectWithCooldown(LauncherPrefs.PKG_APPSTORE, LauncherPrefs.PKG_APPSTORE, appsAction);
                    }
                }
            }
            return;
        }

        // 1. Amazon launcher -> ignore Settings, handle Apps drawer remap, redirect Home only
        if (AMAZON_LAUNCHER.equals(pkg)) {
            glassInForeground = false;
            clearVeneziaNetflixCheck();
            veneziaSessionIntentional = false;
            CharSequence cls = event.getClassName();
            if (isAmazonSettingsClass(cls)) {
                return;
            }
            if (LauncherPrefs.isRemapperEnabled(this) && isAmazonAppsDrawerClass(cls)) {
                String appsAction = LauncherPrefs.getAppButtonRedirects(this).get(LauncherPrefs.PKG_APPSTORE);
                if (appsAction != null && !appsAction.isEmpty()) {
                    if (LauncherPrefs.ACTION_HOME.equals(appsAction)) {
                        openGlass(true, true);
                    } else {
                        triggerRedirectWithCooldown(LauncherPrefs.PKG_APPSTORE, AMAZON_LAUNCHER, appsAction);
                    }
                    return;
                }
            }
            if (!isAmazonHomeClass(cls)) {
                return;
            }
            handleAmazonHomeAppeared();
            return;
        }

        // 2. Own package event: NEVER dismiss the Home cover here — adding or showing
        //    the TYPE_ACCESSIBILITY_OVERLAY cover itself fires TYPE_WINDOW_STATE_CHANGED
        //    for our package. Cover dismissal is driven strictly by
        //    HomeActivity calling HomeButtonService.onHomeFirstFrameDrawn().
        if (getPackageName().equals(pkg)) {
            clearVeneziaNetflixCheck();
            veneziaSessionIntentional = false;
            if (activeRedirectSource != null) {
                lastRedirectAtMs.put(activeRedirectSource, SystemClock.uptimeMillis());
                activeRedirectSource = null;
            }
            return;
        }

        glassInForeground = false;

        // Leaving Appstore resets any pending Netflix stub inspection
        if (!LauncherPrefs.PKG_APPSTORE.equals(pkg)) {
            clearVeneziaNetflixCheck();
            veneziaSessionIntentional = false;
        }

        // 3. Branded bottom-4 button redirect mode
        if (!LauncherPrefs.isRemapperEnabled(this)) return;
        Map<String, String> redirects = LauncherPrefs.getAppButtonRedirects(this);

        // 3a. Amazon Appstore (com.amazon.venezia): distinguish Apps Grid vs uninstalled Netflix stub
        if (LauncherPrefs.PKG_APPSTORE.equals(pkg)) {
            if (LauncherPrefs.isIntentionalLaunch(LauncherPrefs.PKG_APPSTORE)) {
                veneziaSessionIntentional = true;
                clearVeneziaNetflixCheck();
                return;
            }
            if (veneziaSessionIntentional) return;

            String netflixAction = redirects.get(LauncherPrefs.PKG_NETFLIX);
            String appstoreAction = redirects.get(LauncherPrefs.PKG_APPSTORE);
            CharSequence cls = event.getClassName();
            String clsLower = cls != null ? cls.toString().toLowerCase(Locale.ROOT) : "";

            // Physical Apps button lands on AppsGridLauncherActivity -> jump straight Home with zero cover
            if (clsLower.contains("appsgrid") && appstoreAction != null && !appstoreAction.isEmpty()) {
                clearVeneziaNetflixCheck();
                if (LauncherPrefs.ACTION_HOME.equals(appstoreAction)) {
                    openGlass(true, true);
                } else {
                    triggerRedirectWithCooldown(LauncherPrefs.PKG_APPSTORE, LauncherPrefs.PKG_APPSTORE, appstoreAction);
                }
                return;
            }

            if (netflixAction != null && !netflixAction.isEmpty()) {
                long now = SystemClock.uptimeMillis();
                if (eventContainsText(event, "netflix")
                        || windowContainsText(LauncherPrefs.PKG_APPSTORE, "netflix")) {
                    clearVeneziaNetflixCheck();
                    triggerRedirectWithCooldown(LauncherPrefs.PKG_NETFLIX, LauncherPrefs.PKG_APPSTORE, netflixAction);
                    return;
                }
                if (!watchingVeneziaForNetflix) {
                    watchingVeneziaForNetflix = true;
                    veneziaOpenedAtMs = now;
                }
                lastNetflixCheckAtMs = now;
                pendingVeneziaNetflixAction = netflixAction;
                long remaining = NETFLIX_CHECK_WINDOW_MS - (now - veneziaOpenedAtMs);
                main.removeCallbacks(veneziaNetflixRecheckRunnable);
                if (remaining > 0L) {
                    main.postDelayed(veneziaNetflixRecheckRunnable, currentNetflixCheckInterval(now));
                } else {
                    clearVeneziaNetflixCheck();
                }
                return;
            }
            if (appstoreAction != null && !appstoreAction.isEmpty()) {
                if (LauncherPrefs.ACTION_HOME.equals(appstoreAction)) {
                    openGlass(true, true);
                } else {
                    triggerRedirectWithCooldown(LauncherPrefs.PKG_APPSTORE, LauncherPrefs.PKG_APPSTORE, appstoreAction);
                }
            }
            return;
        }

        // 3b. Prime Video button: treat BOTH com.amazon.firebat and com.amazon.avod identically
        if (LauncherPrefs.PKG_PRIME_PRIMARY.equals(pkg) || LauncherPrefs.PKG_PRIME_LEGACY.equals(pkg)) {
            String action = redirects.get(LauncherPrefs.PKG_PRIME_PRIMARY);
            if (action == null || action.isEmpty()) {
                action = redirects.get(LauncherPrefs.PKG_PRIME_LEGACY);
            }
            if (action == null || action.isEmpty()) return;
            if (LauncherPrefs.isIntentionalLaunch(LauncherPrefs.PKG_PRIME_PRIMARY)
                    || LauncherPrefs.isIntentionalLaunch(LauncherPrefs.PKG_PRIME_LEGACY)) {
                return;
            }
            triggerRedirectWithCooldown(LauncherPrefs.PKG_PRIME_PRIMARY, pkg, action);
            return;
        }

        // 3c. All other branded buttons (Netflix, Amazon Music, etc.)
        String action = redirects.get(pkg);
        if (action == null || action.isEmpty()) return;
        if (LauncherPrefs.isIntentionalLaunch(pkg)) return;
        triggerRedirectWithCooldown(pkg, pkg, action);
    }

    private void triggerRedirectWithCooldown(String cooldownKey, String sourcePkg, String action) {
        if (action == null || action.isEmpty()) return;
        // Prevent self-redirect loops
        if (action.equals(LauncherPrefs.ACTION_APP_PREFIX + sourcePkg)
                || action.equals(LauncherPrefs.ACTION_APP_PREFIX + cooldownKey)) {
            return;
        }
        // 2-second cooldown per logical button
        long now = SystemClock.uptimeMillis();
        Long last = lastRedirectAtMs.get(cooldownKey);
        if (last != null && (now - last) < REDIRECT_COOLDOWN_MS) return;
        lastRedirectAtMs.put(cooldownKey, now);
        executeAction(action, cooldownKey);
    }

    private static boolean isAmazonSettingsClass(CharSequence cls) {
        if (cls == null) return false;
        String name = cls.toString().toLowerCase(Locale.ROOT);
        return name.contains("mainsettings")
                || name.contains("settingsactivity")
                || name.contains("quicksettings")
                || name.contains("setting")
                || name.contains("preference")
                || name.contains("device")
                || name.contains("dialog");
    }

    private static boolean isAmazonAppsDrawerClass(CharSequence cls) {
        if (cls == null) return false;
        String name = cls.toString().toLowerCase(Locale.ROOT);
        return name.contains("apps") || name.contains("library");
    }

    private static boolean isAmazonHomeClass(CharSequence cls) {
        if (cls == null) return false;
        String name = cls.toString().toLowerCase(Locale.ROOT);
        return name.contains("homeactivity") || name.contains(".ui.home");
    }

    private void handleAmazonHomeAppeared() {
        glassInForeground = false;
        if (LauncherPrefs.isHideHomeFlashEnabled(this) && !homeCoverVisible) {
            showHomeCover();
        }
        openGlassViaAlarm();
    }

    private long currentNetflixCheckInterval(long now) {
        return (now - veneziaOpenedAtMs) < NETFLIX_CHECK_FAST_WINDOW_MS
                ? NETFLIX_CHECK_FAST_INTERVAL_MS
                : NETFLIX_CHECK_SLOW_INTERVAL_MS;
    }

    private void runDeferredVeneziaNetflixCheck() {
        if (!watchingVeneziaForNetflix || veneziaSessionIntentional) return;
        String netflixAction = pendingVeneziaNetflixAction;
        if (netflixAction == null || netflixAction.isEmpty()) {
            clearVeneziaNetflixCheck();
            return;
        }
        long now = SystemClock.uptimeMillis();
        lastNetflixCheckAtMs = now;
        if (windowContainsText(LauncherPrefs.PKG_APPSTORE, "netflix")) {
            clearVeneziaNetflixCheck();
            triggerRedirectWithCooldown(LauncherPrefs.PKG_NETFLIX, LauncherPrefs.PKG_APPSTORE, netflixAction);
            return;
        }
        if (now - veneziaOpenedAtMs < NETFLIX_CHECK_WINDOW_MS) {
            main.removeCallbacks(veneziaNetflixRecheckRunnable);
            main.postDelayed(veneziaNetflixRecheckRunnable, currentNetflixCheckInterval(now));
        } else {
            clearVeneziaNetflixCheck();
        }
    }

    private void clearVeneziaNetflixCheck() {
        watchingVeneziaForNetflix = false;
        pendingVeneziaNetflixAction = null;
        lastNetflixCheckAtMs = 0L;
        main.removeCallbacks(veneziaNetflixRecheckRunnable);
    }

    private boolean eventContainsText(AccessibilityEvent event, String needleLower) {
        if (event == null) return false;
        CharSequence desc = event.getContentDescription();
        if (desc != null && desc.toString().toLowerCase(Locale.ROOT).contains(needleLower)) {
            return true;
        }
        java.util.List<CharSequence> texts = event.getText();
        if (texts != null) {
            for (CharSequence cs : texts) {
                if (cs != null && cs.toString().toLowerCase(Locale.ROOT).contains(needleLower)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean windowContainsText(String requiredPkg, String needleLower) {
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null) return false;
            CharSequence rootPkg = root.getPackageName();
            if (requiredPkg != null && rootPkg != null && !requiredPkg.contentEquals(rootPkg)) {
                return false;
            }
            int[] visits = new int[] {0};
            return nodeContainsText(root, needleLower, 0, visits);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (root != null) {
                try {
                    root.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private boolean nodeContainsText(AccessibilityNodeInfo node, String needleLower, int depth, int[] visits) {
        if (node == null || depth > MAX_NODE_DEPTH || visits[0] >= MAX_NODE_VISITS) return false;
        visits[0]++;

        CharSequence text = node.getText();
        if (text != null && text.toString().toLowerCase(Locale.ROOT).contains(needleLower)) {
            return true;
        }
        CharSequence desc = node.getContentDescription();
        if (desc != null && desc.toString().toLowerCase(Locale.ROOT).contains(needleLower)) {
            return true;
        }
        String viewId = node.getViewIdResourceName();
        if (viewId != null && viewId.toLowerCase(Locale.ROOT).contains(needleLower)) {
            return true;
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && visits[0] < MAX_NODE_VISITS; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                if (child != null && nodeContainsText(child, needleLower, depth + 1, visits)) {
                    return true;
                }
            } catch (Throwable ignored) {
            } finally {
                if (child != null) {
                    try {
                        child.recycle();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- Home flash cover overlay

    private void preAttachHomeCover() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::preAttachHomeCover);
            return;
        }
        if (windowManager == null || homeCoverView != null) return;
        try {
            FrameLayout cover = new FrameLayout(this);
            cover.setBackgroundColor(HOME_COVER_COLOR);
            cover.setAlpha(1f);
            cover.setVisibility(View.GONE);
            TextView label = new TextView(this);
            label.setText("GlassDeck");
            label.setTextColor(0xB3FFFFFF);
            label.setTextSize(22f);
            label.setLetterSpacing(0.06f);
            try {
                label.setTypeface(Fonts.outfit(this, 300));
            } catch (Throwable ignored) {
            }
            FrameLayout.LayoutParams labelLp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER);
            cover.addView(label, labelLp);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.OPAQUE);
            windowManager.addView(cover, lp);
            homeCoverView = cover;
            homeCoverVisible = false;
        } catch (Throwable t) {
            Log.w(TAG, "Failed to pre-attach home cover", t);
            homeCoverView = null;
            homeCoverVisible = false;
        }
    }

    private void showHomeCover() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::showHomeCover);
            return;
        }
        if (homeCoverView == null) {
            preAttachHomeCover();
        }
        final View cover = homeCoverView;
        if (cover == null) return;
        main.removeCallbacks(homeCoverTimeoutRunnable);
        cover.setAlpha(1f);
        cover.setVisibility(View.VISIBLE);
        if (!homeCoverVisible) {
            homeCoverShownAtMs = SystemClock.uptimeMillis();
        }
        homeCoverVisible = true;
        main.postDelayed(homeCoverTimeoutRunnable, HOME_COVER_TIMEOUT_MS);
    }

    private void hideHomeCoverOnFirstFrame() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::hideHomeCoverOnFirstFrame);
            return;
        }
        main.removeCallbacks(homeCoverTimeoutRunnable);
        final View cover = homeCoverView;
        if (cover == null || !homeCoverVisible) return;
        long elapsed = homeCoverShownAtMs > 0L ? (SystemClock.uptimeMillis() - homeCoverShownAtMs) : -1L;
        cover.setVisibility(View.GONE);
        homeCoverVisible = false;
        homeCoverShownAtMs = 0L;
        Log.i(TAG, "onHomeFirstFrameDrawn: cover hidden after " + elapsed + "ms");
    }

    private void hideHomeCoverTimeout() {
        if (homeCoverVisible) {
            Log.w(TAG, "cover safety timeout (" + HOME_COVER_TIMEOUT_MS + "ms) -> hiding cover");
        }
        hideHomeCoverImmediate();
    }

    private void hideHomeCoverImmediate() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::hideHomeCoverImmediate);
            return;
        }
        main.removeCallbacks(homeCoverTimeoutRunnable);
        final View cover = homeCoverView;
        if (cover != null) {
            cover.setVisibility(View.GONE);
        }
        homeCoverVisible = false;
        homeCoverShownAtMs = 0L;
    }

    private void detachHomeCover() {
        main.removeCallbacks(homeCoverTimeoutRunnable);
        homeCoverVisible = false;
        homeCoverShownAtMs = 0L;
        final View cover = homeCoverView;
        homeCoverView = null;
        if (cover != null) {
            try {
                if (windowManager != null) {
                    windowManager.removeViewImmediate(cover);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------------------------------------------------------- actions

    private void executeAction(String action) {
        executeAction(action, null);
    }

    private void executeAction(String action, String sourceRedirectKey) {
        if (action == null || action.isEmpty()) return;
        if (LauncherPrefs.ACTION_HOME.equals(action)) {
            openGlass();
        } else if (LauncherPrefs.ACTION_TOGGLE_MOUSE.equals(action)) {
            toggleCursor();
        } else if (LauncherPrefs.ACTION_SETTINGS.equals(action)) {
            openFireSettings();
        } else if (action.startsWith(LauncherPrefs.ACTION_APP_PREFIX)) {
            String targetPkg = action.substring(LauncherPrefs.ACTION_APP_PREFIX.length()).trim();
            if (!targetPkg.isEmpty()) {
                launchPackage(targetPkg, sourceRedirectKey);
            }
        }
    }

    private void openGlass() {
        openGlass(false, false);
    }

    private void openGlass(boolean bypassThrottle, boolean noAnimation) {
        long now = SystemClock.uptimeMillis();
        if (!bypassThrottle && now - lastLaunch < 500) return;
        lastLaunch = now;
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_SINGLE_TOP;
        if (noAnimation) {
            flags |= Intent.FLAG_ACTIVITY_NO_ANIMATION;
        }
        Intent homeIntent = new Intent(this, HomeActivity.class).addFlags(flags);
        try {
            PendingIntent pi = PendingIntent.getActivity(
                    this,
                    0,
                    homeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            pi.send();
            return;
        } catch (Throwable ignored) {
        }
        try {
            startActivity(homeIntent);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Fires HomeActivity launch via AlarmManager (0ms) so system_server executes it,
     * bypassing Android 9 / Fire OS 7's 5-second APP_SWITCH_DELAY_TIME lock.
     * Debounced to ~450ms so stray duplicate Fire OS window triggers
     * never double-launch HomeActivity.
     */
    private void openGlassViaAlarm() {
        long now = SystemClock.uptimeMillis();
        if (now - lastHomeKeyLaunchAtMs < HOME_DEBOUNCE_MS) return;
        lastHomeKeyLaunchAtMs = now;
        lastLaunch = now;
        Intent homeIntent = new Intent(this, HomeActivity.class).addFlags(HOME_LAUNCH_FLAGS);
        try {
            PendingIntent pi = PendingIntent.getActivity(
                    this,
                    1001,
                    homeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.setExact(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime(), pi);
                return;
            }
            pi.send();
            return;
        } catch (Throwable ignored) {
        }
        try {
            startActivity(homeIntent);
        } catch (Throwable ignored) {
        }
    }

    private void openFireSettings() {
        try {
            startActivity(new Intent()
                    .setComponent(new ComponentName(AMAZON_LAUNCHER, "com.amazon.tv.launcher.ui.MainSettingsActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        } catch (Throwable ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {
        }
    }

    private void launchPackage(String targetPkg, String sourceRedirectKey) {
        try {
            PackageManager pm = getPackageManager();
            Intent launch = pm.getLeanbackLaunchIntentForPackage(targetPkg);
            if (launch == null) launch = pm.getLaunchIntentForPackage(targetPkg);
            if (launch == null) return;
            LauncherPrefs.markIntentionalLaunch(targetPkg);
            if (sourceRedirectKey != null) {
                activeRedirectSource = sourceRedirectKey;
                lastRedirectAtMs.put(sourceRedirectKey, SystemClock.uptimeMillis());
                try {
                    Intent homeIntent = new Intent(this, HomeActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    Intent targetIntent = new Intent(launch);
                    targetIntent.setFlags(targetIntent.getFlags()
                            & ~Intent.FLAG_ACTIVITY_NEW_TASK
                            & ~Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                            & ~Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    startActivities(new Intent[] {homeIntent, targetIntent});
                    return;
                } catch (Throwable ignored) {
                }
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(launch);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
        menuLongPressPending = false;
        menuLongPressTriggered = false;
        main.removeCallbacks(menuLongPressRunnable);
        if (cursorController != null) {
            cursorController.hide();
        }
    }
}
