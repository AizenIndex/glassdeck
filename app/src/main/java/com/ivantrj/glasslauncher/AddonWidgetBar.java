package com.ivantrj.glasslauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;

/**
 * Manages the sleek Home widget chip strip for enabled on-demand modules,
 * the D-pad module detail/action modal, the 1-minute sleep warning card,
 * and the built-in screensaver/sleep overlays (Photo Slideshow, Floating Clock, Sleep).
 */
final class AddonWidgetBar {

    interface Host {
        void onGlowSettingChanged();
        void onDisplayOverlayChanged();
        void onOpenBluetoothSettings();
        void onOpenStorageCleaner();
        void onWidgetsChanged();
        void onFocusChangedByBar();
    }

    private static final class ModalAction {
        final String label;
        final boolean danger;
        final Runnable run;

        ModalAction(String label, boolean danger, Runnable run) {
            this.label = label;
            this.danger = danger;
            this.run = run;
        }
    }

    private static final int SAVER_NONE = 0;
    private static final int SAVER_SLEEP = 1;
    private static final int SAVER_CLOCK = 2;
    private static final int SAVER_PHOTO = 3;

    private final Context context;
    private final HorizontalScrollView scrollView;
    private final LinearLayout chipRow;
    private final View dimmerOverlay;
    private final View nightTintOverlay;
    private final ExecutorService io;
    private final Handler main;
    private final Host host;
    private final float density;

    // Modal views
    private final View modalOverlay;
    private final TextView modalTitle;
    private final TextView modalSubtitle;
    private final TextView modalBody;
    private final LinearLayout modalActionsRow;
    private final TextView modalFooter;
    private boolean modalOpen;
    private int modalActionIdx;
    private List<ModalAction> modalActions = new ArrayList<>();
    private String openModuleId;

    // Sleep warning views
    private final View sleepWarnOverlay;
    private final TextView sleepWarnTitle;
    private final TextView sleepWarnBody;
    private final TextView sleepWarnExtend;
    private final TextView sleepWarnNow;
    private final TextView sleepWarnCancel;
    private boolean sleepWarnOpen;
    private boolean sleepWarnShownForCurrent;
    private int sleepWarnIdx;

    // Screensaver views
    private final FrameLayout saverOverlay;
    private final ImageView saverPhotoA;
    private final ImageView saverPhotoB;
    private final View saverClockBox;
    private final TextClock saverClockTime;
    private final TextClock saverClockDate;
    private final TextClock saverCornerClock;
    private final TextView saverHint;
    private int saverMode = SAVER_NONE;
    private List<LauncherAddons.PhotoSource> saverPhotos = new ArrayList<>();
    private int saverPhotoIdx;
    private boolean saverUsingA = true;
    private final Random random = new Random();

    // Chip strip state
    private final List<String> activeModuleIds = new ArrayList<>();
    private final List<TextView> chipViews = new ArrayList<>();
    private int focusedIdx = 0;
    private boolean barFocused;
    private boolean visible = true;

    // Cached weather state
    private LauncherAddons.WeatherData weatherData;
    private boolean weatherLoading;

