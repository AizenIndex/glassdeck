package com.ivantrj.glasslauncher;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Apple TV style home screen.
 *
 * Focus is handled here, not by Android's focus search, so D-pad movement is
 * deterministic: three zones (top bar, dock, grid), Up/Down move exactly one
 * row, and the ends of a row never fall through to another zone.
 */
public class HomeActivity extends Activity {

    private static final int TOP = 0, DOCK = 1, GRID = 2, ADDONS = 3;
    private static final int PILL_INPUTS = 0, PILL_WIFI = 1, PILL_MENU = 2;
    private static final int NEUTRAL_GLOW = 0xFF8E8E9E;
    private static final int REQ_STORAGE = 101;
    private static final int REQ_BACKUP_STORAGE = 102;
    private static final int REQ_RESTORE_STORAGE = 103;
    private static final int REQ_ADDON_STORAGE = 104;
    private static final int REQ_CLEANER_STORAGE = 105;
    private static final int LONG_PRESS_MS = Math.max(500, ViewConfiguration.getLongPressTimeout());
    private static final long MENU_OK_GUARD_MS = 350L;

    private static final class MenuEntry {
        final String label;
        final Runnable action; // null = informational row, not selectable

        MenuEntry(String label, Runnable action) {
            this.label = label;
            this.action = action;
        }
    }

    private View root, page, band, glow, skyLayer, pillRow, header;
    private View[] pills;
    private GlassHighlight highlight;
    private TextView greeting, dockTitle, wifiName, arrangeBanner, clockStats;
    private TextClock clockView, dateView, miniRightClock;
    private LinearLayout dockRow, inputsMenu;
    private RecyclerView grid;
    private ImageView wallpaper;
    private GridAdapter adapter;

    private WallpaperOverlay wallpaperOverlay;
    private ManageAppsOverlay manageAppsOverlay;
    private StoreOverlay storeOverlay;
    private RemoteSettingsOverlay remoteSettingsOverlay;
    private StorageCleanerOverlay storageCleanerOverlay;
    private AddonWidgetBar addonWidgetBar;
    private View updateBadgeDot;

    private final List<AppInfo> dockApps = new ArrayList<>();
    private List<AppInfo> gridApps = new ArrayList<>();

    private int columns = LauncherPrefs.DEFAULT_GRID_COLUMNS;
    private Tiles.Metrics dockMetrics;
    private Tiles.Metrics gridMetrics;
    private int zone = DOCK, topIdx = 0, dockIdx = 0, gridIdx = 0;
    private String restoreGridPkg;
    private int gridScrollTarget, gridScrollActual;
    private SpringValue pageSpring;

    private GradientDrawable glowDrawable;
    private int glowColor = NEUTRAL_GLOW;
    private ValueAnimator glowAnimator;

    private boolean menuOpen;
    private int menuIdx;
    private int menuAnchorPill = -1;
    private List<MenuEntry> menuEntries = new ArrayList<>();

    private boolean arrangeMode;
    private boolean okTracking;
    private boolean okLongPressed;
    private boolean ignoreNextOkUp;
    private boolean menuOkArmed;
    private boolean arrangeOkArmed;
    private long menuOpenedAtMs;
    private long arrangeOpenedAtMs;
    private final Runnable okLongPressRunnable = () -> {
        if (okTracking && !arrangeMode && !menuOpen && (zone == DOCK || zone == GRID)) {
            okLongPressed = true;
            okTracking = false;
            ignoreNextOkUp = true;
            openAppContextMenu();
        }
    };

    private boolean stopped = true;
    private boolean isResumed;
    private boolean needsResumeReload = false;
    private final List<View> menuRowViews = new ArrayList<>();
    private final Runnable idleClockRunnable = () -> {
        if (!this.stopped
                && LauncherPrefs.isModuleEnabled(this, LauncherAddons.MOD_CLOCK_SAVER)
                && LauncherPrefs.isClockSaverIdleEnabled(this)
                && addonWidgetBar != null && !addonWidgetBar.isAnyOverlayOpen()
                && (storeOverlay == null || !storeOverlay.isOpen())
                && (wallpaperOverlay == null || !wallpaperOverlay.isOpen())
                && (manageAppsOverlay == null || !manageAppsOverlay.isOpen())
                && (remoteSettingsOverlay == null || !remoteSettingsOverlay.isOpen())
                && (storageCleanerOverlay == null || !storageCleanerOverlay.isOpen())
                && !this.menuOpen && !this.arrangeMode) {
            addonWidgetBar.launchClockScreensaver();
        }
    };
    private long loadedConfigStamp;
    private float density;
    private SharedPreferences prefs;
    private WifiManager wifiManager;
    private ConnectivityManager connectivity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final DecelerateInterpolator ease = new DecelerateInterpolator(1.8f);

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("focus", MODE_PRIVATE);
        wifiManager = getApplicationContext().getSystemService(WifiManager.class);
        connectivity = getSystemService(ConnectivityManager.class);

        root = findViewById(R.id.root);
        page = findViewById(R.id.page);
        band = findViewById(R.id.band);
        glow = findViewById(R.id.glow);
        skyLayer = findViewById(R.id.skyLayer);
        highlight = findViewById(R.id.highlight);
        header = findViewById(R.id.header);
        greeting = findViewById(R.id.greeting);
        clockView = findViewById(R.id.clock);
        dateView = findViewById(R.id.date);
        clockStats = findViewById(R.id.clockStats);
        miniRightClock = findViewById(R.id.miniRightClock);
        dockTitle = findViewById(R.id.dockTitle);
        wifiName = findViewById(R.id.wifiName);
        dockRow = findViewById(R.id.dockRow);
        grid = findViewById(R.id.grid);
        inputsMenu = findViewById(R.id.inputsMenu);
        arrangeBanner = findViewById(R.id.arrangeBanner);
        wallpaper = findViewById(R.id.wallpaper);
        pillRow = findViewById(R.id.pills);
        pills = new View[] {findViewById(R.id.pillInputs), findViewById(R.id.pillWifi), findViewById(R.id.pillSettings)};

        greeting.setTypeface(Fonts.outfit(this, 300));
        clockView.setTypeface(Fonts.outfit(this, 120));
        dateView.setTypeface(Fonts.outfit(this, 300));
        clockStats.setTypeface(Fonts.outfit(this, 300));
        miniRightClock.setTypeface(Fonts.outfit(this, 300));
        dockTitle.setTypeface(Fonts.outfit(this, 250));
        arrangeBanner.setTypeface(Fonts.outfit(this, 400));
        for (int i = 0; i < pills.length; i++) {
            final int pillIndex = i;
            pills[i].setOnClickListener(v -> {
                zone = TOP;
                topIdx = pillIndex;
                applyFocus(true);
                activate();
            });
            LinearLayout group = (LinearLayout) pills[i];
            if (group.getChildCount() > 1 && group.getChildAt(1) instanceof TextView) {
                ((TextView) group.getChildAt(1)).setTypeface(Fonts.outfit(this, 400));
            }
        }

        glowDrawable = new GradientDrawable();
        glowDrawable.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glowDrawable.setGradientRadius(480 * density);
        glowDrawable.setGradientCenter(0.5f, 0.5f);
        setGlowColors(glowColor);
        glow.setBackground(glowDrawable);
        glow.setScaleY(0.42f); // squash the circle into a wide ellipse behind the dock

        pageSpring = new SpringValue(240f, 0.92f, v -> page.setTranslationY(-v));

        dockRow.setGravity(Gravity.CENTER_HORIZONTAL);
        columns = LauncherPrefs.getGridColumns(this);
        gridMetrics = Tiles.Metrics.forGrid(density, columns);