    private final Runnable tickRunnable = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            checkSleepTimer();
            updateChipTexts();
            if (modalOpen && LauncherAddons.MOD_CAPACITY.equals(openModuleId)) {
                populateCapacityModalBody();
            }
            if (modalOpen && LauncherAddons.MOD_SLEEP.equals(openModuleId)) {
                populateSleepModalBody();
            }
            if (LauncherPrefs.isModuleEnabled(context, LauncherAddons.MOD_QUIET)) {
                LauncherAddons.enforceQuietCap(context);
            }
            long nextDelay = LauncherPrefs.getSleepEndMs(context) > 0L ? 1000L : 5000L;
            main.postDelayed(this, nextDelay);
        }
    };

    private final Runnable clockDriftRunnable = new Runnable() {
        @Override public void run() {
            if (saverMode != SAVER_CLOCK) return;
            int maxX = Math.max(0, saverOverlay.getWidth() - saverClockBox.getWidth() - Math.round(dp(60)));
            int maxY = Math.max(0, saverOverlay.getHeight() - saverClockBox.getHeight() - Math.round(dp(60)));
            float tx = dp(30) + (maxX > 0 ? random.nextInt(maxX) : 0);
            float ty = dp(30) + (maxY > 0 ? random.nextInt(maxY) : 0);
            saverClockBox.animate().x(tx).y(ty).setDuration(900).start();
            main.postDelayed(this, 20_000L);
        }
    };

    private final Runnable photoAdvanceRunnable = new Runnable() {
        @Override public void run() {
            if (saverMode != SAVER_PHOTO || saverPhotos.isEmpty()) return;
            advancePhoto();
            main.postDelayed(this, 8_000L);
        }
    };

    AddonWidgetBar(Context context, View root, ExecutorService io, Handler main, Host host) {
        this.context = context;
        this.scrollView = root.findViewById(R.id.addonWidgetScroll);
        this.chipRow = root.findViewById(R.id.addonWidgetRow);
        this.dimmerOverlay = root.findViewById(R.id.dimmerOverlay);
        this.nightTintOverlay = root.findViewById(R.id.nightTintOverlay);
        this.io = io;
        this.main = main;
        this.host = host;
        this.density = context.getResources().getDisplayMetrics().density;

        this.modalOverlay = root.findViewById(R.id.addonModalOverlay);
        this.modalTitle = root.findViewById(R.id.addonModalTitle);
        this.modalSubtitle = root.findViewById(R.id.addonModalSubtitle);
        this.modalBody = root.findViewById(R.id.addonModalBody);
        this.modalActionsRow = root.findViewById(R.id.addonModalActions);
        this.modalFooter = root.findViewById(R.id.addonModalFooter);

        this.sleepWarnOverlay = root.findViewById(R.id.sleepWarnOverlay);
        this.sleepWarnTitle = root.findViewById(R.id.sleepWarnTitle);
        this.sleepWarnBody = root.findViewById(R.id.sleepWarnBody);
        this.sleepWarnExtend = root.findViewById(R.id.sleepWarnExtend);
        this.sleepWarnNow = root.findViewById(R.id.sleepWarnNow);
        this.sleepWarnCancel = root.findViewById(R.id.sleepWarnCancel);

        this.saverOverlay = root.findViewById(R.id.screensaverOverlay);
        this.saverPhotoA = root.findViewById(R.id.saverPhotoA);
        this.saverPhotoB = root.findViewById(R.id.saverPhotoB);
        this.saverClockBox = root.findViewById(R.id.saverClockBox);
        this.saverClockTime = root.findViewById(R.id.saverClockTime);
        this.saverClockDate = root.findViewById(R.id.saverClockDate);
        this.saverCornerClock = root.findViewById(R.id.saverCornerClock);
        this.saverHint = root.findViewById(R.id.saverHint);

        modalTitle.setTypeface(Fonts.outfit(context, 400));
        modalSubtitle.setTypeface(Fonts.outfit(context, 400));
        modalBody.setTypeface(Fonts.outfit(context, 300));
        sleepWarnTitle.setTypeface(Fonts.outfit(context, 400));
        sleepWarnBody.setTypeface(Fonts.outfit(context, 300));
        sleepWarnExtend.setTypeface(Fonts.outfit(context, 400));
        sleepWarnNow.setTypeface(Fonts.outfit(context, 400));
        sleepWarnCancel.setTypeface(Fonts.outfit(context, 400));
        saverClockTime.setTypeface(Fonts.outfit(context, 120));
        saverClockDate.setTypeface(Fonts.outfit(context, 300));
        saverCornerClock.setTypeface(Fonts.outfit(context, 300));
        saverHint.setTypeface(Fonts.outfit(context, 300));

        this.weatherData = LauncherAddons.readCachedWeather(context);
    }

    // ---------------------------------------------------------------- lifecycle

    void onStart() {
        visible = true;
        rebuild();
        LauncherAddons.applyDisplayOverlays(context, dimmerOverlay, nightTintOverlay);
        if (LauncherPrefs.isModuleEnabled(context, LauncherAddons.MOD_QUIET)) {
            LauncherAddons.enforceQuietCap(context);
        }
        if (LauncherPrefs.isModuleEnabled(context, LauncherAddons.MOD_WEATHER)
                && LauncherAddons.isWeatherCacheStale(context)) {
            refreshWeatherAsync(false);
        }
        restartTicker();
    }

    void onStop() {
        visible = false;
        main.removeCallbacks(tickRunnable);
        main.removeCallbacks(clockDriftRunnable);
        main.removeCallbacks(photoAdvanceRunnable);
    }

    void destroy() {
        onStop();
    }

    private void restartTicker() {
        main.removeCallbacks(tickRunnable);
        if (!visible) return;
        boolean needTick = LauncherPrefs.isModuleEnabled(context, LauncherAddons.MOD_CAPACITY)
                || LauncherPrefs.isModuleEnabled(context, LauncherAddons.MOD_SLEEP)
                || LauncherPrefs.isModuleEnabled(context, LauncherAddons.MOD_QUIET)
                || LauncherPrefs.getSleepEndMs(context) > 0L;
        if (needTick) {
            main.postDelayed(tickRunnable, 1000L);
        }
    }

    // ---------------------------------------------------------------- chip bar

    boolean hasWidgets() {
        return !activeModuleIds.isEmpty();
    }

    View getScrollView() {
        return scrollView;
    }

    View getFocusedChipView() {
        if (focusedIdx >= 0 && focusedIdx < chipViews.size()) {
            return chipViews.get(focusedIdx);
        }
        return null;
    }

    void rebuild() {
        activeModuleIds.clear();
        chipViews.clear();
        chipRow.removeAllViews();

        for (String id : LauncherAddons.ALL_MODULES) {
            if (LauncherPrefs.isModuleEnabled(context, id)) {
                activeModuleIds.add(id);
            }
        }

        if (activeModuleIds.isEmpty()) {
            scrollView.setVisibility(View.GONE);
            barFocused = false;
            focusedIdx = 0;
            LauncherAddons.applyDisplayOverlays(context, dimmerOverlay, nightTintOverlay);
            return;
        }

        scrollView.setVisibility(View.VISIBLE);
        focusedIdx = Math.max(0, Math.min(focusedIdx, activeModuleIds.size() - 1));

        for (int i = 0; i < activeModuleIds.size(); i++) {
            String modId = activeModuleIds.get(i);
            TextView chip = new TextView(context);
            chip.setTypeface(Fonts.outfit(context, 400));
            chip.setTextSize(12.5f);
            chip.setSingleLine(true);
            chip.setGravity(Gravity.CENTER);
            chip.setBackgroundResource(R.drawable.pill_bg);
            chip.setTextColor(0xE6FFFFFF);
            int padH = Math.round(dp(12));
            chip.setPadding(padH, 0, padH, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, Math.round(dp(30)));
            if (i > 0) lp.setMarginStart(Math.round(dp(8)));
            chip.setLayoutParams(lp);
            chipRow.addView(chip);
            chipViews.add(chip);
            if (LauncherAddons.MOD_WEATHER.equals(modId) && visible && !weatherLoading
                    && (weatherData == null || LauncherAddons.isWeatherCacheStale(context))) {
                weatherData = null;
                refreshWeatherAsync(false);
            }
        }

        updateChipTexts();
        applyChipFocus(false);
        LauncherAddons.applyDisplayOverlays(context, dimmerOverlay, nightTintOverlay);
        restartTicker();
        host.onWidgetsChanged();
    }

    private void updateChipTexts() {
        for (int i = 0; i < activeModuleIds.size() && i < chipViews.size(); i++) {
            String id = activeModuleIds.get(i);
            chipViews.get(i).setText(chipLabelFor(id));
        }
    }

    private String chipLabelFor(String id) {
        switch (id) {
            case LauncherAddons.MOD_WEATHER:
                if (weatherLoading && weatherData == null) return "☁ Weather...";
                if (weatherData == null) return "☁ Weather";
                return weatherData.icon + " " + weatherData.tempC + "° " + weatherData.city;
            case LauncherAddons.MOD_CAPACITY: {
                LauncherAddons.CapacityInfo c = LauncherAddons.readCapacity(context);
                return "RAM " + LauncherAddons.formatGbShort(c.ramUsedBytes) + "/"
                        + LauncherAddons.formatGbShort(c.ramTotalBytes)
                        + " • " + LauncherAddons.formatGbShort(c.storageFreeBytes) + " free";
            }
            case LauncherAddons.MOD_SLEEP: {
                long end = LauncherPrefs.getSleepEndMs(context);
                if (end > System.currentTimeMillis()) {
                    return "⏱ " + LauncherAddons.formatCountdown(end - System.currentTimeMillis());
                }
                return "⏱ Sleep";
            }
            case LauncherAddons.MOD_BRIGHTNESS: {
                int dim = LauncherPrefs.getBrightnessDimPct(context);
                boolean night = LauncherPrefs.isNightMode(context);
                if (dim == 0 && !night) return "☀ Normal";
                if (night && dim == 0) return "🌙 Night";
                return (night ? "🌙 " : "☀ ") + "-" + dim + "%";
            }
            case LauncherAddons.MOD_QUIET: {
                int cap = LauncherPrefs.getQuietCapPct(context);
                return cap > 0 ? ("🔇 Cap " + cap + "%") : "🔊 Cap Off";
            }
            case LauncherAddons.MOD_HEADPHONES:
                return "🎧 Audio";
            case LauncherAddons.MOD_PHOTO_SAVER:
                return "🖼 Photos";
            case LauncherAddons.MOD_CLOCK_SAVER:
                return LauncherPrefs.isClockSaverIdleEnabled(context) ? "🕒 Clock (5m)" : "🕒 Clock";
            case LauncherAddons.MOD_AMBIENT_GLOW:
                return LauncherPrefs.isAppGlowEnabled(context) ? "✦ Glow On" : "✦ Glow Off";
            case SystemToolsManager.MOD_RAM_CLEANER: {
                LauncherAddons.CapacityInfo c = LauncherAddons.readCapacity(context);
                return "⚡ RAM " + LauncherAddons.formatGbShort(c.ramAvailBytes);
            }
            default:
                return id;
        }
    }

    void setBarFocused(boolean focused, boolean animate) {
        this.barFocused = focused;
        applyChipFocus(animate);
    }

    boolean moveLeft() {
        if (focusedIdx <= 0) return false;
        focusedIdx--;
        applyChipFocus(true);
        return true;
    }

    boolean moveRight() {
        if (focusedIdx >= activeModuleIds.size() - 1) return false;
        focusedIdx++;
        applyChipFocus(true);
        return true;
    }

    void activateFocused() {
        if (focusedIdx >= 0 && focusedIdx < activeModuleIds.size()) {
            openModuleModal(activeModuleIds.get(focusedIdx));
        }
    }

    private void applyChipFocus(boolean animate) {
        for (int i = 0; i < chipViews.size(); i++) {
            boolean on = barFocused && i == focusedIdx;
            TextView chip = chipViews.get(i);
            chip.setBackgroundResource(on ? R.drawable.chip_selected_bg : R.drawable.pill_bg);
            chip.setTextColor(on ? 0xFFFFFFFF : 0xD9FFFFFF);
            float s = on ? 1.06f : 1f;
            chip.animate().scaleX(s).scaleY(s).setDuration(animate ? 160 : 0).start();
            if (on) {
                final int targetScroll = Math.max(0, chip.getLeft() - Math.round(dp(24)));
                scrollView.post(() -> scrollView.smoothScrollTo(targetScroll, 0));
            }
        }
    }

    // ---------------------------------------------------------------- overlays state

    boolean isModalOpen() {
        return modalOpen;
    }

    boolean isSleepWarnOpen() {
        return sleepWarnOpen;
    }

    boolean isScreensaverOpen() {
        return saverMode != SAVER_NONE;
    }

    boolean isAnyOverlayOpen() {
        return modalOpen || sleepWarnOpen || saverMode != SAVER_NONE;
    }

    void closeAllOverlays() {
        if (modalOpen) closeModal();
        if (sleepWarnOpen) closeSleepWarn();
        if (saverMode != SAVER_NONE) exitScreensaver();
    }

    boolean handleOverlayKey(int keyCode) {
        if (saverMode != SAVER_NONE) {
            exitScreensaver();
            return true;
        }
        if (sleepWarnOpen) {
            return handleSleepWarnKey(keyCode);
        }
        if (modalOpen) {
            return handleModalKey(keyCode);
        }
        return false;
    }

    // ---------------------------------------------------------------- screensavers

    void launchClockScreensaver() {
        if (saverMode != SAVER_NONE) return;
        closeModal();
        closeSleepWarn();
        saverMode = SAVER_CLOCK;
        saverPhotoA.setVisibility(View.GONE);
        saverPhotoB.setVisibility(View.GONE);
        saverCornerClock.setVisibility(View.GONE);
        saverClockBox.setVisibility(View.VISIBLE);
        saverClockBox.setAlpha(1f);
        saverHint.setText("Press any key to exit");
        saverHint.setAlpha(0.55f);
        saverHint.setVisibility(View.VISIBLE);
        saverOverlay.setBackgroundColor(Color.BLACK);
        saverOverlay.setVisibility(View.VISIBLE);
        saverOverlay.setAlpha(0f);
        saverOverlay.animate().alpha(1f).setDuration(350).start();
        main.postDelayed(clockDriftRunnable, 1200L);
        main.postDelayed(() -> {
            if (saverMode == SAVER_CLOCK) saverHint.animate().alpha(0f).setDuration(600).start();
        }, 4000L);
    }

    void launchPhotoScreensaver() {
        if (saverMode != SAVER_NONE) return;
        closeModal();
        closeSleepWarn();
        saverMode = SAVER_PHOTO;
        saverClockBox.setVisibility(View.GONE);
        saverPhotoA.setVisibility(View.VISIBLE);
        saverPhotoB.setVisibility(View.VISIBLE);
        saverPhotoA.setImageDrawable(null);
        saverPhotoB.setImageDrawable(null);
        saverPhotoA.setAlpha(0f);
        saverPhotoB.setAlpha(0f);
        saverCornerClock.setVisibility(LauncherPrefs.isPhotoSaverClock(context) ? View.VISIBLE : View.GONE);
        saverHint.setText("Press any key to exit");
        saverHint.setAlpha(0.65f);
        saverHint.setVisibility(View.VISIBLE);
        saverOverlay.setBackgroundColor(Color.BLACK);
        saverOverlay.setVisibility(View.VISIBLE);
        saverOverlay.setAlpha(0f);
        saverOverlay.animate().alpha(1f).setDuration(350).start();

        io.execute(() -> {
            List<LauncherAddons.PhotoSource> photos = LauncherAddons.collectSlideshowPhotos(context);
            main.post(() -> {
                if (saverMode != SAVER_PHOTO) return;
                saverPhotos = photos;
                saverPhotoIdx = 0;
                saverUsingA = true;
                if (photos.isEmpty()) {
                    saverHint.setText("No photos found in /sdcard/Pictures/ • Press any key to exit");
                    saverHint.setAlpha(0.8f);
                    return;
                }
                advancePhoto();
                main.postDelayed(photoAdvanceRunnable, 8_000L);
            });
        });
        main.postDelayed(() -> {
            if (saverMode == SAVER_PHOTO && !saverPhotos.isEmpty()) {
                saverHint.animate().alpha(0f).setDuration(600).start();
            }
        }, 4000L);
    }

    private void advancePhoto() {
        if (saverPhotos.isEmpty() || saverMode != SAVER_PHOTO) return;
        final LauncherAddons.PhotoSource src = saverPhotos.get(saverPhotoIdx % saverPhotos.size());
        saverPhotoIdx = (saverPhotoIdx + 1) % saverPhotos.size();
        final int targetW = Math.max(960, context.getResources().getDisplayMetrics().widthPixels);
        io.execute(() -> {
            Bitmap bmp = src.isAsset
                    ? Wallpapers.decodeThumbAsset(context, src.path, targetW)
                    : Wallpapers.decodeThumbFile(src.path, targetW);
            main.post(() -> {
                if (saverMode != SAVER_PHOTO || bmp == null) return;
                ImageView incoming = saverUsingA ? saverPhotoA : saverPhotoB;
                ImageView outgoing = saverUsingA ? saverPhotoB : saverPhotoA;
                saverUsingA = !saverUsingA;
                incoming.setImageBitmap(bmp);
                incoming.setAlpha(0f);
                incoming.animate().alpha(1f).setDuration(1200).start();
                outgoing.animate().alpha(0f).setDuration(1200).start();
            });
        });
    }

    void enterBlackSleepMode() {
        closeModal();
        closeSleepWarn();
        LauncherAddons.pauseMediaPlayback(context);
        LauncherPrefs.setSleepEndMs(context, 0L);
        sleepWarnShownForCurrent = false;
        saverMode = SAVER_SLEEP;
        saverPhotoA.setVisibility(View.GONE);
        saverPhotoB.setVisibility(View.GONE);
        saverClockBox.setVisibility(View.GONE);
        saverCornerClock.setVisibility(View.GONE);
        saverHint.setVisibility(View.GONE);
        saverOverlay.setBackgroundColor(Color.BLACK);
        saverOverlay.setVisibility(View.VISIBLE);
        saverOverlay.setAlpha(0f);
        saverOverlay.animate().alpha(1f).setDuration(500).start();
        updateChipTexts();
    }

    void exitScreensaver() {
        if (saverMode == SAVER_NONE) return;
        saverMode = SAVER_NONE;
        main.removeCallbacks(clockDriftRunnable);
        main.removeCallbacks(photoAdvanceRunnable);
        saverOverlay.animate().alpha(0f).setDuration(180).withEndAction(() -> {
            saverOverlay.setVisibility(View.GONE);
            saverPhotoA.setImageDrawable(null);
            saverPhotoB.setImageDrawable(null);
        }).start();
    }

    // ---------------------------------------------------------------- sleep timer

    private void checkSleepTimer() {
        if (!LauncherPrefs.isModuleEnabled(context, LauncherAddons.MOD_SLEEP)) {
            if (LauncherPrefs.getSleepEndMs(context) > 0L) {
                LauncherPrefs.setSleepEndMs(context, 0L);
                sleepWarnShownForCurrent = false;
                closeSleepWarn();
            }
            return;
        }
        long end = LauncherPrefs.getSleepEndMs(context);
        if (end <= 0L) return;
        long remain = end - System.currentTimeMillis();
        if (remain <= 0L) {
            enterBlackSleepMode();
            return;
        }
        if (remain <= 60_000L && !sleepWarnShownForCurrent && saverMode == SAVER_NONE) {
            sleepWarnShownForCurrent = true;
            openSleepWarning(remain);
        } else if (sleepWarnOpen) {
            sleepWarnBody.setText("TV will pause media and enter black-screen sleep in "
                    + LauncherAddons.formatCountdown(remain) + ".");
        }
    }

    private void openSleepWarning(long remainMs) {
        sleepWarnOpen = true;
        sleepWarnIdx = 0;
        sleepWarnTitle.setText("Sleep Timer — 1 Minute Left");
        sleepWarnBody.setText("TV will pause media and enter black-screen sleep in "
                + LauncherAddons.formatCountdown(remainMs) + ".");
        sleepWarnOverlay.setVisibility(View.VISIBLE);
        sleepWarnOverlay.setAlpha(0f);
        sleepWarnOverlay.animate().alpha(1f).setDuration(180).start();
        updateSleepWarnFocus();
    }

    private void closeSleepWarn() {
        if (!sleepWarnOpen) return;
        sleepWarnOpen = false;
        sleepWarnOverlay.animate().alpha(0f).setDuration(120)
                .withEndAction(() -> sleepWarnOverlay.setVisibility(View.GONE)).start();
    }

    private void updateSleepWarnFocus() {
        sleepWarnExtend.setBackgroundResource(sleepWarnIdx == 0 ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
        sleepWarnNow.setBackgroundResource(sleepWarnIdx == 1 ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
        sleepWarnCancel.setBackgroundResource(sleepWarnIdx == 2 ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
    }

    private boolean handleSleepWarnKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (sleepWarnIdx > 0) { sleepWarnIdx--; updateSleepWarnFocus(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (sleepWarnIdx < 2) { sleepWarnIdx++; updateSleepWarnFocus(); }
                return true;
            case KeyEvent.KEYCODE_BACK:
                closeSleepWarn();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (sleepWarnIdx == 0) {
                    long base = Math.max(System.currentTimeMillis(), LauncherPrefs.getSleepEndMs(context));
                    LauncherPrefs.setSleepEndMs(context, base + 15L * 60L * 1000L);
                    sleepWarnShownForCurrent = false;
                    closeSleepWarn();
                    updateChipTexts();
                    Toast.makeText(context, "Sleep timer extended +15 min", Toast.LENGTH_SHORT).show();
                } else if (sleepWarnIdx == 1) {
                    enterBlackSleepMode();
                } else {
                    LauncherPrefs.setSleepEndMs(context, 0L);
                    sleepWarnShownForCurrent = false;
                    closeSleepWarn();
                    updateChipTexts();
                    Toast.makeText(context, "Sleep timer cancelled", Toast.LENGTH_SHORT).show();
                }
                return true;
            default:
                return true;
        }
    }

    // ---------------------------------------------------------------- module modal

    void openModuleModal(String moduleId) {
        openModuleId = moduleId;
        modalActions.clear();
        modalActionIdx = 0;

        switch (moduleId) {
            case LauncherAddons.MOD_WEATHER:
                modalTitle.setText("Weather (Open-Meteo)");
                modalSubtitle.setText(weatherSubtitleText());
                populateWeatherModalBody();
                modalActions.add(new ModalAction("Refresh Now", false, () -> refreshWeatherAsync(true)));
                modalActions.add(new ModalAction("Change Location", false, () ->
                        LauncherAddons.showLocationPickerDialog(context, io, main, () -> {
                            weatherData = null;
                            if (modalOpen && LauncherAddons.MOD_WEATHER.equals(openModuleId)) {
                                modalSubtitle.setText(weatherSubtitleText());
                                modalBody.setText("Fetching live forecast for selected location...");
                            }
                            refreshWeatherAsync(true);
                        })));
                modalActions.add(new ModalAction("Close", false, this::closeModal));
                if (weatherData == null && !weatherLoading) refreshWeatherAsync(false);
                break;

            case LauncherAddons.MOD_CAPACITY:
                modalTitle.setText("Capacity Stats");
                modalSubtitle.setText("Live Memory, Storage & Device Info");
                populateCapacityModalBody();
                modalActions.add(new ModalAction("Refresh", false, this::populateCapacityModalBody));
                modalActions.add(new ModalAction("Close", false, this::closeModal));
                break;

            case LauncherAddons.MOD_SLEEP:
                modalTitle.setText("Sleep Timer");
                modalSubtitle.setText("Pauses media & enters black-screen sleep");
                populateSleepModalBody();
                int[] mins = new int[] {15, 30, 45, 60, 90, 120};
                for (int m : mins) {
                    final int minutes = m;
                    modalActions.add(new ModalAction(m + "m", false, () -> {
                        LauncherPrefs.setSleepEndMs(context, System.currentTimeMillis() + minutes * 60_000L);
                        sleepWarnShownForCurrent = false;
                        updateChipTexts();
                        restartTicker();
                        populateSleepModalBody();
                        Toast.makeText(context, "Sleep timer set for " + minutes + " min", Toast.LENGTH_SHORT).show();
                    }));
                }
                modalActions.add(new ModalAction("Off", true, () -> {
                    LauncherPrefs.setSleepEndMs(context, 0L);
                    sleepWarnShownForCurrent = false;
                    updateChipTexts();
                    populateSleepModalBody();
                    Toast.makeText(context, "Sleep timer off", Toast.LENGTH_SHORT).show();
                }));
                break;

            case LauncherAddons.MOD_BRIGHTNESS:
                modalTitle.setText("Brightness & Night Mode");
                modalSubtitle.setText("Launcher dimmer overlay & warm amber tint");
                populateBrightnessModalBody();
                for (int pct : new int[] {0, 25, 50, 70}) {
                    final int p = pct;
                    modalActions.add(new ModalAction(p == 0 ? "0%" : ("-" + p + "%"), false, () -> {
                        LauncherPrefs.setBrightnessDimPct(context, p);
                        LauncherAddons.applyDisplayOverlays(context, dimmerOverlay, nightTintOverlay);
                        updateChipTexts();
                        populateBrightnessModalBody();
                        host.onDisplayOverlayChanged();
                    }));
                }
                modalActions.add(new ModalAction("Toggle Night", false, () -> {
                    LauncherPrefs.setNightMode(context, !LauncherPrefs.isNightMode(context));
                    LauncherAddons.applyDisplayOverlays(context, dimmerOverlay, nightTintOverlay);
                    updateChipTexts();
                    populateBrightnessModalBody();
                    host.onDisplayOverlayChanged();
                }));
                modalActions.add(new ModalAction("Reset", true, () -> {
                    LauncherPrefs.setBrightnessDimPct(context, 0);
                    LauncherPrefs.setNightMode(context, false);
                    LauncherAddons.applyDisplayOverlays(context, dimmerOverlay, nightTintOverlay);
                    updateChipTexts();
                    populateBrightnessModalBody();
                    host.onDisplayOverlayChanged();
                    Toast.makeText(context, "Display reset to normal", Toast.LENGTH_SHORT).show();
                }));
                break;

            case LauncherAddons.MOD_QUIET:
                modalTitle.setText("Quiet Hours (Volume Cap)");
                modalSubtitle.setText("Caps STREAM_MUSIC via AudioManager");
                populateQuietModalBody();
                modalActions.add(new ModalAction("Off", true, () -> setQuietCap(0)));
                for (int cap : new int[] {30, 40, 50, 60}) {
                    final int c = cap;
                    modalActions.add(new ModalAction(c + "%", false, () -> setQuietCap(c)));
                }
                break;

            case LauncherAddons.MOD_HEADPHONES:
                modalTitle.setText("Bluetooth Headphones");
                modalSubtitle.setText("Paired audio devices & Fire TV shortcut");
                populateHeadphonesModalBody();
                modalActions.add(new ModalAction("Bluetooth Settings", false, () -> {
                    closeModal();
                    host.onOpenBluetoothSettings();
                }));
                modalActions.add(new ModalAction("Refresh", false, this::populateHeadphonesModalBody));
                modalActions.add(new ModalAction("Close", false, this::closeModal));
                break;

            case LauncherAddons.MOD_PHOTO_SAVER:
                modalTitle.setText("Photo Slideshow Screensaver");
                modalSubtitle.setText("Crossfades /sdcard/Pictures/ or bundled wallpapers");
                populatePhotoSaverModalBody();
                modalActions.add(new ModalAction("Start Slideshow", false, this::launchPhotoScreensaver));
                modalActions.add(new ModalAction("Toggle Clock", false, () -> {
                    LauncherPrefs.setPhotoSaverClock(context, !LauncherPrefs.isPhotoSaverClock(context));
                    populatePhotoSaverModalBody();
                }));
                modalActions.add(new ModalAction("Close", false, this::closeModal));
                break;

            case LauncherAddons.MOD_CLOCK_SAVER:
                modalTitle.setText("Floating Clock Screensaver");
                modalSubtitle.setText("Pure OLED black burn-in-safe drifting clock");
                populateClockSaverModalBody();
                modalActions.add(new ModalAction("Start Now", false, this::launchClockScreensaver));
                modalActions.add(new ModalAction("Toggle 5m Idle", false, () -> {
                    LauncherPrefs.setClockSaverIdleEnabled(context, !LauncherPrefs.isClockSaverIdleEnabled(context));
                    updateChipTexts();
                    populateClockSaverModalBody();
                }));
                modalActions.add(new ModalAction("Close", false, this::closeModal));
                break;

            case LauncherAddons.MOD_AMBIENT_GLOW:
                modalTitle.setText("Ambient App-Glow");
                modalSubtitle.setText("Dynamic dominant-color dock glow");
                populateGlowModalBody();
                modalActions.add(new ModalAction(
                        LauncherPrefs.isAppGlowEnabled(context) ? "Turn Off" : "Turn On", false, () -> {
                            boolean next = !LauncherPrefs.isAppGlowEnabled(context);
                            LauncherPrefs.setAppGlowEnabled(context, next);
                            LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_APP_GLOW);
                            host.onGlowSettingChanged();
                            updateChipTexts();
                            closeModal();
                        }));
                modalActions.add(new ModalAction("Close", false, this::closeModal));
                break;

            case SystemToolsManager.MOD_RAM_CLEANER:
                modalTitle.setText("RAM & Storage Cleaner");
                modalSubtitle.setText("Boost free memory & clear safe user storage");
                populateRamCleanerModalBody(null);
                modalActions.add(new ModalAction("Clean RAM", false, () -> {
                    modalBody.setText("Clearing background apps and re-measuring RAM...");
                    SystemToolsManager.cleanRam(context, main, result -> {
                        updateChipTexts();
                        if (modalOpen && SystemToolsManager.MOD_RAM_CLEANER.equals(openModuleId)) {
                            populateRamCleanerModalBody(result.summary);
                        }
                        Toast.makeText(context, result.summary, Toast.LENGTH_LONG).show();
                    });
                }));
                modalActions.add(new ModalAction("Storage Cleaner", false, () -> {
                    closeModal();
                    host.onOpenStorageCleaner();
                }));
                modalActions.add(new ModalAction("Close", false, this::closeModal));
                break;

            default:
                return;
        }

        renderModalActions();
        modalFooter.setVisibility(LauncherAddons.MOD_WEATHER.equals(moduleId) ? View.VISIBLE : View.GONE);
        modalOpen = true;
        modalOverlay.setVisibility(View.VISIBLE);
        modalOverlay.setAlpha(0f);
        modalOverlay.setScaleX(0.97f);
        modalOverlay.setScaleY(0.97f);
        modalOverlay.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(170).start();
    }

    private void closeModal() {
        if (!modalOpen) return;
        modalOpen = false;
        openModuleId = null;
        modalOverlay.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(130)
                .withEndAction(() -> modalOverlay.setVisibility(View.GONE)).start();
        host.onFocusChangedByBar();
    }

    private void renderModalActions() {
        modalActionsRow.removeAllViews();
        for (int i = 0; i < modalActions.size(); i++) {
            ModalAction a = modalActions.get(i);
            TextView btn = new TextView(context);
            btn.setText(a.label);
            btn.setTypeface(Fonts.outfit(context, 400));
            btn.setTextSize(12.5f);
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            btn.setTextColor(a.danger ? 0xFFFF9B9B : 0xFFFFFFFF);
            int padH = Math.round(dp(14));
            btn.setPadding(padH, 0, padH, 0);
            btn.setMinimumWidth(Math.round(dp(64)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, Math.round(dp(36)));
            if (i > 0) lp.setMarginStart(Math.round(dp(8)));
            btn.setLayoutParams(lp);
            btn.setBackgroundResource(i == modalActionIdx ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
            modalActionsRow.addView(btn);
        }
    }

    private void updateModalActionFocus() {
        for (int i = 0; i < modalActionsRow.getChildCount(); i++) {
            modalActionsRow.getChildAt(i).setBackgroundResource(
                    i == modalActionIdx ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
        }
    }

    private boolean handleModalKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                closeModal();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (modalActionIdx > 0) {
                    modalActionIdx--;
                    updateModalActionFocus();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (modalActionIdx < modalActions.size() - 1) {
                    modalActionIdx++;
                    updateModalActionFocus();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (modalActionIdx >= 0 && modalActionIdx < modalActions.size()) {
                    modalActions.get(modalActionIdx).run.run();
                }
                return true;
            default:
                return true;
        }
    }

    // ---------------------------------------------------------------- modal bodies

    private void refreshWeatherAsync(boolean showToast) {
        if (weatherLoading) return;
        weatherLoading = true;
        updateChipTexts();
        if (modalOpen && LauncherAddons.MOD_WEATHER.equals(openModuleId) && weatherData == null) {
            modalBody.setText("Detecting city and fetching live forecast from Open-Meteo...");
        }
        io.execute(() -> {
            try {
                LauncherAddons.WeatherData fresh = LauncherAddons.fetchWeather(context);
                main.post(() -> {
                    weatherLoading = false;
                    weatherData = fresh;
                    updateChipTexts();
                    if (modalOpen && LauncherAddons.MOD_WEATHER.equals(openModuleId)) {
                        populateWeatherModalBody();
                    }
                    if (showToast) {
                        Toast.makeText(context, "Weather updated: " + fresh.city, Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    weatherLoading = false;
                    updateChipTexts();
                    if (modalOpen && LauncherAddons.MOD_WEATHER.equals(openModuleId)) {
                        modalBody.setText("Could not fetch weather right now.\nError: " + e.getMessage()
                                + (weatherData != null ? "\n\nShowing last cached data for " + weatherData.city + "." : ""));
                    }
                    if (showToast) {
                        Toast.makeText(context, "Weather update failed", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private String weatherSubtitleText() {
        String loc = LauncherPrefs.isWeatherManualEnabled(context)
                ? ("Manual: " + LauncherPrefs.getWeatherCityName(context))
                : "Auto IP city";
        return loc + " • US AQI • 3-Day Forecast";
    }

    private void populateWeatherModalBody() {
        if (weatherData == null) {
            modalBody.setText("Fetching live weather from Open-Meteo (no API key needed)...");
            return;
        }
        LauncherAddons.WeatherData w = weatherData;
        String updated = new SimpleDateFormat("h:mm a", Locale.US).format(new Date(w.updatedMs));
        StringBuilder sb = new StringBuilder();
        sb.append(w.icon).append("  ").append(w.tempC).append("°C  •  ").append(w.desc)
                .append("  (").append(w.city).append(")\n");
        sb.append("Feels like: ").append(w.feelsLikeC).append("°C    •    Humidity: ")
                .append(w.humidity).append("%    •    Wind: ").append(w.windKmh).append(" km/h\n");
        sb.append("US AQI: ").append(LauncherAddons.aqiLabel(w.usAqi)).append("    •    Updated ").append(updated);
        if (!w.forecast.isEmpty()) {
            sb.append("\n\n3-Day Forecast\n");
            for (LauncherAddons.ForecastDay d : w.forecast) {
                sb.append(String.format(Locale.US, "•  %-6s  %s  %-16s  %d° / %d°  (%d%% rain)\n",
                        d.dayLabel, d.icon, d.desc, d.highC, d.lowC, d.rainPct));
            }
        }
        modalBody.setText(sb.toString().trim());
    }

    private void populateCapacityModalBody() {
        LauncherAddons.CapacityInfo c = LauncherAddons.readCapacity(context);
        String sb = "RAM Memory\n"
                + "•  Used: " + LauncherAddons.formatGb(c.ramUsedBytes) + " / "
                + LauncherAddons.formatGb(c.ramTotalBytes) + " (" + c.ramUsedPct + "%)\n"
                + "•  Available: " + LauncherAddons.formatGb(c.ramAvailBytes) + "\n\n"
                + "Internal Storage (/data)\n"
                + "•  Free: " + LauncherAddons.formatGb(c.storageFreeBytes) + " / "
                + LauncherAddons.formatGb(c.storageTotalBytes) + " (" + c.storageUsedPct + "% used)\n\n"
                + "System\n"
                + "•  Device: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "•  Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")  •  Uptime: "
                + LauncherAddons.formatUptime();
        modalBody.setText(sb);
    }

    private void populateSleepModalBody() {
        long end = LauncherPrefs.getSleepEndMs(context);
        if (end > System.currentTimeMillis()) {
            modalBody.setText("Active countdown:  " + LauncherAddons.formatCountdown(end - System.currentTimeMillis())
                    + "\n\nAt 1 minute remaining, a warning card appears with a +15 min button."
                    + "\nWhen time hits 0, media pauses and the screen turns pure OLED black.");
        } else {
            modalBody.setText("Sleep Timer is currently Off.\n\nSelect a duration below to start the countdown.");
        }
    }

    private void populateBrightnessModalBody() {
        int dim = LauncherPrefs.getBrightnessDimPct(context);
        boolean night = LauncherPrefs.isNightMode(context);
        modalBody.setText("Dimmer level:  " + (dim == 0 ? "Normal (0%)" : ("-" + dim + "%"))
                + "\nWarm Night Mode tint:  " + (night ? "On (Amber)" : "Off")
                + "\n\nAdjust dimmer darkness or toggle warm amber eye-comfort tint for late-night viewing.");
    }

    private void setQuietCap(int capPct) {
        LauncherPrefs.setQuietCapPct(context, capPct);
        boolean clamped = LauncherAddons.enforceQuietCap(context);
        updateChipTexts();
        populateQuietModalBody();
        String msg = capPct <= 0 ? "Quiet Hours cap disabled"
                : ("Volume cap set to " + capPct + "%" + (clamped ? " (clamped)" : ""));
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
    }

    private void populateQuietModalBody() {
        int cap = LauncherPrefs.getQuietCapPct(context);
        int cur = LauncherAddons.currentVolumePct(context);
        modalBody.setText("Max Media Volume Cap:  " + (cap <= 0 ? "Off" : (cap + "%"))
                + "\nCurrent Media Volume:  " + cur + "%"
                + "\n\nWhile active, GlassDeck enforces your cap using AudioManager so late-night TV never blasts unexpectedly.");
    }

    private void populateHeadphonesModalBody() {
        LauncherAddons.BtResult res = LauncherAddons.listPairedAudioDevices();
        StringBuilder sb = new StringBuilder();
        if (res.error != null) {
            sb.append(res.error);
        } else if (res.audioDevices.isEmpty() && res.otherDevices.isEmpty()) {
            sb.append("No paired Bluetooth devices found.\nOpen Bluetooth Settings below to pair headphones or speakers.");
        } else {
            if (!res.audioDevices.isEmpty()) {
                sb.append("Paired Audio Devices\n");
                for (String name : res.audioDevices) sb.append("•  🎧  ").append(name).append('\n');
            } else {
                sb.append("No paired Bluetooth headphones or speakers detected yet.\n");
            }
            if (!res.otherDevices.isEmpty()) {
                sb.append("\nOther Paired Devices\n");
                for (String name : res.otherDevices) sb.append("•  ").append(name).append('\n');
            }
        }
        modalBody.setText(sb.toString().trim());
    }

    private void populatePhotoSaverModalBody() {
        boolean showClock = LauncherPrefs.isPhotoSaverClock(context);
        modalBody.setText("Corner clock:  " + (showClock ? "Shown" : "Hidden")
                + "\nSource:  /sdcard/Pictures/ (falls back to theme & bundled wallpapers if empty)"
                + "\n\nImages smoothly crossfade every 8 seconds. Press any remote key to return Home.");
    }

    private void populateClockSaverModalBody() {
        boolean idle = LauncherPrefs.isClockSaverIdleEnabled(context);
        modalBody.setText("5-Minute Idle Trigger:  " + (idle ? "On" : "Off")
                + "\n\nDisplays a minimalist thin clock on pure #000000 OLED black, drifting every 20 seconds to prevent burn-in."
                + " Press any remote key to exit.");
    }

    private void populateGlowModalBody() {
        boolean on = LauncherPrefs.isAppGlowEnabled(context);
        modalBody.setText("Ambient App-Glow is currently " + (on ? "ON" : "OFF") + "."
                + "\n\nTints a soft radial ellipse behind the dock using the dominant color of the focused app icon or banner.");
    }

    private void populateRamCleanerModalBody(String lastCleanSummary) {
        LauncherAddons.CapacityInfo c = LauncherAddons.readCapacity(context);
        StringBuilder sb = new StringBuilder();
        sb.append("RAM:  ").append(LauncherAddons.formatGb(c.ramAvailBytes)).append(" free / ")
                .append(LauncherAddons.formatGb(c.ramTotalBytes)).append(" total (")
                .append(c.ramUsedPct).append("% used)\n");
        sb.append("Storage:  ").append(LauncherAddons.formatGb(c.storageFreeBytes)).append(" free / ")
                .append(LauncherAddons.formatGb(c.storageTotalBytes)).append(" total (")
                .append(c.storageUsedPct).append("% used)");
        if (lastCleanSummary != null && !lastCleanSummary.isEmpty()) {
            sb.append("\n\n").append(lastCleanSummary);
        } else {
            sb.append("\n\nClean RAM closes idle background user apps while protecting GlassDeck and critical Fire OS services.");
        }
        modalBody.setText(sb.toString());
    }

    private float dp(float v) {
        return v * density;
    }
}