        adapter = new GridAdapter(grid);
        adapter.setTileMetrics(gridMetrics);
        grid.setLayoutManager(new GridLayoutManager(this, columns));
        grid.setItemAnimator(null);
        grid.setHasFixedSize(true);
        grid.setAdapter(adapter);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView rv, int dx, int dy) { gridScrollActual += dy; }
        });

        applyThemeVisuals();

        wallpaperOverlay = new WallpaperOverlay(
                this,
                findViewById(R.id.wallpaperPanel),
                findViewById(R.id.wallpaperList),
                findViewById(R.id.wallpaperTitle),
                findViewById(R.id.wallpaperSubtitle),
                wallpaper,
                io,
                main,
                new WallpaperOverlay.Host() {
                    @Override public void requestStoragePermission() {
                        HomeActivity.this.requestPermissions(new String[] {
                                Manifest.permission.READ_EXTERNAL_STORAGE,
                                Manifest.permission.WRITE_EXTERNAL_STORAGE
                        }, REQ_STORAGE);
                    }
                    @Override public void onWallpaperOverlayClosed() {
                        afterLayout(() -> applyFocus(false));
                    }
                }
        );

        manageAppsOverlay = new ManageAppsOverlay(
                this,
                findViewById(R.id.manageAppsPanel),
                findViewById(R.id.manageAppsList),
                findViewById(R.id.manageAppsTitle),
                findViewById(R.id.manageAppsSubtitle),
                io,
                main,
                new ManageAppsOverlay.Host() {
                    @Override public void onAppsConfigurationChanged() {
                        loadApps();
                    }
                    @Override public void onManageAppsClosed() {
                        afterLayout(() -> applyFocus(false));
                    }
                }
        );

        addonWidgetBar = new AddonWidgetBar(this, root, io, main, new AddonWidgetBar.Host() {
            @Override public void onGlowSettingChanged() {
                applyThemeVisuals();
                updateDockTitle(true);
            }
            @Override public void onDisplayOverlayChanged() {
                // overlays applied directly by AddonWidgetBar
            }
            @Override public void onOpenBluetoothSettings() {
                launchFireSetting(
                        "com.amazon.tv.settings.v2.tv.controllers_bluetooth_devices.ControllersAndBluetoothActivity",
                        Settings.ACTION_BLUETOOTH_SETTINGS);
            }
            @Override public void onOpenStorageCleaner() {
                if (storageCleanerOverlay != null) {
                    storageCleanerOverlay.open();
                }
            }
            @Override public void onWidgetsChanged() {
                if (zone == ADDONS && !addonWidgetBar.hasWidgets()) {
                    zone = !dockApps.isEmpty() ? DOCK : (gridApps.isEmpty() ? TOP : GRID);
                }
                updateDockGeometry();
            }
            @Override public void onFocusChangedByBar() {
                afterLayout(() -> applyFocus(false));
            }
        });

        storeOverlay = new StoreOverlay(this, root, main, new StoreOverlay.Host() {
            @Override public void onThemeApplied() {
                applyThemeVisuals();
                loadWallpaper();
                loadApps();
            }
            @Override public void onSettingsChanged() {
                applyThemeVisuals();
                afterLayout(() -> applyFocus(false));
            }
            @Override public void onModulesChanged() {
                addonWidgetBar.rebuild();
                applyThemeVisuals();
                updateDockTitle(true);
                afterLayout(() -> applyFocus(false));
            }
            @Override public void onOpenModule(String moduleId) {
                if (addonWidgetBar != null) {
                    addonWidgetBar.openModuleModal(moduleId);
                }
            }
            @Override public void onOpenRemoteSettings() {
                if (remoteSettingsOverlay != null) {
                    remoteSettingsOverlay.open();
                }
            }
            @Override public void onOpenStorageCleaner() {
                if (storageCleanerOverlay != null) {
                    storageCleanerOverlay.open();
                }
            }
            @Override public void onUpdateBadgeChanged() {
                updateSettingsBadge();
            }
            @Override public void requestBackupStoragePermission() {
                HomeActivity.this.requestPermissions(
                        SettingsBackupManager.requiredStoragePermissions(), REQ_BACKUP_STORAGE);
            }
            @Override public void requestRestoreStoragePermission() {
                HomeActivity.this.requestPermissions(
                        SettingsBackupManager.requiredStoragePermissions(), REQ_RESTORE_STORAGE);
            }
            @Override public void requestAddonStoragePermission() {
                HomeActivity.this.requestPermissions(
                        SettingsBackupManager.requiredStoragePermissions(), REQ_ADDON_STORAGE);
            }
            @Override public void onSettingsRestored() {
                applyThemeVisuals();
                loadWallpaper();
                loadApps();
                if (addonWidgetBar != null) addonWidgetBar.rebuild();
                updateDockTitle(true);
                HomeButtonService.notifySettingsRestored(HomeActivity.this);
                afterLayout(() -> applyFocus(false));
            }
            @Override public void onStoreClosed() {
                afterLayout(() -> applyFocus(false));
            }
        });

        remoteSettingsOverlay = new RemoteSettingsOverlay(this, (ViewGroup) root, io, main, () -> {
            afterLayout(() -> applyFocus(false));
        });

        storageCleanerOverlay = new StorageCleanerOverlay(this, (ViewGroup) root, io, main,
                new StorageCleanerOverlay.Host() {
                    @Override public void requestStoragePermission() {
                        HomeActivity.this.requestPermissions(
                                SettingsBackupManager.requiredStoragePermissions(), REQ_CLEANER_STORAGE);
                    }
                    @Override public void onStorageCleanerClosed() {
                        afterLayout(() -> applyFocus(false));
                    }
                });

        // Subtle 6dp cyan dot badge positioned on the 3-dot Settings pill when an OTA update is available
        updateBadgeDot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(0xFF38BDF8);
        updateBadgeDot.setBackground(dotBg);
        updateBadgeDot.setVisibility(View.GONE);
        int dotSize = Math.round(dp(6));
        ((ViewGroup) page).addView(updateBadgeDot, new FrameLayout.LayoutParams(dotSize, dotSize));

        // The Wi-Fi pill changes width with the network name: keep the highlight on it
        pillRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (zone == TOP) moveHighlight();
            positionUpdateBadge();
        });

        zone = prefs.getInt("zone", DOCK) == GRID ? GRID : DOCK;
        dockIdx = prefs.getInt("dockIdx", 0);
        topIdx = prefs.getInt("topIdx", 0);
        restoreGridPkg = prefs.getString("gridPkg", null);

        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addDataScheme("package");
        registerReceiver(packageReceiver, pkgFilter);

        Wallpapers.ensureCustomFolderExists(this);
        loadApps();
    }

    @Override
    protected void onStart() {
        super.onStart();
        stopped = false;
        IntentFilter timeFilter = new IntentFilter(Intent.ACTION_TIME_TICK);
        timeFilter.addAction(Intent.ACTION_TIME_CHANGED);
        timeFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(timeReceiver, timeFilter);
        connectivity.registerDefaultNetworkCallback(networkCallback);
        updateGreeting();
        updateClockStats();
        updateSkyGradient();
        updateWifi();
        loadWallpaper();
        if (addonWidgetBar != null) addonWidgetBar.onStart();
        updateSettingsBadge();
        AppUpdateManager.checkIfDueInBackground(this, main, this::updateSettingsBadge);
        resetIdleTimer();
        if (configStamp() != loadedConfigStamp) {
            LauncherPrefs.syncExternalConfigFiles(this);
            loadApps();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        overridePendingTransition(0, 0);
        isResumed = true;
        HomeButtonService.notifyHomeResumed();
        if (needsResumeReload) {
            needsResumeReload = false;
            if (!arrangeMode) loadApps();
        }
        if (remoteSettingsOverlay != null && remoteSettingsOverlay.isOpen()) {
            remoteSettingsOverlay.refreshStatus();
        }
        resetIdleTimer();
        scheduleHomeFirstFrameDrawn();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        HomeButtonService.notifyHomeFocusChanged(hasFocus && isResumed && hasWindowFocus());
        if (hasFocus) {
            scheduleHomeFirstFrameDrawn();
        }
    }

    private void scheduleHomeFirstFrameDrawn() {
        View decor = getWindow() != null ? getWindow().getDecorView() : null;
        if (decor != null) {
            decor.postOnAnimation(HomeButtonService::onHomeFirstFrameDrawn);
        } else {
            HomeButtonService.onHomeFirstFrameDrawn();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopped = true;
        main.removeCallbacks(idleClockRunnable);
        if (addonWidgetBar != null) addonWidgetBar.onStop();
        unregisterReceiver(timeReceiver);
        connectivity.unregisterNetworkCallback(networkCallback);
    }

    @Override
    protected void onPause() {
        super.onPause();
        isResumed = false;
        HomeButtonService.notifyHomePaused();
        cancelOkTracking();
        needsResumeReload = true;
        if (arrangeMode) saveOrderOnly();
        SharedPreferences.Editor e = prefs.edit()
                .putInt("zone", zone)
                .putInt("dockIdx", dockIdx)
                .putInt("topIdx", topIdx);
        if (gridIdx < gridApps.size()) e.putString("gridPkg", gridApps.get(gridIdx).packageName);
        e.apply();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelOkTracking();
        main.removeCallbacks(idleClockRunnable);
        unregisterReceiver(packageReceiver);
        if (addonWidgetBar != null) addonWidgetBar.destroy();
        if (storeOverlay != null) storeOverlay.destroy();
        io.shutdownNow();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            Wallpapers.ensureCustomFolderExists(this);
            if (wallpaperOverlay.isOpen()) wallpaperOverlay.reloadItems();
            Toast.makeText(this, "Custom wallpaper folder ready", Toast.LENGTH_SHORT).show();
        } else if (requestCode == REQ_BACKUP_STORAGE) {
            if (SettingsBackupManager.hasStoragePermission(this)) {
                if (storeOverlay != null) storeOverlay.onStoragePermissionGrantedForBackup();
            } else {
                if (storeOverlay != null) {
                    storeOverlay.onStoragePermissionDenied("Storage permission denied — needed to back up settings");
                }
            }
        } else if (requestCode == REQ_RESTORE_STORAGE) {
            if (SettingsBackupManager.hasStoragePermission(this)) {
                if (storeOverlay != null) storeOverlay.onStoragePermissionGrantedForRestore();
            } else {
                if (storeOverlay != null) {
                    storeOverlay.onStoragePermissionDenied("Storage permission denied — needed to restore settings");
                }
            }
        } else if (requestCode == REQ_ADDON_STORAGE) {
            if (SettingsBackupManager.hasStoragePermission(this)) {
                if (storeOverlay != null) storeOverlay.onStoragePermissionGrantedForAddon();
            } else {
                if (storeOverlay != null) {
                    storeOverlay.onStoragePermissionDenied("Storage permission denied — needed to save APKs to Download/GlassDeck/apks");
                }
            }
        } else if (requestCode == REQ_CLEANER_STORAGE) {
            if (SettingsBackupManager.hasStoragePermission(this)) {
                if (storageCleanerOverlay != null) storageCleanerOverlay.onStoragePermissionGranted();
            } else {
                Toast.makeText(this, "Storage permission needed to scan Download/Pictures/Movies", Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Home pressed. From an app: keep the remembered focus. Already home: go back to the dock. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        overridePendingTransition(0, 0);
        HomeButtonService.notifyHomeResumed();
        if (intent.getBooleanExtra("reload", false)) { // sent by configure.sh
            LauncherPrefs.syncExternalConfigFiles(this);
            loadApps();
            loadWallpaper();
            scheduleHomeFirstFrameDrawn();
            return;
        }
        boolean wasVisible = !stopped;
        if (addonWidgetBar != null) addonWidgetBar.closeAllOverlays();
        if (arrangeMode) exitArrangeMode(true);
        if (wallpaperOverlay.isOpen()) wallpaperOverlay.close(true);
        if (manageAppsOverlay.isOpen()) manageAppsOverlay.close();
        if (storeOverlay.isOpen()) storeOverlay.close();
        if (remoteSettingsOverlay != null && remoteSettingsOverlay.isOpen()) remoteSettingsOverlay.close();
        if (storageCleanerOverlay != null && storageCleanerOverlay.isOpen()) storageCleanerOverlay.close();
        closeMenu();
        resetIdleTimer();
        if (wasVisible && !dockApps.isEmpty()) {
            zone = DOCK;
            applyFocus(true);
        }
        scheduleHomeFirstFrameDrawn();
    }

    // ---------------------------------------------------------------- apps

    private void loadApps() {
        if (arrangeMode) return;
        loadedConfigStamp = configStamp();
        Context app = getApplicationContext();
        io.execute(() -> {
            AppLoader.Result result = AppLoader.load(app);
            main.post(() -> onAppsLoaded(result));
        });
    }

    private void onAppsLoaded(AppLoader.Result result) {
        if (arrangeMode) return;
        String gridPkg = restoreGridPkg;
        if (gridPkg == null && gridIdx < gridApps.size()) gridPkg = gridApps.get(gridIdx).packageName;
        restoreGridPkg = null;

        boolean dockRowEnabled = LauncherPrefs.isDockRowEnabled(this);
        int rowsBelowDock = LauncherPrefs.getRowsBelowDock(this);

        dockApps.clear();
        if (dockRowEnabled) {
            dockApps.addAll(result.dock);
            gridApps = result.grid;
        } else {
            List<AppInfo> combined = new ArrayList<>(result.dock.size() + result.grid.size());
            combined.addAll(result.dock);
            combined.addAll(result.grid);
            gridApps = combined;
        }
        rebuildDockViews();
        adapter.setApps(gridApps);

        dockIdx = clamp(dockIdx, 0, dockApps.size() - 1);
        int found = -1;
        for (int i = 0; gridPkg != null && i < gridApps.size(); i++) {
            if (gridApps.get(i).packageName.equals(gridPkg)) found = i;
        }
        gridIdx = clamp(found >= 0 ? found : gridIdx, 0, gridApps.size() - 1);
        if (!dockRowEnabled && zone == DOCK) zone = gridApps.isEmpty() ? TOP : GRID;
        if (zone == GRID && gridApps.isEmpty()) zone = dockApps.isEmpty() ? TOP : DOCK;
        if (zone == DOCK && dockApps.isEmpty()) zone = gridApps.isEmpty() ? TOP : GRID;

        // Place the highlight only once the new tiles have real positions
        afterLayout(() -> applyFocus(false));
    }

    private void rebuildDockViews() {
        dockRow.removeAllViews();
        int dockSlots = Math.max(LauncherPrefs.getDockCount(this), dockApps.size());
        dockMetrics = Tiles.Metrics.forDock(density, dockSlots);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (AppInfo app : dockApps) {
            View cell = inflater.inflate(R.layout.item_tile, dockRow, false);
            Tiles.applyMetrics(cell, dockMetrics);
            Tiles.bind(cell, app);
            dockRow.addView(cell);
        }
        updateDockGeometry();
    }

    private void updateDockGeometry() {
        if (dockMetrics == null) return;
        int padV = dockMetrics.bandPadV;
        int padH = dockMetrics.bandPadH;
        int bandBottomPx = Math.round(dp(515));
        int bandH = dockMetrics.tileH + 2 * padV;
        int bandTop = bandBottomPx - bandH;
        int bandW = Math.round(dp(816)) + 2 * padH;

        FrameLayout.LayoutParams bandLp = (FrameLayout.LayoutParams) band.getLayoutParams();
        bandLp.width = bandW;
        bandLp.height = bandH;
        bandLp.topMargin = bandTop;
        band.setLayoutParams(bandLp);

        dockRow.setPadding(0, padV, 0, padV);
        FrameLayout.LayoutParams dockLp = (FrameLayout.LayoutParams) dockRow.getLayoutParams();
        dockLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        dockLp.topMargin = bandTop;
        dockRow.setLayoutParams(dockLp);

        FrameLayout.LayoutParams titleLp = (FrameLayout.LayoutParams) dockTitle.getLayoutParams();
        titleLp.topMargin = Math.max(Math.round(dp(180)), bandTop - Math.round(dp(68)));
        dockTitle.setLayoutParams(titleLp);

        if (addonWidgetBar != null) {
            View scroll = addonWidgetBar.getScrollView();
            FrameLayout.LayoutParams wLp = (FrameLayout.LayoutParams) scroll.getLayoutParams();
            wLp.width = Math.round(dp(460));
            if (LauncherPrefs.isDockRowEnabled(this)) {
                wLp.topMargin = Math.max(Math.round(dp(188)), bandTop - Math.round(dp(44)));
            } else {
                wLp.topMargin = Math.round(dp(160));
            }
            scroll.setLayoutParams(wLp);
        }
    }

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            loadApps();
            if (storeOverlay != null && storeOverlay.isOpen()) {
                storeOverlay.refreshInstallStates();
            }
        }
    };

    // ---------------------------------------------------------------- keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        int action = event.getAction();

        // Any key exits screensaver / sleep mode
        if (addonWidgetBar != null && addonWidgetBar.isScreensaverOpen()) {
            if (action == KeyEvent.ACTION_DOWN) {
                addonWidgetBar.handleOverlayKey(key);
                resetIdleTimer();
            }
            return true;
        }

        if (action == KeyEvent.ACTION_DOWN) {
            resetIdleTimer();
            if ((key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN)
                    && LauncherPrefs.isModuleEnabled(this, LauncherAddons.MOD_QUIET)
                    && LauncherPrefs.getQuietCapPct(this) > 0) {
                main.postDelayed(() -> {
                    if (LauncherAddons.enforceQuietCap(this)) {
                        Toast.makeText(this, "Volume capped at "
                                + LauncherPrefs.getQuietCapPct(this) + "% (Quiet Hours)", Toast.LENGTH_SHORT).show();
                    }
                }, 60L);
            }
        }

        if (addonWidgetBar != null && addonWidgetBar.isAnyOverlayOpen()) {
            if (action == KeyEvent.ACTION_DOWN) addonWidgetBar.handleOverlayKey(key);
            return true;
        }

        if (!handles(key)) return super.dispatchKeyEvent(event);

        if (ignoreNextOkUp && isOkKey(key)) {
            if (action == KeyEvent.ACTION_UP || action == KeyEvent.ACTION_MULTIPLE) {
                ignoreNextOkUp = false;
            }
            return true;
        }

        if (wallpaperOverlay.isOpen()) {
            if (action == KeyEvent.ACTION_DOWN) wallpaperOverlay.onKeyDown(key);
            return true;
        }
        if (manageAppsOverlay.isOpen()) {
            if (action == KeyEvent.ACTION_DOWN) manageAppsOverlay.onKeyDown(key);
            return true;
        }
        if (storeOverlay.isOpen()) {
            if (action == KeyEvent.ACTION_DOWN) storeOverlay.onKeyDown(key);
            return true;
        }
        if (remoteSettingsOverlay != null && remoteSettingsOverlay.isOpen()) {
            if (action == KeyEvent.ACTION_DOWN) remoteSettingsOverlay.onKeyDown(key);
            return true;
        }
        if (storageCleanerOverlay != null && storageCleanerOverlay.isOpen()) {
            if (action == KeyEvent.ACTION_DOWN) storageCleanerOverlay.onKeyDown(key);
            return true;
        }
        if (menuOpen) {
            if (isOkKey(key)) {
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (SystemClock.uptimeMillis() - menuOpenedAtMs >= MENU_OK_GUARD_MS) {
                        menuOkArmed = true;
                    }
                } else if (action == KeyEvent.ACTION_UP) {
                    boolean shouldActivate = menuOkArmed && !event.isCanceled();
                    menuOkArmed = false;
                    if (shouldActivate) menuKey(key);
                } else if (action != KeyEvent.ACTION_DOWN) {
                    menuOkArmed = false;
                }
                return true;
            }
            menuOkArmed = false;
            if (action == KeyEvent.ACTION_DOWN) menuKey(key);
            return true;
        }
        if (arrangeMode) {
            if (isOkKey(key)) {
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (SystemClock.uptimeMillis() - arrangeOpenedAtMs >= MENU_OK_GUARD_MS) {
                        arrangeOkArmed = true;
                    }
                } else if (action == KeyEvent.ACTION_UP) {
                    boolean shouldExit = arrangeOkArmed && !event.isCanceled();
                    arrangeOkArmed = false;
                    if (shouldExit) arrangeKey(key);
                } else if (action != KeyEvent.ACTION_DOWN) {
                    arrangeOkArmed = false;
                }
                return true;
            }
            arrangeOkArmed = false;
            if (action == KeyEvent.ACTION_DOWN) arrangeKey(key);
            return true;
        }

        if (isOkKey(key)) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (zone == TOP || zone == ADDONS) {
                    activate();
                } else {
                    okTracking = true;
                    okLongPressed = false;
                    main.removeCallbacks(okLongPressRunnable);
                    main.postDelayed(okLongPressRunnable, LONG_PRESS_MS);
                }
            } else if (action == KeyEvent.ACTION_UP) {
                boolean shouldActivate = okTracking && !okLongPressed;
                cancelOkTracking();
                if (shouldActivate && !event.isCanceled()) activate();
            } else if (action != KeyEvent.ACTION_DOWN) {
                cancelOkTracking();
            }
            return true;
        }

        if (action != KeyEvent.ACTION_DOWN) return true;
        cancelOkTracking();

        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: left(); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: right(); break;
            case KeyEvent.KEYCODE_DPAD_UP: up(); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: down(); break;
            case KeyEvent.KEYCODE_BACK: back(); break;
            case KeyEvent.KEYCODE_MENU:
                if (zone == DOCK || zone == GRID) openAppContextMenu();
                else openThreeDotMenu();
                break;
        }
        return true;
    }

    private static boolean isOkKey(int key) {
        return key == KeyEvent.KEYCODE_DPAD_CENTER
                || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER
                || key == KeyEvent.KEYCODE_BUTTON_A;
    }

    private void cancelOkTracking() {
        okTracking = false;
        menuOkArmed = false;
        arrangeOkArmed = false;
        ignoreNextOkUp = false;
        main.removeCallbacks(okLongPressRunnable);
    }

    private static boolean handles(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_MENU:
                return true;
            default:
                return false;
        }
    }

    private void left() {
        if (zone == TOP) {
            int prev = findVisiblePill(topIdx - 1, -1);
            if (prev >= 0) topIdx = prev;
            else return;
        } else if (zone == ADDONS) {
            if (addonWidgetBar == null || !addonWidgetBar.moveLeft()) return;
        } else if (zone == DOCK && dockIdx > 0) dockIdx--;
        else if (zone == GRID && gridIdx % columns > 0) gridIdx--;
        else return;
        applyFocus(true);
    }

    private void right() {
        if (zone == TOP) {
            int next = findVisiblePill(topIdx + 1, 1);
            if (next >= 0) topIdx = next;
            else return;
        } else if (zone == ADDONS) {
            if (addonWidgetBar == null || !addonWidgetBar.moveRight()) return;
        } else if (zone == DOCK && dockIdx < dockApps.size() - 1) dockIdx++;
        else if (zone == GRID && gridIdx % columns < columns - 1 && gridIdx + 1 < gridApps.size()) gridIdx++;
        else return;
        applyFocus(true);
    }

    private void up() {
        boolean dockRowEnabled = LauncherPrefs.isDockRowEnabled(this);
        boolean hasAddons = addonWidgetBar != null && addonWidgetBar.hasWidgets();
        if (zone == TOP) return;
        if (zone == ADDONS) {
            zone = TOP;
            ensureValidTopIdx();
        } else if (zone == DOCK) {
            if (hasAddons) {
                zone = ADDONS;
            } else {
                zone = TOP;
                ensureValidTopIdx();
            }
        } else if (gridIdx >= columns) {
            gridIdx -= columns;
        } else if (dockRowEnabled && !dockApps.isEmpty()) {
            zone = DOCK;
            dockIdx = Math.min(gridIdx % columns, dockApps.size() - 1);
        } else if (hasAddons) {
            zone = ADDONS;
        } else {
            zone = TOP;
            ensureValidTopIdx();
        }
        applyFocus(true);
    }

    private void down() {
        boolean dockRowEnabled = LauncherPrefs.isDockRowEnabled(this);
        boolean hasAddons = addonWidgetBar != null && addonWidgetBar.hasWidgets();
        if (zone == TOP && hasAddons) {
            zone = ADDONS;
        } else if ((zone == TOP || zone == ADDONS) && dockRowEnabled && !dockApps.isEmpty()) {
            zone = DOCK;
        } else if ((zone == TOP || zone == ADDONS || zone == DOCK) && !gridApps.isEmpty()) {
            int targetCol = zone == DOCK ? Math.min(dockIdx, columns - 1) : 0;
            gridIdx = Math.min(targetCol, gridApps.size() - 1);
            zone = GRID;
        } else if (zone == GRID && gridIdx / columns < (gridApps.size() - 1) / columns) {
            gridIdx = Math.min(gridIdx + columns, gridApps.size() - 1);
        } else {
            return;
        }
        applyFocus(true);
    }

    private int findVisiblePill(int start, int dir) {
        for (int i = start; i >= 0 && i < pills.length; i += dir) {
            if (pills[i].getVisibility() == View.VISIBLE) return i;
        }
        return -1;
    }

    private void ensureValidTopIdx() {
        if (topIdx >= 0 && topIdx < pills.length && pills[topIdx].getVisibility() == View.VISIBLE) return;
        int fallback = findVisiblePill(pills.length - 1, -1);
        if (fallback >= 0) topIdx = fallback;
    }

    private void back() {
        if (zone == DOCK || dockApps.isEmpty()) return;
        zone = DOCK;
        applyFocus(true);
    }

    private void activate() {
        if (zone == TOP) {
            if (topIdx == PILL_INPUTS) openInputsMenu();
            else if (topIdx == PILL_WIFI) openWifiSettings();
            else openThreeDotMenu();
        } else if (zone == ADDONS) {
            if (addonWidgetBar != null) addonWidgetBar.activateFocused();
        } else {
            AppInfo app = focusedApp();
            if (app != null) {
                LauncherPrefs.markIntentionalLaunch(app.packageName);
                if (LauncherPrefs.PKG_APPSTORE.equals(app.packageName)) {
                    openRealAppstore(app.launchIntent);
                } else {
                    launch(app.launchIntent);
                }
            }
        }
    }

    private void openRealAppstore(Intent fallbackIntent) {
        LauncherPrefs.markIntentionalLaunch(LauncherPrefs.PKG_APPSTORE);
        try {
            Intent storeIntent = new Intent("com.amazon.venezia.ade.FEATURED_LAUNCH")
                    .setComponent(new ComponentName(
                            LauncherPrefs.PKG_APPSTORE,
                            "com.amazon.venezia.ade.ADEHomeActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(storeIntent);
            return;
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
        launch(fallbackIntent);
    }

    // ---------------------------------------------------------------- arrange mode

    private void enterArrangeModeFromMenu() {
        if (dockApps.isEmpty() && gridApps.isEmpty()) {
            Toast.makeText(this, "No apps to arrange", Toast.LENGTH_SHORT).show();
            return;
        }
        if (zone == TOP) {
            zone = !dockApps.isEmpty() ? DOCK : GRID;
            if (zone == DOCK) dockIdx = clamp(dockIdx, 0, dockApps.size() - 1);
            else gridIdx = clamp(gridIdx, 0, gridApps.size() - 1);
        }
        enterArrangeMode();
    }

    private void enterArrangeMode() {
        if (zone != DOCK && zone != GRID) return;
        arrangeMode = true;
        arrangeOkArmed = false;
        arrangeOpenedAtMs = SystemClock.uptimeMillis();
        highlight.setArrangeMode(true);
        adapter.setArrangeMode(true);
        arrangeBanner.setVisibility(View.VISIBLE);
        arrangeBanner.setAlpha(0f);
        arrangeBanner.animate().alpha(1f).setDuration(180).start();
        applyFocus(true);
    }

    private void exitArrangeMode(boolean showToast) {
        if (!arrangeMode) return;
        arrangeMode = false;
        saveOrderOnly();
        highlight.setArrangeMode(false);
        adapter.setArrangeMode(false);
        arrangeBanner.animate().alpha(0f).setDuration(140)
                .withEndAction(() -> arrangeBanner.setVisibility(View.GONE)).start();
        applyFocus(true);
        if (showToast) Toast.makeText(this, "App order saved", Toast.LENGTH_SHORT).show();
    }

    private void saveOrderOnly() {
        List<String> dockOrder = new ArrayList<>(dockApps.size());
        for (AppInfo app : dockApps) dockOrder.add(app.packageName);
        LauncherPrefs.saveDockOrder(this, dockOrder);

        List<String> gridOrder = new ArrayList<>(gridApps.size());
        for (AppInfo app : gridApps) gridOrder.add(app.packageName);
        LauncherPrefs.saveGridOrder(this, gridOrder);
    }

    private void arrangeKey(int key) {
        if (isOkKey(key) || key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_MENU) {
            exitArrangeMode(true);
            return;
        }
        if (zone == DOCK) {
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (dockIdx > 0) {
                        swapDock(dockIdx, dockIdx - 1);
                        dockIdx--;
                        applyFocus(true);
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (dockIdx < dockApps.size() - 1) {
                        swapDock(dockIdx, dockIdx + 1);
                        dockIdx++;
                        applyFocus(true);
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (!gridApps.isEmpty()) {
                        int targetGrid = Math.min(dockIdx, Math.min(columns - 1, gridApps.size() - 1));
                        swapDockAndGrid(dockIdx, targetGrid);
                        zone = GRID;
                        gridIdx = targetGrid;
                        applyFocus(true);
                    }
                    break;
            }
        } else if (zone == GRID) {
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (gridIdx % columns > 0) {
                        adapter.swapItems(gridIdx, gridIdx - 1);
                        gridIdx--;
                        applyFocus(true);
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (gridIdx % columns < columns - 1 && gridIdx + 1 < gridApps.size()) {
                        adapter.swapItems(gridIdx, gridIdx + 1);
                        gridIdx++;
                        applyFocus(true);
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (gridIdx >= columns) {
                        adapter.swapItems(gridIdx, gridIdx - columns);
                        gridIdx -= columns;
                        applyFocus(true);
                    } else if (!dockApps.isEmpty()) {
                        int targetDock = Math.min(gridIdx, dockApps.size() - 1);
                        swapDockAndGrid(targetDock, gridIdx);
                        zone = DOCK;
                        dockIdx = targetDock;
                        applyFocus(true);
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (gridIdx / columns < (gridApps.size() - 1) / columns) {
                        int target = Math.min(gridIdx + columns, gridApps.size() - 1);
                        adapter.swapItems(gridIdx, target);
                        gridIdx = target;
                        applyFocus(true);
                    }
                    break;
            }
        }
    }

    private void swapDock(int a, int b) {
        Collections.swap(dockApps, a, b);
        if (a < dockRow.getChildCount()) Tiles.bind(dockRow.getChildAt(a), dockApps.get(a));
        if (b < dockRow.getChildCount()) Tiles.bind(dockRow.getChildAt(b), dockApps.get(b));
    }

    private void swapDockAndGrid(int dIdx, int gIdx) {
        AppInfo fromDock = dockApps.get(dIdx);
        AppInfo fromGrid = gridApps.get(gIdx);
        dockApps.set(dIdx, fromGrid);
        if (dIdx < dockRow.getChildCount()) Tiles.bind(dockRow.getChildAt(dIdx), fromGrid);
        adapter.replaceItem(gIdx, fromDock);
    }

    // ---------------------------------------------------------------- top menus & settings

    private void openInputsMenu() {
        List<MenuEntry> entries = new ArrayList<>();
        for (InputsMenu.Entry e : InputsMenu.load(this)) {
            if (e.actionType == InputsMenu.ACTION_HEADER) {
                entries.add(new MenuEntry(e.label, null));
            } else {
                entries.add(new MenuEntry(e.label, () -> InputsMenu.launch(this, e)));
            }
        }
        openMenu(entries, PILL_INPUTS);
    }

    private void openThreeDotMenu() {
        int currentDockCount = LauncherPrefs.getDockCount(this);
        List<MenuEntry> entries = new ArrayList<>();
        entries.add(new MenuEntry("APPS", null));
        entries.add(new MenuEntry("Arrange Apps", this::enterArrangeModeFromMenu));
        entries.add(new MenuEntry("Manage Apps", () -> manageAppsOverlay.open()));
        entries.add(new MenuEntry("Refresh App List", () -> {
            loadApps();
            Toast.makeText(this, "App list refreshed", Toast.LENGTH_SHORT).show();
        }));
        entries.add(new MenuEntry("APPEARANCE", null));
        entries.add(new MenuEntry("Change Wallpaper", () -> wallpaperOverlay.open()));
        entries.add(new MenuEntry("Dock Size: " + currentDockCount + " apps", () -> {
            int selIdx = 1 + (currentDockCount - LauncherPrefs.MIN_DOCK_SIZE);
            openMenu(loadDockSizeEntries(currentDockCount), PILL_MENU, selIdx);
        }));
        entries.add(new MenuEntry("CUSTOMIZE & CONTROLS", null));
        entries.add(new MenuEntry("Add-ons & Store", () -> storeOverlay.openAddonsTab()));
        boolean hasOta = AppUpdateManager.hasAvailableUpdate(this);
        entries.add(new MenuEntry(hasOta ? "Launcher Settings  \u2022  Update" : "Launcher Settings",
                () -> storeOverlay.openSettingsTab()));
        entries.add(new MenuEntry("Storage Cleaner", () -> {
            if (storageCleanerOverlay != null) storageCleanerOverlay.open();
        }));
        entries.add(new MenuEntry("Remote & Cursor Settings", () -> {
            if (remoteSettingsOverlay != null) remoteSettingsOverlay.open();
        }));
        openMenu(entries, PILL_MENU);
    }

    private List<MenuEntry> loadDockSizeEntries(int currentDockCount) {
        List<MenuEntry> list = new ArrayList<>();
        list.add(new MenuEntry("Dock Size (4–8 apps)", null));
        for (int n = LauncherPrefs.MIN_DOCK_SIZE; n <= LauncherPrefs.MAX_DOCK_SIZE; n++) {
            final int count = n;
            String label = n + " apps" + (n == currentDockCount ? "  ✓" : "");
            list.add(new MenuEntry(label, () -> {
                LauncherPrefs.setDockCount(this, count);
                loadApps();
                Toast.makeText(this, "Dock size: " + count + " apps", Toast.LENGTH_SHORT).show();
            }));
        }
        return list;
    }

    private void launchFireSetting(String fireClass, String fallbackAction) {
        try {
            Intent intent = new Intent().setComponent(new ComponentName("com.amazon.tv.settings.v2", fireClass));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            launch(new Intent(fallbackAction));
        }
    }

    private void openWifiSettings() {
        launchFireSetting("com.amazon.tv.settings.v2.tv.network.NetworkActivity", Settings.ACTION_WIFI_SETTINGS);
    }

    // ---------------------------------------------------------------- tile context menu

    private void openAppContextMenu() {
        AppInfo app = focusedApp();
        if (app == null) return;
        List<MenuEntry> entries = new ArrayList<>();
        entries.add(new MenuEntry(app.label, null));
        entries.add(new MenuEntry("Move", this::enterArrangeMode));
        entries.add(new MenuEntry("Move to Front", this::moveFocusedToFront));
        entries.add(new MenuEntry(zone == DOCK ? "Unpin from Dock" : "Pin to Dock",
                () -> toggleFocusedDockPin(app)));
        entries.add(new MenuEntry("Hide App", () -> hideFocusedApp(app)));
        entries.add(new MenuEntry("App Info", () -> launch(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", app.packageName, null)))));
        if (!isSystemApp(app.packageName)) {
            entries.add(new MenuEntry("Uninstall", () -> launch(new Intent(
                    Intent.ACTION_DELETE,
                    Uri.fromParts("package", app.packageName, null)))));
        }
        openMenuAtFocusedTile(entries);
    }

    private void moveFocusedToFront() {
        if (zone == DOCK) {
            if (dockIdx > 0 && dockIdx < dockApps.size()) {
                AppInfo item = dockApps.remove(dockIdx);
                dockApps.add(0, item);
                rebuildDockViews();
                dockIdx = 0;
                saveOrderOnly();
                applyFocus(true);
            }
            Toast.makeText(this, "Moved to front of Dock", Toast.LENGTH_SHORT).show();
        } else if (zone == GRID) {
            if (gridIdx > 0 && gridIdx < gridApps.size()) {
                AppInfo item = gridApps.remove(gridIdx);
                gridApps.add(0, item);
                adapter.setApps(gridApps);
                gridIdx = 0;
                saveOrderOnly();
                applyFocus(true);
            }
            Toast.makeText(this, "Moved to front", Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleFocusedDockPin(AppInfo app) {
        Boolean res = LauncherPrefs.toggleDockPin(this, app.packageName);
        if (res == null) {
            Toast.makeText(this, "Dock is full (max " + LauncherPrefs.getDockCount(this) + " apps)", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, res ? "Pinned to Dock" : "Unpinned from Dock", Toast.LENGTH_SHORT).show();
        loadApps();
    }

    private void hideFocusedApp(AppInfo app) {
        LauncherPrefs.setAppHidden(this, app.packageName, true);
        Toast.makeText(this, "Hidden: " + app.label, Toast.LENGTH_SHORT).show();
        loadApps();
    }

    private boolean isSystemApp(String packageName) {
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(packageName, 0);
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private AppInfo focusedApp() {
        if (zone == DOCK && dockIdx < dockApps.size()) return dockApps.get(dockIdx);
        if (zone == GRID && gridIdx < gridApps.size()) return gridApps.get(gridIdx);
        return null;
    }

    private void launch(Intent intent) {
        try {
            if (intent != null) {
                String targetPkg = intent.getPackage();
                if (targetPkg == null && intent.getComponent() != null) {
                    targetPkg = intent.getComponent().getPackageName();
                }
                if (targetPkg != null && !targetPkg.equals(getPackageName())) {
                    LauncherPrefs.markIntentionalLaunch(targetPkg);
                }
            }
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "Can't open that here", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------- focus visuals

    private void applyFocus(boolean animate) {
        boolean alwaysNames = LauncherPrefs.isAlwaysShowNames(this);
        for (int i = 0; i < dockRow.getChildCount(); i++) {
            View cell = dockRow.getChildAt(i);
            boolean on = zone == DOCK && i == dockIdx;
            Tiles.setFocused(cell, on, animate, arrangeMode, alwaysNames);
            View label = cell.findViewById(R.id.label);
            if (label != null && dockMetrics != null) {
                label.setVisibility(alwaysNames ? View.VISIBLE : View.GONE);
                if (alwaysNames) {
                    FrameLayout.LayoutParams lLp = (FrameLayout.LayoutParams) label.getLayoutParams();
                    lLp.topMargin = dockMetrics.tileH + Math.round(dp(3));
                    label.setLayoutParams(lLp);
                    ((TextView) label).setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10.5f);
                }
            }
        }
        adapter.setAlwaysShowNames(alwaysNames);
        adapter.setFocused(zone == GRID ? gridIdx : RecyclerView.NO_POSITION);
        if (addonWidgetBar != null) {
            addonWidgetBar.setBarFocused(zone == ADDONS, animate);
        }
        boolean topBarHidden = LauncherPrefs.TOP_BAR_HIDDEN.equals(LauncherPrefs.getTopBarStyle(this));
        for (int i = 0; i < pills.length; i++) {
            boolean on = zone == TOP && i == topIdx;
            float s = on ? 1.06f : 1f;
            float targetAlpha = (topBarHidden && i == PILL_MENU && !on) ? 0.30f : 1f;
            pills[i].animate().scaleX(s).scaleY(s).alpha(targetAlpha)
                    .setDuration(animate ? 200 : 0).setInterpolator(ease).start();
        }
        highlight.setVisibility(zone == ADDONS ? View.INVISIBLE : View.VISIBLE);

        // Down from the dock slides the whole page up; deeper rows scroll the grid itself
        boolean dockRowEnabled = LauncherPrefs.isDockRowEnabled(this);
        int rowsBelowDock = LauncherPrefs.getRowsBelowDock(this);
        boolean collapseGridAtRest = dockRowEnabled && rowsBelowDock == 0;
        if (collapseGridAtRest) {
            boolean showGrid = (zone == GRID) && !gridApps.isEmpty();
            grid.animate().cancel();
            if (showGrid) {
                grid.setVisibility(View.VISIBLE);
                if (animate) {
                    grid.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(ease).start();
                } else {
                    grid.setAlpha(1f);
                    grid.setTranslationY(0f);
                }
            } else {
                if (animate) {
                    grid.animate().alpha(0f).translationY(dp(24)).setDuration(200).setInterpolator(ease)
                            .withEndAction(() -> {
                                if (zone != GRID) grid.setVisibility(View.INVISIBLE);
                            }).start();
                } else {
                    grid.setAlpha(0f);
                    grid.setTranslationY(dp(24));
                    grid.setVisibility(View.INVISIBLE);
                }
            }
        } else {
            grid.animate().cancel();
            grid.setVisibility(View.VISIBLE);
            grid.setAlpha(1f);
            grid.setTranslationY(0f);
        }
        float pageTarget = 0;
        int scrollTarget = 0;
        if (zone == GRID) {
            int row = gridIdx / columns;
            if (!dockRowEnabled) {
                pageTarget = 0;
                scrollTarget = clamp(row == 0 ? 0 : (row - 1) * rowHeight(), 0, maxGridScroll());
            } else if (row == 0) {
                pageTarget = band.getTop() - dp(30);
            } else {
                pageTarget = grid.getTop() - dp(20);
                scrollTarget = clamp((row - 1) * rowHeight(), 0, maxGridScroll());
            }
        }
        if (animate) pageSpring.animateTo(pageTarget); else pageSpring.snapTo(pageTarget);
        gridScrollTarget = scrollTarget;
        int dy = scrollTarget - gridScrollActual;
        if (dy != 0) {
            if (animate) grid.smoothScrollBy(0, dy, ease, 420);
            else grid.scrollBy(0, dy);
        }

        updateDockTitle(animate);
        moveHighlight();
    }

    private void moveHighlight() {
        if (zone == ADDONS) {
            highlight.setVisibility(View.INVISIBLE);
            return;
        }
        highlight.setVisibility(View.VISIBLE);
        float l, t, w, h;
        if (zone == TOP) {
            ensureValidTopIdx();
            View p = pills[topIdx];
            float s = 1.06f, pad = dp(3);
            w = p.getWidth() * s + 2 * pad;
            h = p.getHeight() * s + 2 * pad;
            l = pillRow.getLeft() + p.getLeft() + p.getWidth() / 2f - w / 2f;
            t = pillRow.getTop() + p.getTop() + p.getHeight() / 2f - h / 2f;
            highlight.moveTo(l, t, w, h, h / 2f);
            return;
        }
        float tileW, tileH;
        if (zone == DOCK) {
            if (dockIdx >= dockRow.getChildCount()) return;
            View cell = dockRow.getChildAt(dockIdx);
            View tile = cell.findViewById(R.id.tile);
            l = dockRow.getLeft() + cell.getLeft() + tile.getLeft();
            t = dockRow.getTop() + cell.getTop() + tile.getTop();
            tileW = tile.getWidth() > 0 ? tile.getWidth() : (dockMetrics != null ? dockMetrics.tileW : dp(180));
            tileH = tile.getHeight() > 0 ? tile.getHeight() : (dockMetrics != null ? dockMetrics.tileH : dp(101));
        } else {
            // Computed from the grid geometry and the scroll target, so the highlight
            // heads straight for the final spot while the grid is still scrolling
            int col = gridIdx % columns, row = gridIdx / columns;
            Tiles.Metrics gm = gridMetrics != null ? gridMetrics : Tiles.Metrics.forGrid(density, columns);
            l = grid.getLeft() + grid.getPaddingLeft() + col * gm.cellW + gm.gutter;
            t = grid.getTop() + grid.getPaddingTop() + row * gm.cellH - gridScrollTarget + gm.tileTop;
            tileW = gm.tileW;
            tileH = gm.tileH;
        }
        float s = arrangeMode ? Tiles.ARRANGE_SCALE : Tiles.FOCUS_SCALE;
        float pad = dp(6);
        w = tileW * s + 2 * pad;
        h = tileH * s + 2 * pad;
        highlight.moveTo(l + tileW / 2f - w / 2f, t + tileH / 2f - h / 2f, w, h, dp(14) * s + pad);
    }

    private void updateDockTitle(boolean animate) {
        boolean glowActive = LauncherPrefs.isAppGlowEnabled(this)
                || LauncherPrefs.isModuleEnabled(this, LauncherAddons.MOD_AMBIENT_GLOW);
        if (!glowActive) {
            glow.animate().alpha(0f).setDuration(animate ? 250 : 0).start();
        } else {
            glow.animate().alpha(zone == DOCK ? 1f : 0.5f).setDuration(animate ? 300 : 0).start();
        }

        if (!LauncherPrefs.isDockRowEnabled(this) || !LauncherPrefs.isDockTitleEnabled(this)) {
            dockTitle.setText("");
            dockTitle.setAlpha(0f);
            if (glowActive && !dockApps.isEmpty()) {
                animateGlow(dockApps.get(clamp(dockIdx, 0, dockApps.size() - 1)).glowColor, animate);
            }
            return;
        }
        // Full in the dock, dimmed under the top bar, gone once the page slides up
        float alpha = zone == DOCK ? 1f : (zone == TOP || zone == ADDONS) ? 0.4f : 0f;
        if (dockApps.isEmpty()) {
            dockTitle.setText("");
            return;
        }
        AppInfo app = dockApps.get(clamp(dockIdx, 0, dockApps.size() - 1));
        dockTitle.animate().cancel();
        if (!app.label.contentEquals(dockTitle.getText())) {
            dockTitle.setText(app.label);
            if (animate) {
                dockTitle.setAlpha(0f);
                dockTitle.setTranslationX(dp(10));
            }
        }
        if (glowActive) {
            animateGlow(app.glowColor, animate);
        }
        if (animate) {
            dockTitle.animate().alpha(alpha).translationX(0).setDuration(260).setInterpolator(ease).start();
        } else {
            dockTitle.setAlpha(alpha);
            dockTitle.setTranslationX(0);
        }
    }

    private void animateGlow(int color, boolean animate) {
        if (glowAnimator != null) glowAnimator.cancel();
        if (!animate) {
            glowColor = color;
            setGlowColors(color);
            return;
        }
        glowAnimator = ValueAnimator.ofArgb(glowColor, color);
        glowAnimator.setDuration(500);
        glowAnimator.addUpdateListener(a -> {
            glowColor = (int) a.getAnimatedValue();
            setGlowColors(glowColor);
        });
        glowAnimator.start();
    }

    private void setGlowColors(int c) {
        int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
        glowDrawable.setColors(new int[] {Color.argb(120, r, g, b), Color.argb(46, r, g, b), Color.argb(0, r, g, b)});
    }

    // ---------------------------------------------------------------- dropdown menu

    private void openMenu(List<MenuEntry> entries, int pillIdx) {
        openMenu(entries, pillIdx, -1);
    }

    private void openMenu(List<MenuEntry> entries, int pillIdx, int preferredIdx) {
        menuAnchorPill = pillIdx;
        populateMenu(entries, preferredIdx);
        View pill = pills[pillIdx];
        float x = pillIdx == PILL_MENU
                ? pillRow.getLeft() + pill.getRight() - inputsMenu.getMeasuredWidth()
                : pillRow.getLeft() + pill.getLeft();
        float y = pillRow.getTop() + pill.getBottom() + dp(12);
        showMenuAt(x, y);
    }

    private void openMenuAtFocusedTile(List<MenuEntry> entries) {
        menuAnchorPill = -1;
        populateMenu(entries, -1);
        View cell = null;
        if (zone == DOCK && dockIdx < dockRow.getChildCount()) {
            cell = dockRow.getChildAt(dockIdx);
        } else if (zone == GRID) {
            RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(gridIdx);
            if (vh != null) cell = vh.itemView;
        }
        int menuW = inputsMenu.getMeasuredWidth();
        int menuH = inputsMenu.getMeasuredHeight();
        float x, y;
        if (cell != null) {
            int[] loc = new int[2];
            cell.getLocationInWindow(loc);
            float cellW = cell.getWidth() > 0 ? cell.getWidth() : dp(204);
            float rightX = loc[0] + cellW - dp(12) + dp(8);
            float leftX = loc[0] + dp(12) - menuW - dp(8);
            x = (rightX + menuW <= root.getWidth() - dp(24)) ? rightX : leftX;
            y = loc[1] + dp(6);
        } else {
            x = (root.getWidth() - menuW) / 2f;
            y = (root.getHeight() - menuH) / 2f;
        }
        showMenuAt(x, y);
    }

    private void populateMenu(List<MenuEntry> entries, int preferredIdx) {
        menuEntries = entries;
        menuRowViews.clear();
        inputsMenu.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        menuIdx = -1;
        for (int i = 0; i < menuEntries.size(); i++) {
            MenuEntry entry = menuEntries.get(i);
            if (entry.action == null && i > 0) {
                View divider = new View(this);
                divider.setBackgroundColor(0x1FFFFFFF);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(dp(1))));
                dlp.setMargins(Math.round(dp(14)), Math.round(dp(6)), Math.round(dp(14)), Math.round(dp(2)));
                inputsMenu.addView(divider, dlp);
            }
            TextView row = (TextView) inflater.inflate(R.layout.item_input, inputsMenu, false);
            if (entry.action == null) {
                row.setText(entry.label.toUpperCase(Locale.ROOT));
                row.setTypeface(Fonts.outfit(this, 600));
                row.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10.5f);
                row.setLetterSpacing(0.10f);
                row.setTextColor(0x80FFFFFF);
                row.setFocusable(false);
                row.setClickable(false);
                ViewGroup.LayoutParams lp = row.getLayoutParams();
                if (lp != null) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    row.setLayoutParams(lp);
                }
                row.setPadding(Math.round(dp(16)), Math.round(dp(8)), Math.round(dp(16)), Math.round(dp(4)));
            } else {
                final int rowIdx = i;
                row.setText(entry.label);
                row.setTypeface(Fonts.outfit(this, 400));
                row.setOnClickListener(v -> {
                    menuIdx = rowIdx;
                    updateMenuSelection();
                    Runnable action = entry.action;
                    closeMenu();
                    action.run();
                });
                if (menuIdx < 0) menuIdx = i;
            }
            inputsMenu.addView(row);
            menuRowViews.add(row);
        }
        if (preferredIdx >= 0 && preferredIdx < menuEntries.size() && menuEntries.get(preferredIdx).action != null) {
            menuIdx = preferredIdx;
        }
        updateMenuSelection();
        int maxMenuW = Math.min(Math.round(dp(290)), Math.max(Math.round(dp(240)), root.getWidth() - Math.round(dp(48))));
        int minMenuW = Math.round(dp(240));
        int measuredW = minMenuW;
        for (int i = 0; i < menuRowViews.size(); i++) {
            View rv = menuRowViews.get(i);
            rv.measure(View.MeasureSpec.makeMeasureSpec(maxMenuW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            measuredW = Math.max(measuredW, rv.getMeasuredWidth() + Math.round(dp(16)));
        }
        int menuW = Math.min(maxMenuW, measuredW);
        ViewGroup.LayoutParams menuLp = inputsMenu.getLayoutParams();
        if (menuLp != null) {
            menuLp.width = menuW;
            inputsMenu.setLayoutParams(menuLp);
        }
        inputsMenu.measure(View.MeasureSpec.makeMeasureSpec(menuW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    }

    private void showMenuAt(float rawX, float rawY) {
        inputsMenu.animate().cancel();
        float x = Math.max(dp(24), Math.min(rawX, root.getWidth() - inputsMenu.getMeasuredWidth() - dp(24)));
        float y = Math.max(dp(24), Math.min(rawY, root.getHeight() - inputsMenu.getMeasuredHeight() - dp(24)));
        inputsMenu.setX(x);
        inputsMenu.setY(y - dp(8));
        inputsMenu.setAlpha(0f);
        inputsMenu.setVisibility(View.VISIBLE);
        inputsMenu.animate().alpha(1f).y(y).setDuration(180).setInterpolator(ease).start();
        menuOkArmed = false;
        menuOpenedAtMs = SystemClock.uptimeMillis();
        menuOpen = true;
    }

    private void closeMenu() {
        if (!menuOpen) return;
        int returnPill = menuAnchorPill;
        menuAnchorPill = -1;
        menuOpen = false;
        menuOkArmed = false;
        inputsMenu.animate().alpha(0f).setDuration(120)
                .withEndAction(() -> inputsMenu.setVisibility(View.GONE)).start();
        if (returnPill >= 0 && zone == TOP) {
            if (pills[returnPill].getVisibility() == View.VISIBLE) {
                topIdx = returnPill;
            } else {
                ensureValidTopIdx();
            }
            applyFocus(false);
        }
    }

    private void menuKey(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_UP:
                for (int i = menuIdx - 1; i >= 0; i--) {
                    if (menuEntries.get(i).action != null) { menuIdx = i; break; }
                }
                updateMenuSelection();
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                for (int i = menuIdx + 1; i < menuEntries.size(); i++) {
                    if (menuEntries.get(i).action != null) { menuIdx = i; break; }
                }
                updateMenuSelection();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (menuIdx >= 0 && menuEntries.get(menuIdx).action != null) {
                    Runnable action = menuEntries.get(menuIdx).action;
                    closeMenu();
                    action.run();
                }
                break;
            default: // Back, Left, Right, Menu close it
                closeMenu();
        }
    }

    private void updateMenuSelection() {
        for (int i = 0; i < menuRowViews.size(); i++) {
            menuRowViews.get(i).setBackgroundResource(i == menuIdx ? R.drawable.menu_row_selected : 0);
        }
    }

    // ---------------------------------------------------------------- clock, greeting, wifi, wallpaper

    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            updateGreeting();
            updateClockStats();
            updateSkyGradient();
        }
    };

    private void resetIdleTimer() {
        main.removeCallbacks(idleClockRunnable);
        if (!stopped && LauncherPrefs.isModuleEnabled(this, LauncherAddons.MOD_CLOCK_SAVER)
                && LauncherPrefs.isClockSaverIdleEnabled(this)) {
            main.postDelayed(idleClockRunnable, LauncherAddons.IDLE_CLOCK_MS);
        }
    }

    private void updateSkyGradient() {
        if (skyLayer == null) return;
        int intensity = LauncherPrefs.getSkyIntensity(this);
        if (intensity <= 0) {
            skyLayer.setVisibility(View.GONE);
            return;
        }
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int topColor, midColor, botColor;
        if (hour >= 5 && hour < 8) {
            // Dawn: deep indigo -> warm amber horizon
            topColor = 0xFF1A1F4A;
            midColor = 0xFF4B365C;
            botColor = 0xFFC46D3B;
        } else if (hour >= 8 && hour < 16) {
            // Daylight: crisp twilight blue -> soft slate azure
            topColor = 0xFF0C2340;
            midColor = 0xFF1B3F6B;
            botColor = 0xFF2E5E8C;
        } else if (hour >= 16 && hour < 20) {
            // Golden hour / sunset: indigo -> warm amber glow
            topColor = 0xFF1C1742;
            midColor = 0xFF6B324B;
            botColor = 0xFFD97736;
        } else {
            // Night: deep midnight blue
            topColor = 0xFF040818;
            midColor = 0xFF0A1430;
            botColor = 0xFF111D3F;
        }
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {topColor, midColor, botColor});
        skyLayer.setBackground(gd);
        float alpha = Math.max(0f, Math.min(0.75f, (intensity / 100f) * 0.72f));
        skyLayer.setAlpha(alpha);
        skyLayer.setVisibility(View.VISIBLE);
    }

    private void updateGreeting() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String text = hour < 5 ? "Good night" : hour < 12 ? "Good morning" : hour < 18 ? "Good afternoon"
                : hour < 22 ? "Good evening" : "Good night";
        greeting.setText(text);
    }

    private void updateClockStats() {
        if (clockStats == null || clockStats.getVisibility() != View.VISIBLE) return;
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            String ramText = "RAM --";
            if (am != null) {
                am.getMemoryInfo(mi);
                long freeMb = mi.availMem / (1024L * 1024L);
                ramText = freeMb >= 1024
                        ? String.format(Locale.US, "RAM %.1f GB free", freeMb / 1024f)
                        : "RAM " + freeMb + " MB free";
            }
            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            long freeBytes = stat.getAvailableBytes();
            float freeGb = freeBytes / (1024f * 1024f * 1024f);
            String storageText = String.format(Locale.US, "Storage %.1f GB free", freeGb);
            clockStats.setText(ramText + "  •  " + storageText);
        } catch (Exception ignored) {
            clockStats.setText("");
        }
    }

    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { main.post(HomeActivity.this::updateWifi); }
        @Override public void onLost(Network n) { main.post(HomeActivity.this::updateWifi); }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) { main.post(HomeActivity.this::updateWifi); }
    };

    private void updateWifi() {
        Network network = connectivity.getActiveNetwork();
        NetworkCapabilities caps = network == null ? null : connectivity.getNetworkCapabilities(network);
        String text;
        if (caps == null) {
            text = "Offline";
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            text = "Ethernet";
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            WifiInfo info = wifiManager.getConnectionInfo();
            String ssid = info == null ? null : info.getSSID();
            if (ssid == null || ssid.equals(WifiManager.UNKNOWN_SSID) || ssid.isEmpty()) {
                text = "Wi-Fi"; // name hidden: location permission or location mode is off
            } else {
                text = ssid.startsWith("\"") && ssid.endsWith("\"") ? ssid.substring(1, ssid.length() - 1) : ssid;
            }
        } else {
            text = "Connected";
        }
        if (!text.contentEquals(wifiName.getText())) wifiName.setText(text);
    }

    private void loadWallpaper() {
        if (!wallpaperOverlay.isOpen()) {
            Wallpapers.applySaved(this, wallpaper, io, main);
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Changes whenever dock.txt or hidden.txt is added, edited or removed. */
    private long configStamp() {
        long stamp = 0;
        for (String name : new String[] {"dock.txt", "hidden.txt"}) {
            File f = new File(getFilesDir(), name);
            if (f.isFile()) stamp = stamp * 31 + f.lastModified() + f.length();
        }
        return stamp;
    }

    private void afterLayout(Runnable r) {
        root.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                r.run();
            }
        });
        root.requestLayout();
    }

    private void applyThemeVisuals() {
        // Root background color behind wallpaper
        int bgColor = Color.BLACK;
        try {
            String bgHex = LauncherPrefs.getBackgroundColorHex(this);
            if (bgHex != null && !bgHex.isEmpty()) bgColor = Color.parseColor(bgHex);
        } catch (IllegalArgumentException ignored) {
            bgColor = Color.BLACK;
        }
        root.setBackgroundColor(bgColor);

        int newCols = LauncherPrefs.getGridColumns(this);
        if (newCols != columns || gridMetrics == null) {
            columns = newCols;
            gridMetrics = Tiles.Metrics.forGrid(density, columns);
            if (grid.getLayoutManager() instanceof GridLayoutManager) {
                ((GridLayoutManager) grid.getLayoutManager()).setSpanCount(columns);
            }
            adapter.setTileMetrics(gridMetrics);
        }

        int accent = LauncherPrefs.getAccentColor(this);
        highlight.setAccentColor(accent);
        highlight.setGlassStyle(LauncherPrefs.getGlassStyle(this));

        boolean dockRowEnabled = LauncherPrefs.isDockRowEnabled(this);
        boolean dockBandVisible = LauncherPrefs.isDockBandVisible(this);
        int dockOpacity = LauncherPrefs.getDockOpacity(this);
        boolean dockGlass = LauncherPrefs.isDockGlass(this);
        int rowsBelowDock = LauncherPrefs.getRowsBelowDock(this);

        dockRow.setVisibility(dockRowEnabled ? View.VISIBLE : View.GONE);
        dockTitle.setVisibility(dockRowEnabled ? View.VISIBLE : View.GONE);

        if (dockRowEnabled && dockBandVisible && dockOpacity > 0) {
            if (dockGlass) {
                GradientDrawable gd = new GradientDrawable();
                gd.setCornerRadius(dp(30));
                int fillAlpha = Math.round(dockOpacity * 0.42f);
                gd.setColor(Color.argb(fillAlpha, 255, 255, 255));
                int strokeAlpha = Math.round(Math.min(255, 65 + dockOpacity * 0.55f));
                if (accent != 0) {
                    gd.setStroke(Math.max(1, Math.round(dp(1.2f))),
                            Color.argb(strokeAlpha, Color.red(accent), Color.green(accent), Color.blue(accent)));
                } else {
                    gd.setStroke(Math.max(1, Math.round(dp(1.2f))), Color.argb(strokeAlpha, 255, 255, 255));
                }
                band.setBackground(gd);
            } else if (accent != 0 || dockOpacity < 100) {
                GradientDrawable gd = new GradientDrawable();
                gd.setCornerRadius(dp(30));
                int fillAlpha = Math.round(dockOpacity * 2.3f);
                gd.setColor(Color.argb(fillAlpha, 20, 20, 23));
                int strokeColor = accent != 0
                        ? Color.argb(68, Color.red(accent), Color.green(accent), Color.blue(accent))
                        : Color.argb(Math.round(dockOpacity * 0.2f), 255, 255, 255);
                gd.setStroke(Math.max(1, Math.round(dp(1))), strokeColor);
                band.setBackground(gd);
            } else {
                band.setBackgroundResource(R.drawable.band_bg);
            }
            band.setVisibility(View.VISIBLE);
        } else {
            band.setVisibility(dockRowEnabled ? View.INVISIBLE : View.GONE);
        }

        // Grid visibility and placement based on dock_row and rows_below_dock
        FrameLayout.LayoutParams gridLp = (FrameLayout.LayoutParams) grid.getLayoutParams();
        if (dockRowEnabled && rowsBelowDock == 0) {
            gridLp.topMargin = Math.round(dp(531));
            gridLp.height = Math.round(dp(516));
            grid.setLayoutParams(gridLp);
            if (zone == GRID && !gridApps.isEmpty()) {
                grid.setVisibility(View.VISIBLE);
                grid.setAlpha(1f);
                grid.setTranslationY(0f);
            } else {
                grid.setVisibility(View.INVISIBLE);
                grid.setAlpha(0f);
                grid.setTranslationY(dp(24));
            }
        } else if (dockRowEnabled && rowsBelowDock > 0) {
            grid.setVisibility(View.VISIBLE);
            grid.setAlpha(1f);
            grid.setTranslationY(0f);
            gridLp.topMargin = Math.round(dp(531));
            gridLp.height = rowsBelowDock * rowHeight() + grid.getPaddingBottom();
            grid.setLayoutParams(gridLp);
        } else if (dockRowEnabled) {
            grid.setVisibility(View.VISIBLE);
            grid.setAlpha(1f);
            grid.setTranslationY(0f);
            gridLp.topMargin = Math.round(dp(531));
            gridLp.height = Math.round(dp(516));
            grid.setLayoutParams(gridLp);
        } else {
            // Single continuous grid when dock_row is false
            grid.setVisibility(View.VISIBLE);
            grid.setAlpha(1f);
            grid.setTranslationY(0f);
            gridLp.topMargin = Math.round(dp(206));
            gridLp.height = Math.round(dp(334));
            grid.setLayoutParams(gridLp);
        }

        applyTopBarPillStyle();
        applyClockLayout();
        updateSkyGradient();
        updateDockGeometry();
        adapter.setAlwaysShowNames(LauncherPrefs.isAlwaysShowNames(this));
    }

    private void applyTopBarPillStyle() {
        String style = LauncherPrefs.getTopBarStyle(this);
        boolean hiddenMode = LauncherPrefs.TOP_BAR_HIDDEN.equals(style);
        boolean iconsOnly = LauncherPrefs.TOP_BAR_ICON_ONLY.equals(style) || hiddenMode;
        boolean showInputs = !hiddenMode && LauncherPrefs.isShowInputsPill(this);
        boolean showWifi = !hiddenMode && LauncherPrefs.isShowWifiPill(this);

        pills[PILL_INPUTS].setVisibility(showInputs ? View.VISIBLE : View.GONE);
        pills[PILL_WIFI].setVisibility(showWifi ? View.VISIBLE : View.GONE);
        pills[PILL_MENU].setVisibility(View.VISIBLE);

        int size40 = Math.round(dp(40));
        for (int i = 0; i < pills.length; i++) {
            LinearLayout pill = (LinearLayout) pills[i];
            boolean isSettings = (i == PILL_MENU);
            boolean compact = isSettings || iconsOnly;
            LinearLayout.LayoutParams pillLp = (LinearLayout.LayoutParams) pill.getLayoutParams();
            if (compact) {
                pillLp.width = size40;
                pillLp.height = size40;
                pill.setGravity(Gravity.CENTER);
                pill.setPadding(0, 0, 0, 0);
            } else {
                pillLp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                pillLp.height = size40;
                pill.setGravity(Gravity.CENTER_VERTICAL);
                pill.setPadding(Math.round(dp(16)), 0, Math.round(dp(18)), 0);
            }
            pill.setLayoutParams(pillLp);

            if (pill.getChildCount() > 0 && pill.getChildAt(0) instanceof ImageView) {
                LinearLayout.LayoutParams iconLp = (LinearLayout.LayoutParams) pill.getChildAt(0).getLayoutParams();
                iconLp.setMarginEnd(compact ? 0 : Math.round(dp(8)));
                pill.getChildAt(0).setLayoutParams(iconLp);
            }
            if (!isSettings && pill.getChildCount() > 1 && pill.getChildAt(1) instanceof TextView) {
                pill.getChildAt(1).setVisibility(iconsOnly ? View.GONE : View.VISIBLE);
            }
        }
        ensureValidTopIdx();
        if (zone == TOP) {
            pillRow.post(this::moveHighlight);
        }
    }

    private void applyClockLayout() {
        String layout = LauncherPrefs.getClockLayout(this);
        boolean allowGreeting = LauncherPrefs.isShowGreeting(this);
        LinearLayout headerGroup = (LinearLayout) header;
        FrameLayout.LayoutParams hLp = (FrameLayout.LayoutParams) header.getLayoutParams();
        LinearLayout.LayoutParams gLp = (LinearLayout.LayoutParams) greeting.getLayoutParams();
        LinearLayout.LayoutParams cLp = (LinearLayout.LayoutParams) clockView.getLayoutParams();
        LinearLayout.LayoutParams dLp = (LinearLayout.LayoutParams) dateView.getLayoutParams();

        // Reset shared clock formatting defaults cleanly before applying specific style
        clockView.setSingleLine(true);
        clockView.setMaxLines(1);
        clockView.setFormat12Hour("h:mm");
        clockView.setFormat24Hour("HH:mm");
        clockView.setLineSpacing(0f, 1.0f);
        clockView.setLetterSpacing(0f);
        dateView.setAllCaps(false);
        dateView.setLetterSpacing(0f);
        dateView.setTextColor(0x99FFFFFF);
        clockStats.setVisibility(View.GONE);
        miniRightClock.setVisibility(View.GONE);
        dateView.setVisibility(View.VISIBLE);

        if (LauncherPrefs.CLOCK_HIDDEN.equals(layout)) {
            header.setVisibility(View.GONE);
        } else if (LauncherPrefs.CLOCK_MINIMAL_RIGHT.equals(layout)) {
            header.setVisibility(View.GONE);
            miniRightClock.setVisibility(View.VISIBLE);
        } else if (LauncherPrefs.CLOCK_COMPACT_TOP.equals(layout)) {
            header.setVisibility(View.VISIBLE);
            headerGroup.setOrientation(LinearLayout.HORIZONTAL);
            headerGroup.setGravity(Gravity.CENTER_VERTICAL);
            hLp.gravity = Gravity.TOP | Gravity.START;
            hLp.setMarginStart(Math.round(dp(82)));
            hLp.topMargin = Math.round(dp(44));
            greeting.setVisibility(View.GONE);
            clockView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 26f);
            clockView.setTypeface(Fonts.outfit(this, 500));
            cLp.setMarginStart(0);
            cLp.topMargin = 0;
            dateView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f);
            dateView.setTypeface(Fonts.outfit(this, 500));
            dateView.setAllCaps(true);
            dateView.setLetterSpacing(0.10f);
            dateView.setTextColor(0xB3FFFFFF);
            dateView.setFormat12Hour("EEE  •  d MMM");
            dateView.setFormat24Hour("EEE  •  d MMM");
            dLp.setMarginStart(Math.round(dp(14)));
            dLp.topMargin = Math.round(dp(1));
        } else if (LauncherPrefs.CLOCK_CENTERED_HERO.equals(layout)) {
            header.setVisibility(View.VISIBLE);
            headerGroup.setOrientation(LinearLayout.VERTICAL);
            headerGroup.setGravity(Gravity.CENTER_HORIZONTAL);
            hLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            hLp.setMarginStart(0);
            hLp.topMargin = Math.round(dp(74));
            greeting.setVisibility(allowGreeting ? View.VISIBLE : View.GONE);
            greeting.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f);
            gLp.gravity = Gravity.CENTER_HORIZONTAL;
            clockView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 94f);
            clockView.setTypeface(Fonts.outfit(this, 180));
            clockView.setLetterSpacing(-0.02f);
            cLp.setMarginStart(0);
            cLp.topMargin = Math.round(dp(-8));
            dateView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
            dateView.setTypeface(Fonts.outfit(this, 400));
            dateView.setAllCaps(true);
            dateView.setLetterSpacing(0.12f);
            dateView.setFormat12Hour("EEEE, d MMMM");
            dateView.setFormat24Hour("EEEE, d MMMM");
            dLp.setMarginStart(0);
            dLp.topMargin = Math.round(dp(4));
        } else if (LauncherPrefs.CLOCK_BOLD_STACKED.equals(layout)) {
            header.setVisibility(View.VISIBLE);
            headerGroup.setOrientation(LinearLayout.VERTICAL);
            headerGroup.setGravity(Gravity.START);
            hLp.gravity = Gravity.TOP | Gravity.START;
            hLp.setMarginStart(Math.round(dp(82)));
            hLp.topMargin = Math.round(dp(34));
            greeting.setVisibility(View.GONE);
            clockView.setSingleLine(false);
            clockView.setMaxLines(2);
            clockView.setFormat12Hour("hh\nmm");
            clockView.setFormat24Hour("HH\nmm");
            clockView.setLineSpacing(0f, 0.80f);
            clockView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 76f);
            clockView.setTypeface(Fonts.outfit(this, 700));
            cLp.setMarginStart(Math.round(dp(-2)));
            cLp.topMargin = 0;
            dateView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f);
            dateView.setTypeface(Fonts.outfit(this, 500));
            dateView.setAllCaps(true);
            dateView.setLetterSpacing(0.08f);
            dateView.setFormat12Hour("EEE  •  d MMM");
            dateView.setFormat24Hour("EEE  •  d MMM");
            dLp.setMarginStart(0);
            dLp.topMargin = Math.round(dp(6));
        } else if (LauncherPrefs.CLOCK_BOTTOM_LEFT.equals(layout)) {
            header.setVisibility(View.VISIBLE);
            headerGroup.setOrientation(LinearLayout.VERTICAL);
            headerGroup.setGravity(Gravity.START);
            int screenH = getResources().getDisplayMetrics().heightPixels;
            hLp.gravity = Gravity.TOP | Gravity.START;
            hLp.setMarginStart(Math.round(dp(48)));
            hLp.topMargin = Math.max(Math.round(dp(40)), screenH - Math.round(dp(116)));
            greeting.setVisibility(View.GONE);
            clockView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 54f);
            clockView.setTypeface(Fonts.outfit(this, 250));
            cLp.setMarginStart(Math.round(dp(-2)));
            cLp.topMargin = 0;
            dateView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f);
            dateView.setTypeface(Fonts.outfit(this, 300));
            dateView.setFormat12Hour("EEEE, d MMMM");
            dateView.setFormat24Hour("EEEE, d MMMM");
            dLp.setMarginStart(0);
            dLp.topMargin = Math.round(dp(2));
        } else if (LauncherPrefs.CLOCK_STATS.equals(layout)) {
            header.setVisibility(View.VISIBLE);
            headerGroup.setOrientation(LinearLayout.VERTICAL);
            headerGroup.setGravity(Gravity.START);
            hLp.gravity = Gravity.TOP | Gravity.START;
            hLp.setMarginStart(Math.round(dp(82)));
            hLp.topMargin = Math.round(dp(30));
            greeting.setVisibility(allowGreeting ? View.VISIBLE : View.GONE);
            greeting.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f);
            gLp.gravity = Gravity.START;
            clockView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 92f);
            clockView.setTypeface(Fonts.outfit(this, 120));
            cLp.setMarginStart(Math.round(dp(-4)));
            cLp.topMargin = Math.round(dp(-10));
            dateView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f);
            dateView.setTypeface(Fonts.outfit(this, 300));
            dateView.setFormat12Hour("EEEE, d MMMM");
            dateView.setFormat24Hour("EEEE, d MMMM");
            dLp.setMarginStart(0);
            dLp.topMargin = Math.round(dp(2));
            clockStats.setVisibility(View.VISIBLE);
            updateClockStats();
        } else {
            // Classic Left (default)
            header.setVisibility(View.VISIBLE);
            headerGroup.setOrientation(LinearLayout.VERTICAL);
            headerGroup.setGravity(Gravity.START);
            hLp.gravity = Gravity.TOP | Gravity.START;
            hLp.setMarginStart(Math.round(dp(82)));
            hLp.topMargin = Math.round(dp(34));
            greeting.setVisibility(allowGreeting ? View.VISIBLE : View.GONE);
            greeting.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19f);
            gLp.gravity = Gravity.START;
            clockView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 100f);
            clockView.setTypeface(Fonts.outfit(this, 120));
            cLp.setMarginStart(Math.round(dp(-4)));
            cLp.topMargin = Math.round(dp(-10));
            dateView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19f);
            dateView.setTypeface(Fonts.outfit(this, 300));
            dateView.setFormat12Hour("EEEE, d MMMM");
            dateView.setFormat24Hour("EEEE, d MMMM");
            dLp.setMarginStart(0);
            dLp.topMargin = Math.round(dp(2));
        }

        header.setLayoutParams(hLp);
        greeting.setLayoutParams(gLp);
        clockView.setLayoutParams(cLp);
        dateView.setLayoutParams(dLp);
    }

    private int rowHeight() { return gridMetrics != null ? gridMetrics.cellH : Math.round(dp(144)); }

    private int maxGridScroll() {
        int rows = (gridApps.size() + columns - 1) / columns;
        return Math.max(0, rows * rowHeight() + grid.getPaddingBottom() - grid.getHeight());
    }

    private void updateSettingsBadge() {
        if (updateBadgeDot == null) return;
        boolean hasUpdate = AppUpdateManager.hasAvailableUpdate(this);
        updateBadgeDot.setVisibility(hasUpdate ? View.VISIBLE : View.GONE);
        if (hasUpdate) {
            positionUpdateBadge();
        }
    }

    private void positionUpdateBadge() {
        if (updateBadgeDot == null || pills == null || pills.length <= PILL_MENU) return;
        View p = pills[PILL_MENU];
        if (p.getWidth() <= 0 || pillRow == null) return;
        float x = pillRow.getLeft() + p.getRight() - dp(10);
        float y = pillRow.getTop() + p.getTop() + dp(5);
        updateBadgeDot.setX(x);
        updateBadgeDot.setY(y);
    }

    private float dp(float v) { return v * density; }

    private static int clamp(int v, int min, int max) { return max < min ? min : Math.max(min, Math.min(max, v)); }
}
