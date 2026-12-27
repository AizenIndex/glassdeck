package com.ivantrj.glasslauncher;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Handler;
import android.provider.Settings;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Three-tab TV Store overlay: Themes | Add-ons | Settings.
 * Supports CleanYourTV remote themes, on-demand built-in modules, GitHub APK add-ons,
 * and instant D-pad launcher settings toggles.
 */
final class StoreOverlay {

    interface Host {
        void onThemeApplied();
        void onSettingsChanged();
        void onModulesChanged();
        void onOpenModule(String moduleId);
        void onOpenRemoteSettings();
        void onOpenStorageCleaner();
        void onUpdateBadgeChanged();
        void requestBackupStoragePermission();
        void requestRestoreStoragePermission();
        void requestAddonStoragePermission();
        void onSettingsRestored();
        void onStoreClosed();
    }

    private static final int TAB_THEMES = 0;
    private static final int TAB_ADDONS = 1;
    private static final int TAB_SETTINGS = 2;

    private static final int FOCUS_TABS = 0;
    private static final int FOCUS_LIST = 1;
    private static final int FOCUS_ACTION = 2;

    private static final String[] CLOCK_KEYS = new String[] {
            LauncherPrefs.CLOCK_CLASSIC_LEFT,
            LauncherPrefs.CLOCK_COMPACT_TOP,
            LauncherPrefs.CLOCK_CENTERED_HERO,
            LauncherPrefs.CLOCK_MINIMAL_RIGHT,
            LauncherPrefs.CLOCK_BOLD_STACKED,
            LauncherPrefs.CLOCK_BOTTOM_LEFT,
            LauncherPrefs.CLOCK_STATS,
            LauncherPrefs.CLOCK_HIDDEN
    };

    private static final String[] TOP_BAR_KEYS = new String[] {
            LauncherPrefs.TOP_BAR_FULL,
            LauncherPrefs.TOP_BAR_ICON_ONLY,
            LauncherPrefs.TOP_BAR_HIDDEN
    };

    private static final int[] SKY_VALUES = new int[] {0, 35, 80};

    private static final class SettingItem {
        final String id;
        final String title;
        final String description;
        final String[] bullets;
        final boolean isAction;

        SettingItem(String id, String title, String description, String[] bullets, boolean isAction) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.bullets = bullets;
            this.isAction = isAction;
        }
    }

    private static final SettingItem[] SETTINGS = new SettingItem[] {
            new SettingItem("follow_theme", "Theme Override Mode",
                    "Controls whether applying a new theme resets your custom layout toggles or keeps them.",
                    new String[] {
                            "Follow Theme: Clears manual overrides when applying a theme",
                            "Keep My Overrides: Preserves your custom clock, top-bar & dock tweaks"
                    }, false),
            new SettingItem("clock_layout", "Clock Layout",
                    "Switch instantly between all 8 CleanYourTV clock designs.",
                    new String[] {
                            "Left/Right or OK to cycle styles live behind this panel",
                            "Compact Top Bar uses crisp uppercase date + compact time"
                    }, false),
            new SettingItem("top_bar_style", "Top-Bar Style",
                    "Choose full text pills, sleek circular icon-only buttons, or a minimal hidden bar.",
                    new String[] {
                            "Full Pills: Shows Inputs & Wi-Fi network name",
                            "Icon Only: Circular glass buttons for a clean look",
                            "Hidden: Hides Inputs/Wi-Fi pills (menu key & subtle ⋮ remain)"
                    }, false),
            new SettingItem("show_inputs", "Show Inputs Pill",
                    "Toggle visibility of the HDMI/Inputs quick-switcher pill in the top bar.",
                    new String[] {
                            "On: Shows Inputs pill (respects Top-Bar Style)",
                            "Off: Completely hides the Inputs button"
                    }, false),
            new SettingItem("show_wifi", "Show Wi-Fi Pill",
                    "Toggle visibility of the Wi-Fi / network status pill in the top bar.",
                    new String[] {
                            "On: Shows Wi-Fi SSID or icon in the top bar",
                            "Off: Completely hides the Wi-Fi button"
                    }, false),
            new SettingItem("dock_title", "Dock Title Above Dock",
                    "Show or hide the large focused app name above the dock row.",
                    new String[] {
                            "On: Classic Apple TV large app title above the dock",
                            "Off: Minimalist clean space above the dock"
                    }, false),
            new SettingItem("always_names", "Always Show App Names",
                    "Display subtle labels under every app tile or only on the focused tile.",
                    new String[] {
                            "On: Subtle 65% labels always visible under tiles",
                            "Off: Labels fade in only when focused"
                    }, false),
            new SettingItem("dock_band", "Dock Band Style",
                    "Switch the background container behind your dock apps.",
                    new String[] {
                            "Glass Pill: Classic dark translucent pill behind dock",
                            "Frosted: Bright translucent glass with accent rim",
                            "Hidden: Floating app tiles with no dock band"
                    }, false),
            new SettingItem("focus_style", "Focus Style",
                    "Choose between full glass sheen highlight or a crisp hairline rim.",
                    new String[] {
                            "Full Glow: Translucent glass sheen + colored border",
                            "Rim Only: Clean outline ring without interior tint"
                    }, false),
            new SettingItem("sky_intensity", "Time-of-Day Sky Gradient",
                    "Subtle live ambient sky tint that shifts smoothly from morning amber to midnight blue.",
                    new String[] {
                            "Off: Pure theme background / wallpaper",
                            "Subtle (35%): Soft atmospheric tint behind tiles",
                            "Vivid (80%): Rich cinematic time-of-day gradient"
                    }, false),
            new SettingItem("weather_location", "Weather Location",
                    "Choose a city manually using Open-Meteo geocoding or use automatic IP detection.",
                    new String[] {
                            "Press OK to search by city name or postal/PIN code",
                            "Auto-Detect (IP): Automatically detects your approximate city",
                            "Manual selection skips IP lookup and refreshes immediately"
                    }, false),
            new SettingItem("remote_cursor", "Remote & Cursor Settings",
                    "Configure the built-in mouse cursor toggle, keycode remapper, and bottom-4 branded button redirects.",
                    new String[] {
                            "Press OK to open Remote & Cursor Settings",
                            "Toggle Mouse Cursor via Double-Press Play/Pause or Home",
                            "Redirect Prime Video, Netflix, Hotstar, Music & more"
                    }, false),
            new SettingItem("ram_cleaner", "RAM & Storage Cleaner",
                    "Free background memory and safely clean downloaded APKs, leftover temp files, and GlassDeck cache.",
                    new String[] {
                            "Clean RAM: Stops idle background apps (protects GlassDeck & Fire OS)",
                            "Storage Cleaner: Live StatFs bar, largest files & Fire OS App Manager"
                    }, false),
            new SettingItem("backup_restore", "Backup & Restore",
                    "Save or restore all launcher, theme, dock, add-on, remote remap, and cursor settings.",
                    new String[] {
                            "Saves all preferences atomically with exact types",
                            "Validates JSON before restoring • Survives reinstalls"
                    }, false),
            new SettingItem("app_updates", "App Updates",
                    "Check GitHub Releases directly for newer GlassDeck builds and install updates via FileProvider.",
                    new String[] {
                            "Queries AizenIndex/glassdeck releases/latest",
                            "Routes APK through Download/GlassDeck/apks/ with Pause/Resume"
                    }, false),
            new SettingItem("reset_all", "Reset All to Default",
                    "Restore every theme, clock, top-bar, dock, and sky setting back to stock GlassDeck defaults.",
                    new String[] {
                            "Press OK to reset layout settings immediately",
                            "Does not uninstall your apps or add-ons"
                    }, true)
    };

    private final Context context;
    private final View container;
    private final TextView tabThemes;
    private final TextView tabAddons;
    private final TextView tabSettings;
    private final RecyclerView list;
    private final View previewFrame;
    private final ImageView previewImage;
    private final TextView previewPlaceholder;
    private final TextView detailTitle;
    private final TextView detailMeta;
    private final TextView detailSummary;
    private final TextView detailFeatures;
    private final TextView progressText;
    private final TextView btnPrimary;
    private final TextView btnSecondary;
    private ScrollView detailScrollView;
    private final Handler main;
    private final Host host;

    private static final long PREVIEW_DEBOUNCE_MS = 120L;

    private final ExecutorService netIo = Executors.newFixedThreadPool(3);
    private final ExecutorService previewIo = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> previewMemCache = new LruCache<>(12);
    private final AtomicInteger previewGen = new AtomicInteger(0);
    private final float density;
    private final StoreDownloadManager downloadManager;
    private final StoreDownloadManager.Listener downloadListener;
    private Runnable pendingPreviewTask;
    private final Set<String> installedPackages = new HashSet<>();
    private final Set<String> downloadedThemeIds = new HashSet<>();
    private final Set<String> downloadedAddonIds = new HashSet<>();
    private StoreCatalog.AddonItem pendingDownloadAddon;
    private final Adapter adapter;

    private StoreCatalog.Catalog catalog;
    private List<StoreCatalog.ThemeItem> baseThemes = new ArrayList<>();
    private boolean themesSynced;
    private boolean open;
    private boolean backupBusy;
    private boolean ramCleanBusy;
    private String ramCleanStatusLine;
    private boolean otaChecking;
    private AppUpdateManager.UpdateInfo otaInfo;
    private String lastBackupInfoCache;
    private String backupStatusLine;
    private boolean pendingDownloadIsOta;
    private int tab = TAB_THEMES;
    private int focusArea = FOCUS_LIST;
    private int themeSel = 0;
    private int addonSel = 0;
    private int settingSel = 0;
    private int actionBtnIdx = 0; // 0 = primary, 1 = secondary

    StoreOverlay(Context context, View root, Handler main, Host host) {
        this.context = context;
        this.container = root.findViewById(R.id.storePanel);
        this.tabThemes = root.findViewById(R.id.storeTabThemes);
        this.tabAddons = root.findViewById(R.id.storeTabAddons);
        this.tabSettings = root.findViewById(R.id.storeTabSettings);
        this.list = root.findViewById(R.id.storeList);
        this.previewFrame = root.findViewById(R.id.storePreviewFrame);
        this.previewImage = root.findViewById(R.id.storePreviewImage);
        this.previewPlaceholder = root.findViewById(R.id.storePreviewPlaceholder);
        this.detailTitle = root.findViewById(R.id.storeDetailTitle);
        this.detailMeta = root.findViewById(R.id.storeDetailMeta);
        this.detailSummary = root.findViewById(R.id.storeDetailSummary);
        this.detailFeatures = root.findViewById(R.id.storeDetailFeatures);
        this.progressText = root.findViewById(R.id.storeProgressText);
        this.btnPrimary = root.findViewById(R.id.storeBtnPrimary);
        this.btnSecondary = root.findViewById(R.id.storeBtnSecondary);
        this.main = main;
        this.host = host;
        this.density = context.getResources().getDisplayMetrics().density;
        this.downloadManager = StoreDownloadManager.getInstance(context);
        this.downloadListener = new StoreDownloadManager.Listener() {
            @Override
            public void onDownloadStateChanged(StoreDownloadManager.DownloadState state) {
                if (!open) return;
                handleDownloadStateChanged(state);
            }

            @Override
            public boolean onDownloadCompleted(StoreDownloadManager.DownloadState state) {
                return handleDownloadCompleted(state);
            }

            @Override
            public void onDownloadFailed(StoreDownloadManager.DownloadState state) {
                if (!open) return;
                handleDownloadStateChanged(state);
            }
        };
        this.downloadManager.addListener(this.downloadListener);

        TextView title = root.findViewById(R.id.storeTitle);
        TextView subtitle = root.findViewById(R.id.storeSubtitle);
        title.setTypeface(Fonts.outfit(context, 400));
        subtitle.setTypeface(Fonts.outfit(context, 300));
        tabThemes.setTypeface(Fonts.outfit(context, 400));
        tabAddons.setTypeface(Fonts.outfit(context, 400));
        tabSettings.setTypeface(Fonts.outfit(context, 400));
        previewPlaceholder.setTypeface(Fonts.outfit(context, 400));
        detailTitle.setTypeface(Fonts.outfit(context, 400));
        detailMeta.setTypeface(Fonts.outfit(context, 400));
        detailSummary.setTypeface(Fonts.outfit(context, 300));
        detailFeatures.setTypeface(Fonts.outfit(context, 300));
        progressText.setTypeface(Fonts.outfit(context, 400));
        btnPrimary.setTypeface(Fonts.outfit(context, 400));
        btnSecondary.setTypeface(Fonts.outfit(context, 400));

        previewFrame.setBackground(null);
        previewFrame.setClipToOutline(false);
        final float previewRadiusPx = 12f * density;
        previewImage.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), previewRadiusPx);
            }
        });
        previewImage.setClipToOutline(true);
        tabThemes.setIncludeFontPadding(true);
        tabAddons.setIncludeFontPadding(true);
        tabSettings.setIncludeFontPadding(true);
        btnPrimary.setIncludeFontPadding(true);
        btnSecondary.setIncludeFontPadding(true);

        float d = density;
        list.setClipToPadding(false);
        list.setPadding(list.getPaddingLeft(), Math.max(list.getPaddingTop(), Math.round(4 * d)),
                list.getPaddingRight(), Math.max(list.getPaddingBottom(), Math.round(10 * d)));

        restructureRightPane(d);

        tabThemes.setOnClickListener(v -> {
            if (!open || backupBusy) return;
            tab = TAB_THEMES;
            focusArea = FOCUS_TABS;
            bindTabList();
        });
        tabAddons.setOnClickListener(v -> {
            if (!open || backupBusy) return;
            tab = TAB_ADDONS;
            focusArea = FOCUS_TABS;
            bindTabList();
        });
        tabSettings.setOnClickListener(v -> {
            if (!open || backupBusy) return;
            tab = TAB_SETTINGS;
            focusArea = FOCUS_TABS;
            bindTabList();
        });

        btnPrimary.setOnClickListener(v -> {
            if (!open || backupBusy || btnPrimary.getVisibility() != View.VISIBLE) return;
            focusArea = FOCUS_ACTION;
            actionBtnIdx = 0;
            updateFocusVisuals();
            executeFocusedAction();
        });
        btnSecondary.setOnClickListener(v -> {
            if (!open || backupBusy || btnSecondary.getVisibility() != View.VISIBLE) return;
            focusArea = FOCUS_ACTION;
            actionBtnIdx = 1;
            updateFocusVisuals();
            executeFocusedAction();
        });

        this.adapter = new Adapter();
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setItemAnimator(null);
        list.setAdapter(adapter);
    }

    private void restructureRightPane(float d) {
        if (!(detailTitle.getParent() instanceof ViewGroup)) return;
        ViewGroup rightPane = (ViewGroup) detailTitle.getParent();
        if (!(rightPane instanceof LinearLayout) || rightPane.getParent() instanceof ScrollView) {
            return;
        }
        LinearLayout ll = (LinearLayout) rightPane;
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setClipToPadding(true);
        ll.setClipChildren(true);

        View btnRow = (btnPrimary.getParent() instanceof ViewGroup && btnPrimary.getParent() != ll)
                ? (View) btnPrimary.getParent() : null;

        List<View> scrollChildren = new ArrayList<>();
        List<View> bottomChildren = new ArrayList<>();
        for (int i = 0; i < ll.getChildCount(); i++) {
            View child = ll.getChildAt(i);
            if (child == progressText || child == btnRow || child == btnPrimary || child == btnSecondary) {
                bottomChildren.add(child);
            } else {
                scrollChildren.add(child);
            }
        }
        if (scrollChildren.isEmpty() || bottomChildren.isEmpty()) return;

        ll.removeAllViews();

        ScrollView sv = new ScrollView(context);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(false);
        sv.setClipToPadding(true);
        sv.setClipChildren(true);
        sv.setFocusable(false);

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipToPadding(true);
        content.setClipChildren(true);
        content.setPadding(0, 0, 0, Math.round(8 * d));

        for (View child : scrollChildren) {
            if (child == previewFrame) {
                LinearLayout.LayoutParams pfLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                pfLp.gravity = Gravity.CENTER_HORIZONTAL;
                content.addView(child, pfLp);
            } else {
                LinearLayout.LayoutParams cLp = (child.getLayoutParams() instanceof LinearLayout.LayoutParams)
                        ? (LinearLayout.LayoutParams) child.getLayoutParams()
                        : new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                cLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                cLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                cLp.weight = 0f;
                if (child == detailTitle) {
                    cLp.topMargin = Math.round(8 * d);
                } else if (child == detailSummary) {
                    cLp.topMargin = Math.round(4 * d);
                } else if (child == detailFeatures) {
                    cLp.topMargin = Math.round(4 * d);
                }
                content.addView(child, cLp);
            }
        }

        detailTitle.setIncludeFontPadding(true);
        detailMeta.setIncludeFontPadding(true);
        detailSummary.setIncludeFontPadding(true);
        detailSummary.setLineSpacing(1 * d, 1.12f);
        detailFeatures.setIncludeFontPadding(true);
        detailFeatures.setLineSpacing(1.5f * d, 1.12f);
        detailFeatures.setPadding(detailFeatures.getPaddingLeft(), detailFeatures.getPaddingTop(),
                detailFeatures.getPaddingRight(), Math.max(detailFeatures.getPaddingBottom(), Math.round(4 * d)));

        sv.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        this.detailScrollView = sv;

        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        ll.addView(sv, svLp);

        for (int i = 0; i < bottomChildren.size(); i++) {
            View bc = bottomChildren.get(i);
            LinearLayout.LayoutParams bcLp = (bc.getLayoutParams() instanceof LinearLayout.LayoutParams)
                    ? (LinearLayout.LayoutParams) bc.getLayoutParams()
                    : new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            bcLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            if (bc == progressText) {
                bcLp.topMargin = Math.round(6 * d);
                bcLp.bottomMargin = Math.round(2 * d);
            } else if (bc == btnRow) {
                bcLp.topMargin = Math.round(8 * d);
            }
            ll.addView(bc, bcLp);
        }
    }

    boolean isOpen() {
        return open;
    }

    void destroy() {
        downloadManager.removeListener(downloadListener);
        if (pendingPreviewTask != null) {
            main.removeCallbacks(pendingPreviewTask);
            pendingPreviewTask = null;
        }
        netIo.shutdownNow();
        previewIo.shutdownNow();
    }

    void open() {
        openWithTab(tab);
    }

    void openAddonsTab() {
        openWithTab(TAB_ADDONS);
    }

    void openSettingsTab() {
        openWithTab(TAB_SETTINGS);
    }

    private void openWithTab(int initialTab) {
        if (catalog == null) {
            catalog = StoreCatalog.load(context);
            baseThemes = new ArrayList<>(catalog.themes);
            List<StoreCatalog.ThemeItem> cachedMerged = StoreCatalog.mergeThemesWithCache(context, baseThemes);
            catalog = new StoreCatalog.Catalog(cachedMerged, catalog.addons);
        }
        if (otaInfo == null) {
            otaInfo = AppUpdateManager.getCachedInfo(context);
        }
        this.tab = initialTab;
        focusArea = FOCUS_LIST;
        actionBtnIdx = 0;
        progressText.setVisibility(View.GONE);

        String activeId = LauncherPrefs.getActiveThemeId(context);
        for (int i = 0; i < catalog.themes.size(); i++) {
            if (catalog.themes.get(i).id.equals(activeId)) {
                themeSel = i;
                break;
            }
        }

        container.setVisibility(View.VISIBLE);
        container.setAlpha(0f);
        container.setScaleX(0.97f);
        container.setScaleY(0.97f);
        container.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start();
        open = true;

        bindTabList();
        refreshBackupInfoAsync();
        refreshLocalStateAsync();
        syncRemoteThemesAsync();
    }

    private void refreshLocalStateAsync() {
        if (catalog == null) return;
        final List<StoreCatalog.AddonItem> addonsSnapshot = new ArrayList<>(catalog.addons);
        netIo.execute(() -> {
            Set<String> pkgs = StoreCatalog.getInstalledPackages(context, addonsSnapshot);
            Set<String> themes = StoreCatalog.getDownloadedThemeIds(context);
            Set<String> apks = downloadManager.scanValidDownloadedAddonIds(addonsSnapshot);
            main.post(() -> {
                installedPackages.clear();
                installedPackages.addAll(pkgs);
                downloadedThemeIds.clear();
                downloadedThemeIds.addAll(themes);
                downloadedAddonIds.clear();
                downloadedAddonIds.addAll(apks);
                if (open) {
                    adapter.notifyDataSetChanged();
                    bindDetailPane();
                    updateFocusVisuals();
                }
            });
        });
    }

    private boolean isThemeDownloadedCached(String themeId) {
        if (themeId == null || themeId.isEmpty() || LauncherPrefs.DEFAULT_THEME_ID.equals(themeId)) {
            return false;
        }
        return downloadedThemeIds.contains(themeId);
    }

    private String findInstalledPackageCached(StoreCatalog.AddonItem addon) {
        if (addon == null || addon.isModule()) return null;
        if (addon.packageName != null && installedPackages.contains(addon.packageName)) {
            return addon.packageName;
        }
        for (String alt : addon.altPackages) {
            if (installedPackages.contains(alt)) return alt;
        }
        return null;
    }

    private void syncRemoteThemesAsync() {
        if (themesSynced) return;
        themesSynced = true;
        final List<StoreCatalog.ThemeItem> snapshot = new ArrayList<>(baseThemes);
        netIo.execute(() -> {
            List<StoreCatalog.ThemeItem> merged = StoreCatalog.fetchAndMergeCleanYourTvThemes(context, snapshot, true);
            main.post(() -> {
                if (catalog == null) return;
                String selectedId = (themeSel >= 0 && themeSel < catalog.themes.size())
                        ? catalog.themes.get(themeSel).id : LauncherPrefs.getActiveThemeId(context);
                boolean changed = merged.size() != catalog.themes.size();
                if (!changed) {
                    for (int i = 0; i < merged.size(); i++) {
                        if (!merged.get(i).id.equals(catalog.themes.get(i).id)) {
                            changed = true;
                            break;
                        }
                    }
                }
                if (!changed) return;
                catalog = new StoreCatalog.Catalog(merged, catalog.addons);
                for (int i = 0; i < merged.size(); i++) {
                    if (merged.get(i).id.equals(selectedId)) {
                        themeSel = i;
                        break;
                    }
                }
                if (open && tab == TAB_THEMES) {
                    adapter.setThemes(catalog.themes, themeSel);
                    list.scrollToPosition(themeSel);
                    bindDetailPane();
                    updateFocusVisuals();
                }
            });
        });
    }

    void close() {
        if (!open) return;
        if (pendingPreviewTask != null) {
            main.removeCallbacks(pendingPreviewTask);
            pendingPreviewTask = null;
        }
        previewGen.incrementAndGet();
        // Background downloads continue inside StoreDownloadManager even after closing Store
        open = false;
        container.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(140)
                .withEndAction(() -> container.setVisibility(View.GONE)).start();
        host.onStoreClosed();
    }

    void refreshInstallStates() {
        if (!open) return;
        refreshLocalStateAsync();
    }

    boolean onKeyDown(int keyCode) {
        if (backupBusy) {
            return true;
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                close();
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusArea == FOCUS_LIST) {
                    int sel = currentSel();
                    if (sel > 0) {
                        setCurrentSel(sel - 1);
                    } else {
                        focusArea = FOCUS_TABS;
                        updateFocusVisuals();
                    }
                } else if (focusArea == FOCUS_ACTION) {
                    focusArea = FOCUS_TABS;
                    updateFocusVisuals();
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focusArea == FOCUS_TABS) {
                    focusArea = FOCUS_LIST;
                    updateFocusVisuals();
                } else if (focusArea == FOCUS_LIST) {
                    int sel = currentSel();
                    if (sel < adapter.getItemCount() - 1) {
                        setCurrentSel(sel + 1);
                    }
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focusArea == FOCUS_TABS) {
                    if (tab > TAB_THEMES) {
                        tab--;
                        bindTabList();
                    }
                } else if (tab == TAB_SETTINGS && focusArea == FOCUS_LIST) {
                    if (!isTwoButtonSettingSelected()) {
                        cycleSetting(settingSel, -1);
                    }
                } else if (focusArea == FOCUS_ACTION) {
                    if (actionBtnIdx == 1) {
                        actionBtnIdx = 0;
                        updateFocusVisuals();
                    } else {
                        focusArea = FOCUS_LIST;
                        updateFocusVisuals();
                    }
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focusArea == FOCUS_TABS) {
                    if (tab < TAB_SETTINGS) {
                        tab++;
                        bindTabList();
                    }
                } else if (tab == TAB_SETTINGS && focusArea == FOCUS_LIST) {
                    if (isTwoButtonSettingSelected()) {
                        focusArea = FOCUS_ACTION;
                        actionBtnIdx = 0;
                        updateFocusVisuals();
                    } else {
                        cycleSetting(settingSel, 1);
                    }
                } else if (focusArea == FOCUS_LIST) {
                    if (adapter.getItemCount() > 0) {
                        focusArea = FOCUS_ACTION;
                        actionBtnIdx = 0;
                        updateFocusVisuals();
                    }
                } else if (focusArea == FOCUS_ACTION) {
                    if (btnSecondary.getVisibility() == View.VISIBLE && actionBtnIdx == 0) {
                        actionBtnIdx = 1;
                        updateFocusVisuals();
                    }
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (focusArea == FOCUS_TABS) {
                    focusArea = FOCUS_LIST;
                    updateFocusVisuals();
                } else if (tab == TAB_SETTINGS) {
                    if (isTwoButtonSettingSelected()) {
                        if (focusArea == FOCUS_LIST) {
                            focusArea = FOCUS_ACTION;
                            actionBtnIdx = 0;
                            updateFocusVisuals();
                        } else if (focusArea == FOCUS_ACTION) {
                            executeFocusedAction();
                        }
                    } else {
                        cycleSetting(settingSel, 1);
                    }
                } else if (focusArea == FOCUS_LIST) {
                    if (adapter.getItemCount() > 0) {
                        focusArea = FOCUS_ACTION;
                        actionBtnIdx = 0;
                        updateFocusVisuals();
                    }
                } else if (focusArea == FOCUS_ACTION) {
                    executeFocusedAction();
                }
                return true;

            default:
                return true;
        }
    }

    private int currentSel() {
        if (tab == TAB_THEMES) return themeSel;
        if (tab == TAB_ADDONS) return addonSel;
        return settingSel;
    }

    private void setCurrentSel(int pos) {
        int clamped = Math.max(0, Math.min(pos, Math.max(0, adapter.getItemCount() - 1)));
        if (tab == TAB_THEMES) themeSel = clamped;
        else if (tab == TAB_ADDONS) addonSel = clamped;
        else settingSel = clamped;
        adapter.setSelected(clamped);
        list.smoothScrollToPosition(clamped);
        actionBtnIdx = 0;
        bindDetailPane();
        updateFocusVisuals();
    }

    private void bindTabList() {
        if (catalog == null) return;
        if (tab == TAB_THEMES) {
            themeSel = Math.max(0, Math.min(themeSel, Math.max(0, catalog.themes.size() - 1)));
            adapter.setThemes(catalog.themes, themeSel);
            list.scrollToPosition(themeSel);
        } else if (tab == TAB_ADDONS) {
            addonSel = Math.max(0, Math.min(addonSel, Math.max(0, catalog.addons.size() - 1)));
            adapter.setAddons(catalog.addons, addonSel);
            list.scrollToPosition(addonSel);
        } else {
            settingSel = Math.max(0, Math.min(settingSel, SETTINGS.length - 1));
            adapter.setSettings(SETTINGS, settingSel);
            list.scrollToPosition(settingSel);
            refreshBackupInfoAsync();
        }
        actionBtnIdx = 0;
        bindDetailPane();
        updateFocusVisuals();
    }

    private void bindDetailPane() {
        if (catalog == null) return;
        if (detailScrollView != null) {
            detailScrollView.scrollTo(0, 0);
        }
        if (tab == TAB_THEMES) {
            if (catalog.themes.isEmpty()) {
                detailTitle.setText("No Themes Available");
                detailMeta.setText("");
                detailSummary.setText("The themes catalog could not be loaded.");
                detailFeatures.setText("");
                btnPrimary.setVisibility(View.GONE);
                btnSecondary.setVisibility(View.GONE);
                showPreviewPlaceholder("Themes", 0xFF38BDF8);
                return;
            }
            btnPrimary.setVisibility(View.VISIBLE);
            StoreCatalog.ThemeItem t = catalog.themes.get(themeSel);
            detailTitle.setText(t.name);
            String meta = t.columns + " cols • " + t.dockCount + " dock • "
                    + LauncherPrefs.clockLayoutDisplayName(t.clockLayout);
            if (!t.accentColorHex.isEmpty()) meta += " • " + t.accentColorHex;
            detailMeta.setText(meta);
            detailSummary.setText(t.summary);
            detailFeatures.setText(formatBullets(t.features));

            boolean active = t.id.equals(LauncherPrefs.getActiveThemeId(context));
            boolean downloaded = isThemeDownloadedCached(t.id);
            StoreDownloadManager.DownloadState dlState = downloadManager.getThemeState(t.id);
            boolean downloading = dlState != null && dlState.isActive();
            boolean paused = dlState != null && dlState.isPaused();

            if (t.isResetDefault()) {
                btnPrimary.setText(active ? "Default Active" : "Reset to Default");
                btnPrimary.setTextColor(0xFFFFFFFF);
                btnSecondary.setVisibility(View.GONE);
                actionBtnIdx = 0;
            } else if (downloading || paused) {
                btnPrimary.setText(dlState.buttonText());
                btnPrimary.setTextColor(paused ? 0xFFFDE68A : 0xFF7DD3FC);
                btnSecondary.setText("Cancel");
                btnSecondary.setVisibility(View.VISIBLE);
            } else {
                btnPrimary.setText(active ? "Re-apply Theme" : (downloaded ? "Apply Theme" : "Download & Apply"));
                btnPrimary.setTextColor(active ? 0xFFA6F4C5 : 0xFFFFFFFF);
                if (downloaded) {
                    btnSecondary.setText("Delete Theme");
                    btnSecondary.setVisibility(View.VISIBLE);
                } else {
                    btnSecondary.setVisibility(View.GONE);
                    actionBtnIdx = 0;
                }
            }
            btnSecondary.setTextColor(0xFFFF9B9B);
            progressText.setVisibility(View.GONE);
            loadPreviewImage(t.previewUrl, t.name, t.accentColor);
        } else if (tab == TAB_ADDONS) {
            if (catalog.addons.isEmpty()) {
                detailTitle.setText("No Add-ons Available");
                detailMeta.setText("");
                detailSummary.setText("The add-ons catalog could not be loaded.");
                detailFeatures.setText("");
                btnPrimary.setVisibility(View.GONE);
                btnSecondary.setVisibility(View.GONE);
                showPreviewPlaceholder("Add-ons", 0xFF38BDF8);
                return;
            }
            btnPrimary.setVisibility(View.VISIBLE);
            StoreCatalog.AddonItem a = catalog.addons.get(addonSel);
            detailTitle.setText(a.name);
            detailSummary.setText(a.summary);
            detailFeatures.setText(formatBullets(a.features));

            if (a.isModule()) {
                boolean enabled = LauncherPrefs.isModuleEnabled(context, a.id);
                detailMeta.setText(a.category + "  •  " + (enabled ? "Enabled on Home" : "Disabled (0 overhead)"));
                if (enabled) {
                    btnPrimary.setText("Configure / Open");
                    btnPrimary.setTextColor(0xFFA6F4C5);
                    btnSecondary.setText("Uninstall");
                    btnSecondary.setVisibility(View.VISIBLE);
                } else {
                    btnPrimary.setText("Install / Enable");
                    btnPrimary.setTextColor(0xFFFFFFFF);
                    btnSecondary.setVisibility(View.GONE);
                    actionBtnIdx = 0;
                }
                showPreviewPlaceholder(moduleIconFor(a.id) + "\n" + a.name, 0xFF38BDF8);
                progressText.setVisibility(View.GONE);
            } else {
                String installedPkg = findInstalledPackageCached(a);
                StoreDownloadManager.DownloadState dlState = downloadManager.getAddonState(a.id);
                boolean downloading = dlState != null && dlState.isActive();
                boolean paused = dlState != null && dlState.isPaused();
                boolean hasValidApk = downloadedAddonIds.contains(a.id);

                detailMeta.setText(a.category + "  •  " + (installedPkg != null ? installedPkg : a.packageName));
                if (installedPkg != null) {
                    btnPrimary.setText("Open");
                    btnPrimary.setTextColor(0xFFA6F4C5);
                    btnSecondary.setText("Uninstall");
                    btnSecondary.setVisibility(View.VISIBLE);
                    progressText.setVisibility(View.GONE);
                } else if (downloading || paused) {
                    btnPrimary.setText(dlState.buttonText());
                    btnPrimary.setTextColor(paused ? 0xFFFDE68A : 0xFF7DD3FC);
                    btnSecondary.setText("Cancel");
                    btnSecondary.setVisibility(View.VISIBLE);
                    progressText.setVisibility(View.GONE);
                } else if (hasValidApk) {
                    btnPrimary.setText("Install Downloaded APK");
                    btnPrimary.setTextColor(0xFFA6F4C5);
                    btnSecondary.setText("Delete APK");
                    btnSecondary.setVisibility(View.VISIBLE);
                    progressText.setTextColor(0x88FFFFFF);
                    progressText.setText(StoreDownloadManager.getAddonDisplayPath(a.id));
                    progressText.setVisibility(View.VISIBLE);
                } else {
                    btnPrimary.setText("Download & Install");
                    btnPrimary.setTextColor(0xFFFFFFFF);
                    btnSecondary.setVisibility(View.GONE);
                    actionBtnIdx = 0;
                    progressText.setVisibility(View.GONE);
                }
                loadPreviewImage(a.previewUrl, a.name, 0xFF38BDF8);
            }
            btnSecondary.setTextColor(0xFFFF9B9B);
        } else {
            btnPrimary.setVisibility(View.VISIBLE);
            SettingItem s = SETTINGS[settingSel];
            if ("ram_cleaner".equals(s.id)) {
                LauncherAddons.CapacityInfo cap = LauncherAddons.readCapacity(context);
                detailTitle.setText(s.title);
                detailMeta.setText("RAM: " + LauncherAddons.formatGb(cap.ramAvailBytes) + " free / "
                        + LauncherAddons.formatGb(cap.ramTotalBytes) + "  •  Storage: "
                        + LauncherAddons.formatGb(cap.storageFreeBytes) + " free");
                detailSummary.setText(s.description);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < s.bullets.length; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append("•  ").append(s.bullets[i]);
                }
                detailFeatures.setText(sb.toString());
                if (ramCleanStatusLine != null && !ramCleanStatusLine.isEmpty()) {
                    progressText.setTextColor(0xFFA6F4C5);
                    progressText.setText(ramCleanStatusLine);
                    progressText.setVisibility(View.VISIBLE);
                } else {
                    progressText.setVisibility(View.GONE);
                }
                btnPrimary.setText(ramCleanBusy ? "Cleaning..." : "Clean RAM");
                btnPrimary.setTextColor(0xFFA6F4C5);
                btnSecondary.setText("Storage Cleaner");
                btnSecondary.setTextColor(0xFF93C5FD);
                btnSecondary.setVisibility(View.VISIBLE);
                showPreviewPlaceholder("⚡\n" + LauncherAddons.formatGbShort(cap.ramAvailBytes) + " RAM Free", 0xFF38BDF8);
            } else if ("app_updates".equals(s.id)) {
                bindAppUpdatesDetail(s);
            } else if ("backup_restore".equals(s.id)) {
                String info = getLastBackupInfoCached();
                detailTitle.setText(s.title);
                detailMeta.setText("Last backup: " + info);
                detailSummary.setText(s.description);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < s.bullets.length; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append("•  ").append(s.bullets[i]);
                }
                detailFeatures.setText(sb.toString());
                progressText.setTextColor(0x88FFFFFF);
                progressText.setVisibility(View.VISIBLE);
                progressText.setText(backupStatusLine != null
                        ? backupStatusLine
                        : (SettingsBackupManager.DISPLAY_PATH + "  •  " + info));
                btnPrimary.setText(backupBusy ? "Working..." : "Backup Settings");
                btnPrimary.setTextColor(0xFFA6F4C5);
                btnSecondary.setText("Restore Settings");
                btnSecondary.setTextColor(0xFF93C5FD);
                btnSecondary.setVisibility(View.VISIBLE);
                showPreviewPlaceholder("Backup & Restore\n" + info, 0xFF38BDF8);
            } else {
                String val = settingValueText(s.id);
                detailTitle.setText(s.title);
                detailMeta.setText(s.isAction ? "Action" : ("Current: " + val));
                detailSummary.setText(s.description);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < s.bullets.length; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append("•  ").append(s.bullets[i]);
                }
                detailFeatures.setText(sb.toString());
                progressText.setVisibility(View.GONE);
                btnPrimary.setText(s.isAction ? "Reset All to Default"
                        : ("weather_location".equals(s.id) ? "Change Location"
                        : ("remote_cursor".equals(s.id) ? "Open Remote Settings"
                        : ("Change  ‹ " + val + " ›"))));
                btnPrimary.setTextColor(s.isAction ? 0xFFFF9B9B : 0xFFFFFFFF);
                btnSecondary.setTextColor(0xFFFF9B9B);
                btnSecondary.setVisibility(View.GONE);
                actionBtnIdx = 0;
                showPreviewPlaceholder(val + "\n" + s.title, s.isAction ? 0xFFEF4444 : 0xFF7DD3FC);
            }
        }
    }

    private void updateFocusVisuals() {
        styleTab(tabThemes, TAB_THEMES);
        styleTab(tabAddons, TAB_ADDONS);
        styleTab(tabSettings, TAB_SETTINGS);

        adapter.setListFocused(focusArea == FOCUS_LIST);

        if (actionBtnIdx == 1 && btnSecondary.getVisibility() != View.VISIBLE) {
            actionBtnIdx = 0;
        }
        btnPrimary.setBackgroundResource(focusArea == FOCUS_ACTION && actionBtnIdx == 0
                ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
        btnSecondary.setBackgroundResource(focusArea == FOCUS_ACTION && actionBtnIdx == 1
                ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
    }

    private void styleTab(TextView tv, int tabIndex) {
        boolean active = tab == tabIndex;
        tv.setBackgroundResource(active
                ? (focusArea == FOCUS_TABS ? R.drawable.chip_selected_bg : R.drawable.badge_bg)
                : R.drawable.chip_bg);
        tv.setTextColor(active ? 0xFFFFFFFF : 0xB3FFFFFF);
    }

    // ---------------------------------------------------------------- settings tab logic

    private String settingValueText(String id) {
        switch (id) {
            case "follow_theme":
                return LauncherPrefs.isFollowTheme(context) ? "Follow Theme" : "Keep My Overrides";
            case "clock_layout":
                return LauncherPrefs.clockLayoutDisplayName(LauncherPrefs.getClockLayout(context));
            case "top_bar_style": {
                String st = LauncherPrefs.getTopBarStyle(context);
                if (LauncherPrefs.TOP_BAR_ICON_ONLY.equals(st)) return "Icon Only";
                if (LauncherPrefs.TOP_BAR_HIDDEN.equals(st)) return "Hidden";
                return "Full Pills";
            }
            case "show_inputs":
                return LauncherPrefs.isShowInputsPill(context) ? "On" : "Off";
            case "show_wifi":
                return LauncherPrefs.isShowWifiPill(context) ? "On" : "Off";
            case "dock_title":
                return LauncherPrefs.isDockTitleEnabled(context) ? "On" : "Off";
            case "always_names":
                return LauncherPrefs.isAlwaysShowNames(context) ? "On" : "Off";
            case "dock_band":
                if (!LauncherPrefs.isDockBandVisible(context)) return "Hidden";
                return LauncherPrefs.isDockGlass(context) ? "Frosted" : "Glass Pill";
            case "focus_style":
                return LauncherPrefs.GLASS_STYLE_RIM.equals(LauncherPrefs.getGlassStyle(context))
                        ? "Rim Only" : "Full Glow";
            case "sky_intensity": {
                int s = LauncherPrefs.getSkyIntensity(context);
                if (s <= 0) return "Off";
                if (s <= 50) return "Subtle";
                return "Vivid";
            }
            case "weather_location":
                if (LauncherPrefs.isWeatherManualEnabled(context)) {
                    String city = LauncherPrefs.getWeatherCityName(context);
                    return city.isEmpty() ? "Manual" : city;
                }
                return "Auto (IP)";
            case "remote_cursor":
                return LauncherPrefs.isMouseEnabled(context) ? "Active" : "Off";
            case "ram_cleaner": {
                LauncherAddons.CapacityInfo cap = LauncherAddons.readCapacity(context);
                return LauncherAddons.formatGbShort(cap.ramAvailBytes) + " free";
            }
            case "app_updates": {
                if (otaChecking) return "Checking...";
                AppUpdateManager.UpdateInfo info = otaInfo != null ? otaInfo : AppUpdateManager.getCachedInfo(context);
                if (info.isUpdateAvailable()) return AppUpdateManager.displayTag(info.latestTag, info.latestVersion);
                return "v" + AppUpdateManager.currentVersion();
            }
            case "backup_restore":
                return "JSON";
            case "reset_all":
                return "Restore Defaults";
            default:
                return "";
        }
    }

    private void cycleSetting(int idx, int dir) {
        if (idx < 0 || idx >= SETTINGS.length) return;
        SettingItem s = SETTINGS[idx];
        switch (s.id) {
            case "follow_theme": {
                boolean next = !LauncherPrefs.isFollowTheme(context);
                LauncherPrefs.setFollowTheme(context, next);
                Toast.makeText(context, next
                        ? "Mode: Follow Theme (clears overrides on apply)"
                        : "Mode: Keep My Overrides", Toast.LENGTH_SHORT).show();
                break;
            }
            case "clock_layout": {
                String cur = LauncherPrefs.getClockLayout(context);
                int pos = 0;
                for (int i = 0; i < CLOCK_KEYS.length; i++) {
                    if (CLOCK_KEYS[i].equals(cur)) { pos = i; break; }
                }
                int nextPos = (pos + dir + CLOCK_KEYS.length) % CLOCK_KEYS.length;
                LauncherPrefs.setClockLayout(context, CLOCK_KEYS[nextPos]);
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_CLOCK_LAYOUT);
                break;
            }
            case "top_bar_style": {
                String cur = LauncherPrefs.getTopBarStyle(context);
                int pos = 0;
                for (int i = 0; i < TOP_BAR_KEYS.length; i++) {
                    if (TOP_BAR_KEYS[i].equals(cur)) { pos = i; break; }
                }
                int nextPos = (pos + dir + TOP_BAR_KEYS.length) % TOP_BAR_KEYS.length;
                LauncherPrefs.setTopBarStyle(context, TOP_BAR_KEYS[nextPos]);
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_TOP_BAR_STYLE);
                break;
            }
            case "show_inputs":
                LauncherPrefs.setShowInputsPill(context, !LauncherPrefs.isShowInputsPill(context));
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_SHOW_INPUTS_PILL);
                break;
            case "show_wifi":
                LauncherPrefs.setShowWifiPill(context, !LauncherPrefs.isShowWifiPill(context));
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_SHOW_WIFI_PILL);
                break;
            case "dock_title":
                LauncherPrefs.setDockTitleEnabled(context, !LauncherPrefs.isDockTitleEnabled(context));
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_DOCK_TITLE);
                break;
            case "always_names":
                LauncherPrefs.setAlwaysShowNames(context, !LauncherPrefs.isAlwaysShowNames(context));
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_ALWAYS_SHOW_NAMES);
                break;
            case "dock_band": {
                // Cycle: Glass Pill (0) -> Frosted (1) -> Hidden (2)
                int cur = !LauncherPrefs.isDockBandVisible(context) ? 2
                        : LauncherPrefs.isDockGlass(context) ? 1 : 0;
                int next = (cur + dir + 3) % 3;
                if (next == 0) {
                    LauncherPrefs.setDockBandVisible(context, true);
                    LauncherPrefs.setDockGlass(context, false);
                } else if (next == 1) {
                    LauncherPrefs.setDockBandVisible(context, true);
                    LauncherPrefs.setDockGlass(context, true);
                } else {
                    LauncherPrefs.setDockBandVisible(context, false);
                }
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_DOCK_BAND_STYLE);
                break;
            }
            case "focus_style": {
                boolean rim = LauncherPrefs.GLASS_STYLE_RIM.equals(LauncherPrefs.getGlassStyle(context));
                LauncherPrefs.setGlassStyle(context, rim ? LauncherPrefs.GLASS_STYLE_FULL : LauncherPrefs.GLASS_STYLE_RIM);
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_GLASS_STYLE);
                break;
            }
            case "sky_intensity": {
                int cur = LauncherPrefs.getSkyIntensity(context);
                int pos = cur <= 0 ? 0 : (cur <= 50 ? 1 : 2);
                int nextPos = (pos + dir + SKY_VALUES.length) % SKY_VALUES.length;
                LauncherPrefs.setSkyIntensity(context, SKY_VALUES[nextPos]);
                LauncherPrefs.markOverridden(context, LauncherPrefs.OVR_SKY_INTENSITY);
                break;
            }
            case "weather_location": {
                final int settingIndex = idx;
                LauncherAddons.showLocationPickerDialog(context, netIo, main, () -> {
                    adapter.notifyItemChanged(settingIndex);
                    bindDetailPane();
                    updateFocusVisuals();
                    host.onModulesChanged();
                });
                return;
            }
            case "remote_cursor":
                close();
                host.onOpenRemoteSettings();
                return;
            case "backup_restore":
                if (actionBtnIdx == 1) {
                    triggerRestore();
                } else {
                    triggerBackup();
                }
                return;
            case "reset_all":
                LauncherPrefs.resetThemeToDefault(context);
                host.onThemeApplied();
                adapter.notifyDataSetChanged();
                bindDetailPane();
                updateFocusVisuals();
                Toast.makeText(context, "All layout settings reset to default", Toast.LENGTH_SHORT).show();
                return;
        }
        adapter.notifyItemChanged(idx);
        bindDetailPane();
        updateFocusVisuals();
        host.onSettingsChanged();
    }

    // ---------------------------------------------------------------- actions

    private void executeFocusedAction() {
        if (catalog == null) return;
        if (tab == TAB_THEMES) {
            if (themeSel < catalog.themes.size()) {
                StoreCatalog.ThemeItem theme = catalog.themes.get(themeSel);
                StoreDownloadManager.DownloadState dlState = downloadManager.getThemeState(theme.id);
                boolean downloading = dlState != null && dlState.isActive();
                boolean paused = dlState != null && dlState.isPaused();
                if (downloading) {
                    if (actionBtnIdx == 1) {
                        downloadManager.cancelTheme(theme.id);
                        actionBtnIdx = 0;
                        Toast.makeText(context, "Cancelled: " + theme.name, Toast.LENGTH_SHORT).show();
                    } else {
                        downloadManager.pauseTheme(theme.id);
                    }
                } else if (paused) {
                    if (actionBtnIdx == 1) {
                        downloadManager.cancelTheme(theme.id);
                        actionBtnIdx = 0;
                        Toast.makeText(context, "Cancelled: " + theme.name, Toast.LENGTH_SHORT).show();
                    } else {
                        downloadManager.resumeTheme(theme);
                    }
                } else if (actionBtnIdx == 1 && !theme.isResetDefault()
                        && isThemeDownloadedCached(theme.id)) {
                    deleteTheme(theme);
                } else {
                    applyTheme(theme);
                }
            }
        } else if (tab == TAB_ADDONS) {
            if (addonSel < catalog.addons.size()) {
                StoreCatalog.AddonItem addon = catalog.addons.get(addonSel);
                if (addon.isModule()) {
                    boolean enabled = LauncherPrefs.isModuleEnabled(context, addon.id);
                    if (!enabled) {
                        enableModule(addon);
                    } else if (actionBtnIdx == 0) {
                        close();
                        host.onOpenModule(addon.id);
                    } else {
                        disableModule(addon);
                    }
                } else {
                    String installedPkg = findInstalledPackageCached(addon);
                    StoreDownloadManager.DownloadState dlState = downloadManager.getAddonState(addon.id);
                    boolean downloading = dlState != null && dlState.isActive();
                    boolean paused = dlState != null && dlState.isPaused();
                    boolean hasValidApk = downloadedAddonIds.contains(addon.id);

                    if (installedPkg != null) {
                        if (actionBtnIdx == 0) openAddon(installedPkg);
                        else uninstallAddon(installedPkg);
                    } else if (downloading) {
                        if (actionBtnIdx == 1) {
                            downloadManager.cancelAddon(addon.id);
                            actionBtnIdx = 0;
                            Toast.makeText(context, "Cancelled: " + addon.name, Toast.LENGTH_SHORT).show();
                        } else {
                            downloadManager.pauseAddon(addon.id);
                        }
                    } else if (paused) {
                        if (actionBtnIdx == 1) {
                            downloadManager.cancelAddon(addon.id);
                            actionBtnIdx = 0;
                            Toast.makeText(context, "Cancelled: " + addon.name, Toast.LENGTH_SHORT).show();
                        } else {
                            downloadManager.resumeAddon(addon);
                        }
                    } else if (hasValidApk) {
                        if (actionBtnIdx == 1) {
                            deleteAddonApk(addon);
                        } else {
                            installDownloadedAddon(addon);
                        }
                    } else {
                        startAddonDownload(addon);
                    }
                }
            }
        } else {
            if (isSettingSelected("ram_cleaner")) {
                if (actionBtnIdx == 1) {
                    close();
                    host.onOpenStorageCleaner();
                } else {
                    triggerRamClean();
                }
            } else if (isSettingSelected("app_updates")) {
                executeAppUpdateAction();
            } else if (isSettingSelected("backup_restore")) {
                if (actionBtnIdx == 1) {
                    triggerRestore();
                } else {
                    triggerBackup();
                }
            } else {
                cycleSetting(settingSel, 1);
            }
        }
    }

    // ---------------------------------------------------------------- backup & restore

    private boolean isSettingSelected(String id) {
        return settingSel >= 0 && settingSel < SETTINGS.length
                && id.equals(SETTINGS[settingSel].id);
    }

    private boolean isBackupRestoreSelected() {
        return isSettingSelected("backup_restore");
    }

    private boolean isTwoButtonSettingSelected() {
        return isSettingSelected("backup_restore")
                || isSettingSelected("ram_cleaner")
                || isSettingSelected("app_updates");
    }

    private void triggerRamClean() {
        if (ramCleanBusy) return;
        ramCleanBusy = true;
        ramCleanStatusLine = "Clearing background apps and re-measuring RAM...";
        bindDetailPane();
        updateFocusVisuals();
        SystemToolsManager.cleanRam(context, main, result -> {
            ramCleanBusy = false;
            ramCleanStatusLine = result.summary;
            Toast.makeText(context, result.summary, Toast.LENGTH_LONG).show();
            if (open && tab == TAB_SETTINGS) {
                int idx = findSettingIndex("ram_cleaner");
                if (idx >= 0) adapter.notifyItemChanged(idx);
                if (isSettingSelected("ram_cleaner")) {
                    bindDetailPane();
                    updateFocusVisuals();
                }
            }
        });
    }

    private void bindAppUpdatesDetail(SettingItem s) {
        AppUpdateManager.UpdateInfo info = otaInfo != null ? otaInfo : AppUpdateManager.getCachedInfo(context);
        StoreDownloadManager.DownloadState dlState = downloadManager.getAddonState(AppUpdateManager.OTA_ITEM_ID);
        boolean downloading = dlState != null && dlState.isActive();
        boolean paused = dlState != null && dlState.isPaused();

        detailTitle.setText(s.title);
        String verHeader = "Current: v" + AppUpdateManager.currentVersion();
        if (info.isUpdateAvailable()) {
            verHeader += "  •  Available: " + AppUpdateManager.displayTag(info.latestTag, info.latestVersion);
        } else {
            verHeader += "  •  " + AppUpdateManager.formatLastCheck(info.lastCheckMs);
        }
        detailMeta.setText(verHeader);

        if (otaChecking) {
            detailSummary.setText("Checking GitHub Releases for a newer GlassDeck build...");
        } else {
            detailSummary.setText(info.statusHeadline());
        }

        if (info.releaseNotes != null && !info.releaseNotes.isEmpty()) {
            String notes = info.releaseNotes.trim();
            if (notes.length() > 360) notes = notes.substring(0, 357) + "...";
            detailFeatures.setText(notes);
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.bullets.length; i++) {
                if (i > 0) sb.append('\n');
                sb.append("•  ").append(s.bullets[i]);
            }
            detailFeatures.setText(sb.toString());
        }

        File otaApk = info.isUpdateAvailable()
                ? new File(StoreDownloadManager.getApksDir(), info.apkFileName())
                : null;
        boolean hasDownloadedOta = otaApk != null && otaApk.isFile() && otaApk.length() > 1024L;

        if (downloading || paused) {
            btnPrimary.setText(dlState.buttonText());
            btnPrimary.setTextColor(paused ? 0xFFFDE68A : 0xFF7DD3FC);
            btnSecondary.setText("Cancel");
            btnSecondary.setTextColor(0xFFFF9B9B);
            btnSecondary.setVisibility(View.VISIBLE);
            progressText.setTextColor(0x88FFFFFF);
            progressText.setText("Download/GlassDeck/apks/" + info.apkFileName());
            progressText.setVisibility(View.VISIBLE);
        } else if (info.isUpdateAvailable()) {
            btnPrimary.setText(hasDownloadedOta ? "Install Update" : "Download & Install Update");
            btnPrimary.setTextColor(0xFFA6F4C5);
            btnSecondary.setText("Check Again");
            btnSecondary.setTextColor(0xFF93C5FD);
            btnSecondary.setVisibility(View.VISIBLE);
            progressText.setTextColor(0xFF93C5FD);
            progressText.setText("Ready: " + AppUpdateManager.displayTag(info.latestTag, info.latestVersion)
                    + (hasDownloadedOta ? " (downloaded)" : ""));
            progressText.setVisibility(View.VISIBLE);
        } else {
            btnPrimary.setText(otaChecking ? "Checking..." : "Check for Updates");
            btnPrimary.setTextColor(0xFFFFFFFF);
            btnSecondary.setVisibility(View.GONE);
            actionBtnIdx = 0;
            progressText.setTextColor(0x88FFFFFF);
            progressText.setText(info.statusHeadline());
            progressText.setVisibility(info.status == AppUpdateManager.Status.IDLE ? View.GONE : View.VISIBLE);
        }

        int accent = info.isUpdateAvailable() ? 0xFFA6F4C5 : 0xFF38BDF8;
        String placeholder = info.isUpdateAvailable()
                ? ("Update\n" + AppUpdateManager.displayTag(info.latestTag, info.latestVersion))
                : ("GlassDeck\nv" + AppUpdateManager.currentVersion());
        showPreviewPlaceholder(placeholder, accent);
    }

    private void executeAppUpdateAction() {
        AppUpdateManager.UpdateInfo info = otaInfo != null ? otaInfo : AppUpdateManager.getCachedInfo(context);
        StoreDownloadManager.DownloadState dlState = downloadManager.getAddonState(AppUpdateManager.OTA_ITEM_ID);
        boolean downloading = dlState != null && dlState.isActive();
        boolean paused = dlState != null && dlState.isPaused();

        if (downloading) {
            if (actionBtnIdx == 1) {
                downloadManager.cancelAddon(AppUpdateManager.OTA_ITEM_ID);
                actionBtnIdx = 0;
                Toast.makeText(context, "Update download cancelled", Toast.LENGTH_SHORT).show();
            } else {
                downloadManager.pauseAddon(AppUpdateManager.OTA_ITEM_ID);
            }
            return;
        }
        if (paused) {
            if (actionBtnIdx == 1) {
                downloadManager.cancelAddon(AppUpdateManager.OTA_ITEM_ID);
                actionBtnIdx = 0;
                Toast.makeText(context, "Update download cancelled", Toast.LENGTH_SHORT).show();
            } else {
                downloadManager.resume(AppUpdateManager.OTA_ITEM_ID);
            }
            return;
        }

        if (info.isUpdateAvailable() && actionBtnIdx == 0) {
            File apkFile = new File(StoreDownloadManager.getApksDir(), info.apkFileName());
            if (apkFile.isFile() && StoreDownloadManager.isValidApkFile(context, apkFile)) {
                launchApkInstaller(apkFile);
                return;
            }
            if (!SettingsBackupManager.hasStoragePermission(context)) {
                pendingDownloadIsOta = true;
                host.requestAddonStoragePermission();
                return;
            }
            downloadManager.enqueueDirectApk(
                    AppUpdateManager.OTA_ITEM_ID,
                    "GlassDeck " + AppUpdateManager.displayTag(info.latestTag, info.latestVersion),
                    info.apkUrl,
                    info.apkFileName());
            bindDetailPane();
            updateFocusVisuals();
            return;
        }

        checkForAppUpdatesNow();
    }

    private void checkForAppUpdatesNow() {
        if (otaChecking) return;
        otaChecking = true;
        if (open && tab == TAB_SETTINGS) {
            int idx = findSettingIndex("app_updates");
            if (idx >= 0) adapter.notifyItemChanged(idx);
            if (isSettingSelected("app_updates")) {
                bindDetailPane();
                updateFocusVisuals();
            }
        }
        AppUpdateManager.checkForUpdates(context, main, result -> {
            otaChecking = false;
            otaInfo = result;
            host.onUpdateBadgeChanged();
            Toast.makeText(context, result.statusHeadline(), Toast.LENGTH_LONG).show();
            if (open && tab == TAB_SETTINGS) {
                int idx = findSettingIndex("app_updates");
                if (idx >= 0) adapter.notifyItemChanged(idx);
                if (isSettingSelected("app_updates")) {
                    bindDetailPane();
                    updateFocusVisuals();
                }
            }
        });
    }

    private int findSettingIndex(String id) {
        for (int i = 0; i < SETTINGS.length; i++) {
            if (id.equals(SETTINGS[i].id)) return i;
        }
        return -1;
    }

    private String getLastBackupInfoCached() {
        return lastBackupInfoCache != null ? lastBackupInfoCache : "No backup found yet";
    }

    private void refreshBackupInfoAsync() {
        netIo.execute(() -> {
            String info = SettingsBackupManager.getLastBackupInfo();
            main.post(() -> {
                lastBackupInfoCache = info;
                if (open && tab == TAB_SETTINGS) {
                    int idx = findSettingIndex("backup_restore");
                    if (idx >= 0) adapter.notifyItemChanged(idx);
                    if (isBackupRestoreSelected()) {
                        bindDetailPane();
                        updateFocusVisuals();
                    }
                }
            });
        });
    }

    void onStoragePermissionGrantedForBackup() {
        if (!open) return;
        performBackup();
    }

    void onStoragePermissionGrantedForRestore() {
        if (!open) return;
        refreshBackupInfoAsync();
        showRestoreConfirmDialog();
    }

    void onStoragePermissionGrantedForAddon() {
        if (pendingDownloadIsOta) {
            pendingDownloadIsOta = false;
            AppUpdateManager.UpdateInfo info = otaInfo != null ? otaInfo : AppUpdateManager.getCachedInfo(context);
            if (info.isUpdateAvailable()) {
                downloadManager.enqueueDirectApk(
                        AppUpdateManager.OTA_ITEM_ID,
                        "GlassDeck " + AppUpdateManager.displayTag(info.latestTag, info.latestVersion),
                        info.apkUrl,
                        info.apkFileName());
                if (open && tab == TAB_SETTINGS && isSettingSelected("app_updates")) {
                    bindDetailPane();
                    updateFocusVisuals();
                }
            }
            return;
        }
        StoreCatalog.AddonItem addon = pendingDownloadAddon;
        pendingDownloadAddon = null;
        if (addon == null) return;
        refreshLocalStateAsync();
        downloadManager.enqueueAddon(addon);
        if (open && tab == TAB_ADDONS) {
            int idx = findAddonIndex(addon.id);
            if (idx >= 0) adapter.notifyItemChanged(idx);
            if (addonSel == idx) {
                bindDetailPane();
                updateFocusVisuals();
            }
        }
    }

    void onStoragePermissionDenied(String message) {
        pendingDownloadAddon = null;
        pendingDownloadIsOta = false;
        backupBusy = false;
        backupStatusLine = message;
        if (open && tab == TAB_SETTINGS) {
            bindDetailPane();
            updateFocusVisuals();
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show();
    }

    private void triggerBackup() {
        if (backupBusy) return;
        if (!SettingsBackupManager.hasStoragePermission(context)) {
            backupStatusLine = "Requesting storage permission...";
            bindDetailPane();
            updateFocusVisuals();
            host.requestBackupStoragePermission();
            return;
        }
        performBackup();
    }

    private void triggerRestore() {
        if (backupBusy) return;
        if (!SettingsBackupManager.hasStoragePermission(context)) {
            backupStatusLine = "Requesting storage permission...";
            bindDetailPane();
            updateFocusVisuals();
            host.requestRestoreStoragePermission();
            return;
        }
        showRestoreConfirmDialog();
    }

    private void performBackup() {
        backupBusy = true;
        backupStatusLine = "Backing up settings to " + SettingsBackupManager.DISPLAY_PATH + "...";
        bindDetailPane();
        updateFocusVisuals();

        netIo.execute(() -> {
            SettingsBackupManager.Result res = SettingsBackupManager.backup(context.getApplicationContext());
            String info = SettingsBackupManager.getLastBackupInfo();
            main.post(() -> {
                backupBusy = false;
                lastBackupInfoCache = info;
                if (res.success) {
                    backupStatusLine = "Backed up " + res.count + " settings  •  " + info;
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show();
                } else {
                    backupStatusLine = res.message;
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show();
                }
                if (open && tab == TAB_SETTINGS) {
                    int idx = findSettingIndex("backup_restore");
                    if (idx >= 0) adapter.notifyItemChanged(idx);
                    bindDetailPane();
                    updateFocusVisuals();
                }
            });
        });
    }

    private void performRestore() {
        backupBusy = true;
        backupStatusLine = "Validating and restoring backup...";
        bindDetailPane();
        updateFocusVisuals();

        netIo.execute(() -> {
            SettingsBackupManager.Result res = SettingsBackupManager.restore(context.getApplicationContext());
            String info = SettingsBackupManager.getLastBackupInfo();
            main.post(() -> {
                backupBusy = false;
                lastBackupInfoCache = info;
                if (res.success) {
                    backupStatusLine = res.message + "  •  " + info;
                    host.onSettingsRestored();
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show();
                } else {
                    backupStatusLine = res.message;
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show();
                }
                if (open && tab == TAB_SETTINGS) {
                    adapter.notifyDataSetChanged();
                    bindDetailPane();
                    updateFocusVisuals();
                }
            });
        });
    }

    private void showRestoreConfirmDialog() {
        float d = context.getResources().getDisplayMetrics().density;

        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(Math.round(24 * d), Math.round(22 * d), Math.round(24 * d), Math.round(20 * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEB151822);
        bg.setCornerRadius(18 * d);
        bg.setStroke(Math.max(1, Math.round(d)), 0x33FFFFFF);
        panel.setBackground(bg);

        TextView title = new TextView(context);
        title.setTypeface(Fonts.outfit(context, 500));
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(19f);
        title.setText("Restore Settings");
        panel.addView(title);

        TextView msg = new TextView(context);
        msg.setTypeface(Fonts.outfit(context, 300));
        msg.setTextColor(0xE6FFFFFF);
        msg.setTextSize(14f);
        msg.setLineSpacing(2 * d, 1.2f);
        msg.setText("Restore saved settings? Current settings will be replaced.");
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = Math.round(10 * d);
        panel.addView(msg, msgLp);

        TextView meta = new TextView(context);
        meta.setTypeface(Fonts.outfit(context, 300));
        meta.setTextColor(0xFF93C5FD);
        meta.setTextSize(12f);
        meta.setLineSpacing(2 * d, 1.2f);
        meta.setText("Last backup: " + getLastBackupInfoCached() + "\n" + SettingsBackupManager.DISPLAY_PATH);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = Math.round(8 * d);
        panel.addView(meta, metaLp);

        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = Math.round(18 * d);

        TextView btnCancel = makeConfirmButton("Cancel", 0xD9FFFFFF, d);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(38 * d));
        cancelLp.setMarginEnd(Math.round(10 * d));
        btnRow.addView(btnCancel, cancelLp);

        TextView btnConfirm = makeConfirmButton("Restore", 0xFF93C5FD, d);
        btnRow.addView(btnConfirm, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(38 * d)));
        panel.addView(btnRow, brLp);

        Dialog dialog = new Dialog(context, android.R.style.Theme_Translucent_NoTitleBar);
        dialog.setContentView(panel);
        dialog.setCancelable(true);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.55f);
            w.setGravity(Gravity.CENTER);
        }

        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnConfirm.setOnClickListener(v -> {
            dialog.dismiss();
            performRestore();
        });

        dialog.show();
        if (w != null) {
            int width = Math.min(Math.round(460 * d),
                    context.getResources().getDisplayMetrics().widthPixels - Math.round(64 * d));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        btnCancel.requestFocus();
    }

    private TextView makeConfirmButton(String label, int textColor, float d) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTypeface(Fonts.outfit(context, 400));
        tv.setTextSize(13f);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(true);
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setMinWidth(Math.round(104 * d));
        tv.setPadding(Math.round(18 * d), Math.round(6 * d), Math.round(18 * d), Math.round(6 * d));

        StateListDrawable sld = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0x47FFFFFF);
        focused.setCornerRadius(10 * d);
        focused.setStroke(Math.max(1, Math.round(1.5f * d)), 0xCCFFFFFF);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0x1FFFFFFF);
        normal.setCornerRadius(10 * d);
        normal.setStroke(Math.max(1, Math.round(d)), 0x2EFFFFFF);
        sld.addState(new int[] {android.R.attr.state_focused}, focused);
        sld.addState(new int[] {android.R.attr.state_pressed}, focused);
        sld.addState(new int[0], normal);
        tv.setBackground(sld);
        return tv;
    }

    private void enableModule(StoreCatalog.AddonItem addon) {
        LauncherPrefs.setModuleEnabled(context, addon.id, true);
        if (LauncherAddons.MOD_AMBIENT_GLOW.equals(addon.id)) {
            LauncherPrefs.setAppGlowEnabled(context, true);
        }
        actionBtnIdx = 0;
        adapter.notifyItemChanged(addonSel);
        bindDetailPane();
        updateFocusVisuals();
        host.onModulesChanged();
        Toast.makeText(context, "Enabled: " + addon.name, Toast.LENGTH_SHORT).show();
    }

    private void disableModule(StoreCatalog.AddonItem addon) {
        LauncherPrefs.setModuleEnabled(context, addon.id, false);
        if (LauncherAddons.MOD_SLEEP.equals(addon.id)) {
            LauncherPrefs.setSleepEndMs(context, 0L);
        } else if (LauncherAddons.MOD_BRIGHTNESS.equals(addon.id)) {
            LauncherPrefs.setBrightnessDimPct(context, 0);
            LauncherPrefs.setNightMode(context, false);
        } else if (LauncherAddons.MOD_QUIET.equals(addon.id)) {
            LauncherPrefs.setQuietCapPct(context, 0);
        } else if (LauncherAddons.MOD_CLOCK_SAVER.equals(addon.id)) {
            LauncherPrefs.setClockSaverIdleEnabled(context, false);
        }
        actionBtnIdx = 0;
        adapter.notifyItemChanged(addonSel);
        bindDetailPane();
        updateFocusVisuals();
        host.onModulesChanged();
        Toast.makeText(context, "Uninstalled: " + addon.name, Toast.LENGTH_SHORT).show();
    }

    private void deleteTheme(StoreCatalog.ThemeItem theme) {
        if (theme == null || theme.isResetDefault()) return;
        downloadManager.cancelTheme(theme.id);
        downloadManager.clearThemeReady(theme.id);
        boolean wasActive = theme.id.equals(LauncherPrefs.getActiveThemeId(context));
        StoreCatalog.deleteTheme(context, theme.id);
        downloadedThemeIds.remove(theme.id);
        if (wasActive) {
            LauncherPrefs.resetThemeToDefault(context);
            host.onThemeApplied();
        }
        actionBtnIdx = 0;
        adapter.notifyDataSetChanged();
        bindDetailPane();
        updateFocusVisuals();
        Toast.makeText(context, wasActive
                ? "Deleted " + theme.name + " & reset to Default"
                : "Deleted theme: " + theme.name, Toast.LENGTH_SHORT).show();
    }

    private void applyTheme(StoreCatalog.ThemeItem theme) {
        if (theme.isResetDefault()) {
            LauncherPrefs.resetThemeToDefault(context);
            adapter.notifyDataSetChanged();
            bindDetailPane();
            updateFocusVisuals();
            host.onThemeApplied();
            Toast.makeText(context, "Restored default GlassDeck theme", Toast.LENGTH_SHORT).show();
            return;
        }

        // If already downloaded locally, apply immediately without hitting the network
        if (isThemeDownloadedCached(theme.id)) {
            netIo.execute(() -> {
                StoreCatalog.ThemeItem localResolved = StoreCatalog.loadLocalThemeConfig(context, theme);
                File wpFile = StoreCatalog.getThemeWallpaperFile(context, localResolved.id);
                boolean hasWp = !localResolved.wallpaperDisabled && wpFile.isFile() && wpFile.length() > 0L;
                main.post(() -> applyResolvedTheme(localResolved, wpFile, hasWp));
            });
            return;
        }

        downloadManager.enqueueTheme(theme);
        if (open && tab == TAB_THEMES) {
            int idx = findThemeIndex(theme.id);
            if (idx >= 0) adapter.notifyItemChanged(idx);
            if (themeSel == idx) {
                bindDetailPane();
                updateFocusVisuals();
            }
        }
    }

    private void applyResolvedTheme(StoreCatalog.ThemeItem resolved, File wpFile, boolean hasWallpaper) {
        if (resolved == null) return;
        downloadManager.clearThemeReady(resolved.id);
        if (resolved.wallpaperDisabled) {
            LauncherPrefs.saveWallpaper(context, LauncherPrefs.WP_TYPE_PRESET, LauncherPrefs.WP_DEFAULT_PRESET);
        } else if (hasWallpaper && wpFile != null && wpFile.isFile()) {
            LauncherPrefs.saveWallpaper(context, LauncherPrefs.WP_TYPE_CUSTOM, wpFile.getAbsolutePath());
        } else {
            String fallback = (resolved.presetWallpaper != null && !resolved.presetWallpaper.isEmpty())
                    ? resolved.presetWallpaper : LauncherPrefs.WP_DEFAULT_PRESET;
            LauncherPrefs.saveWallpaper(context, LauncherPrefs.WP_TYPE_PRESET, fallback);
        }
        commitThemeSettings(resolved);
    }

    private void commitThemeSettings(StoreCatalog.ThemeItem theme) {
        boolean follow = LauncherPrefs.isFollowTheme(context);
        if (follow) {
            LauncherPrefs.clearManualOverrides(context);
        }

        LauncherPrefs.setBackgroundColorHex(context,
                !theme.backgroundColorHex.isEmpty() ? theme.backgroundColorHex : LauncherPrefs.DEFAULT_BACKGROUND_COLOR);
        LauncherPrefs.setDockRowEnabled(context,
                theme.dockRow != null ? theme.dockRow : LauncherPrefs.DEFAULT_DOCK_ROW);
        LauncherPrefs.setDockOpacity(context,
                theme.dockOpacity != null ? theme.dockOpacity : LauncherPrefs.DEFAULT_DOCK_OPACITY);
        LauncherPrefs.setRowsBelowDock(context,
                theme.rowsBelowDock != null ? theme.rowsBelowDock : LauncherPrefs.DEFAULT_ROWS_BELOW_DOCK);
        LauncherPrefs.setShowGreeting(context,
                theme.showGreeting != null ? theme.showGreeting : LauncherPrefs.DEFAULT_SHOW_GREETING);

        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_DOCK_BAND_STYLE)) {
            LauncherPrefs.setDockBandVisible(context,
                    theme.dockBand != null ? theme.dockBand : LauncherPrefs.DEFAULT_DOCK_BAND_VISIBLE);
            LauncherPrefs.setDockGlass(context,
                    theme.dockGlass != null ? theme.dockGlass : LauncherPrefs.DEFAULT_DOCK_GLASS);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_GLASS_STYLE)) {
            LauncherPrefs.setGlassStyle(context,
                    !theme.glassStyle.isEmpty() ? theme.glassStyle : LauncherPrefs.DEFAULT_GLASS_STYLE);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_TOP_BAR_STYLE)) {
            boolean iconOnly = theme.topBarIconsOnly != null ? theme.topBarIconsOnly
                    : Boolean.TRUE.equals(StoreCatalog.defaultIconOnlyForTheme(theme.id));
            LauncherPrefs.setTopBarIconsOnly(context, iconOnly);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_SHOW_INPUTS_PILL)) {
            LauncherPrefs.setShowInputsPill(context,
                    theme.showInputsPill != null ? theme.showInputsPill : LauncherPrefs.DEFAULT_SHOW_INPUTS_PILL);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_SHOW_WIFI_PILL)) {
            LauncherPrefs.setShowWifiPill(context,
                    theme.showWifiPill != null ? theme.showWifiPill : LauncherPrefs.DEFAULT_SHOW_WIFI_PILL);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_DOCK_TITLE)) {
            LauncherPrefs.setDockTitleEnabled(context,
                    theme.dockTitle != null ? theme.dockTitle : LauncherPrefs.DEFAULT_DOCK_TITLE);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_ALWAYS_SHOW_NAMES)) {
            LauncherPrefs.setAlwaysShowNames(context,
                    theme.alwaysShowNames != null ? theme.alwaysShowNames : LauncherPrefs.DEFAULT_ALWAYS_SHOW_NAMES);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_SKY_INTENSITY)) {
            int sky = theme.skyIntensity != null ? theme.skyIntensity : LauncherPrefs.DEFAULT_SKY_INTENSITY;
            LauncherPrefs.setSkyIntensity(context, sky);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_APP_GLOW)) {
            boolean glow = theme.appGlow != null ? theme.appGlow : LauncherPrefs.DEFAULT_APP_GLOW;
            LauncherPrefs.setAppGlowEnabled(context, glow);
        }
        if (!LauncherPrefs.isOverridden(context, LauncherPrefs.OVR_CLOCK_LAYOUT)) {
            String clock = (theme.clockLayout != null && !theme.clockLayout.isEmpty())
                    ? theme.clockLayout : StoreCatalog.defaultClockForTheme(theme.id);
            LauncherPrefs.setClockLayout(context, clock);
        }

        LauncherPrefs.setActiveThemeId(context, theme.id);
        if (!theme.isResetDefault()) {
            downloadedThemeIds.add(theme.id);
        }
        LauncherPrefs.setGridColumns(context, theme.columns);
        LauncherPrefs.setDockCount(context, theme.dockCount);
        LauncherPrefs.setWallpaperDimAlpha(context, theme.dimAlpha);
        LauncherPrefs.setAccentColor(context, theme.accentColor);

        adapter.notifyDataSetChanged();
        bindDetailPane();
        updateFocusVisuals();
        host.onThemeApplied();
        Toast.makeText(context, "Applied theme: " + theme.name, Toast.LENGTH_SHORT).show();
    }

    private void startAddonDownload(StoreCatalog.AddonItem addon) {
        if (addon == null || addon.isModule()) return;
        if (!SettingsBackupManager.hasStoragePermission(context)) {
            pendingDownloadAddon = addon;
            host.requestAddonStoragePermission();
            return;
        }
        downloadManager.enqueueAddon(addon);
        if (open && tab == TAB_ADDONS) {
            int idx = findAddonIndex(addon.id);
            if (idx >= 0) adapter.notifyItemChanged(idx);
            if (addonSel == idx) {
                bindDetailPane();
                updateFocusVisuals();
            }
        }
    }

    private void installDownloadedAddon(StoreCatalog.AddonItem addon) {
        File apkFile = StoreDownloadManager.getAddonApkFile(addon.id);
        netIo.execute(() -> {
            boolean valid = StoreDownloadManager.isValidApkFile(context, apkFile);
            main.post(() -> {
                if (valid) {
                    launchApkInstaller(apkFile);
                } else {
                    downloadManager.deleteAddonApk(addon.id);
                    downloadedAddonIds.remove(addon.id);
                    Toast.makeText(context, "Saved APK was invalid — tap Download & Install to retry",
                            Toast.LENGTH_LONG).show();
                    if (open && tab == TAB_ADDONS) {
                        int idx = findAddonIndex(addon.id);
                        if (idx >= 0) adapter.notifyItemChanged(idx);
                        if (addonSel == idx) {
                            bindDetailPane();
                            updateFocusVisuals();
                        }
                    }
                }
            });
        });
    }

    private void deleteAddonApk(StoreCatalog.AddonItem addon) {
        if (addon == null) return;
        downloadManager.deleteAddonApk(addon.id);
        downloadedAddonIds.remove(addon.id);
        actionBtnIdx = 0;
        if (open && tab == TAB_ADDONS) {
            int idx = findAddonIndex(addon.id);
            if (idx >= 0) adapter.notifyItemChanged(idx);
            bindDetailPane();
            updateFocusVisuals();
        }
        Toast.makeText(context, "Deleted APK: " + addon.name, Toast.LENGTH_SHORT).show();
    }

    private void handleDownloadStateChanged(StoreDownloadManager.DownloadState state) {
        if (catalog == null || state == null) return;
        if (AppUpdateManager.OTA_ITEM_ID.equals(state.itemId)) {
            if (tab == TAB_SETTINGS) {
                int idx = findSettingIndex("app_updates");
                if (idx >= 0) adapter.notifyItemChanged(idx);
                if (isSettingSelected("app_updates")) {
                    updateActionButtonsForState(state);
                }
            }
            return;
        }
        if (state.isTheme && tab == TAB_THEMES) {
            int idx = findThemeIndex(state.itemId);
            if (idx >= 0) {
                adapter.notifyItemChanged(idx);
                if (idx == themeSel) {
                    updateActionButtonsForState(state);
                }
            }
        } else if (!state.isTheme && tab == TAB_ADDONS) {
            int idx = findAddonIndex(state.itemId);
            if (idx >= 0) {
                adapter.notifyItemChanged(idx);
                if (idx == addonSel) {
                    updateActionButtonsForState(state);
                }
            }
        }
    }

    private void updateActionButtonsForState(StoreDownloadManager.DownloadState state) {
        if (state.isActive() || state.isPaused()) {
            btnPrimary.setText(state.buttonText());
            btnPrimary.setTextColor(state.isPaused() ? 0xFFFDE68A : 0xFF7DD3FC);
            btnSecondary.setText("Cancel");
            btnSecondary.setTextColor(0xFFFF9B9B);
            btnSecondary.setVisibility(View.VISIBLE);
            if (!AppUpdateManager.OTA_ITEM_ID.equals(state.itemId)) {
                progressText.setVisibility(View.GONE);
            }
            updateFocusVisuals();
        } else {
            boolean wasActionFocused = (focusArea == FOCUS_ACTION);
            bindDetailPane();
            if (wasActionFocused) {
                focusArea = FOCUS_ACTION;
                if (btnSecondary.getVisibility() != View.VISIBLE) {
                    actionBtnIdx = 0;
                }
            }
            updateFocusVisuals();
        }
    }

    private boolean handleDownloadCompleted(StoreDownloadManager.DownloadState state) {
        if (state == null) return false;
        if (AppUpdateManager.OTA_ITEM_ID.equals(state.itemId)) {
            if (open && tab == TAB_SETTINGS && isSettingSelected("app_updates")) {
                actionBtnIdx = 0;
                bindDetailPane();
                updateFocusVisuals();
                launchApkInstaller(state.file);
                return true;
            }
            return false;
        }
        if (state.isTheme) {
            downloadedThemeIds.add(state.itemId);
            boolean viewingThisTheme = open && tab == TAB_THEMES
                    && catalog != null && themeSel >= 0 && themeSel < catalog.themes.size()
                    && state.itemId.equals(catalog.themes.get(themeSel).id);
            if (viewingThisTheme && state.resolvedTheme != null) {
                applyResolvedTheme(state.resolvedTheme, state.file, state.hasWallpaper);
                return true;
            }
            if (open && tab == TAB_THEMES) {
                int idx = findThemeIndex(state.itemId);
                if (idx >= 0) adapter.notifyItemChanged(idx);
            }
            return false;
        } else {
            downloadedAddonIds.add(state.itemId);
            boolean viewingThisAddon = open && tab == TAB_ADDONS
                    && catalog != null && addonSel >= 0 && addonSel < catalog.addons.size()
                    && state.itemId.equals(catalog.addons.get(addonSel).id);
            if (viewingThisAddon) {
                int idx = findAddonIndex(state.itemId);
                if (idx >= 0) adapter.notifyItemChanged(idx);
                actionBtnIdx = 0;
                bindDetailPane();
                updateFocusVisuals();
                launchApkInstaller(state.file);
                return true;
            }
            if (open && tab == TAB_ADDONS) {
                int idx = findAddonIndex(state.itemId);
                if (idx >= 0) adapter.notifyItemChanged(idx);
            }
            return false;
        }
    }

    private int findThemeIndex(String id) {
        if (catalog == null || id == null) return -1;
        for (int i = 0; i < catalog.themes.size(); i++) {
            if (id.equals(catalog.themes.get(i).id)) return i;
        }
        return -1;
    }

    private int findAddonIndex(String id) {
        if (catalog == null || id == null) return -1;
        for (int i = 0; i < catalog.addons.size(); i++) {
            if (id.equals(catalog.addons.get(i).id)) return i;
        }
        return -1;
    }

    @SuppressWarnings("deprecation")
    private void launchApkInstaller(File apkFile) {
        try {
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", apkFile);
            Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            try {
                Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", apkFile);
                Intent fallback = new Intent(Intent.ACTION_VIEW);
                fallback.setDataAndType(uri, "application/vnd.android.package-archive");
                fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(fallback);
            } catch (Exception ex) {
                Toast.makeText(context, "No package installer available", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(context, "Could not launch installer: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void openAddon(String packageName) {
        PackageManager pm = context.getPackageManager();
        Intent launch = pm.getLeanbackLaunchIntentForPackage(packageName);
        if (launch == null) launch = pm.getLaunchIntentForPackage(packageName);
        if (launch == null) {
            launch = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null));
        }
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(launch);
        } catch (Exception e) {
            Toast.makeText(context, "Can't open " + packageName, Toast.LENGTH_SHORT).show();
        }
    }

    private void uninstallAddon(String packageName) {
        try {
            Intent intent = new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(context, "Can't uninstall " + packageName, Toast.LENGTH_SHORT).show();
        }
    }

    private static String moduleIconFor(String id) {
        switch (id) {
            case LauncherAddons.MOD_WEATHER: return "⛅";
            case LauncherAddons.MOD_CAPACITY: return "📊";
            case LauncherAddons.MOD_SLEEP: return "⏱";
            case LauncherAddons.MOD_BRIGHTNESS: return "🌙";
            case LauncherAddons.MOD_QUIET: return "🔇";
            case LauncherAddons.MOD_HEADPHONES: return "🎧";
            case LauncherAddons.MOD_PHOTO_SAVER: return "🖼";
            case LauncherAddons.MOD_CLOCK_SAVER: return "🕒";
            case LauncherAddons.MOD_AMBIENT_GLOW: return "✦";
            case SystemToolsManager.MOD_RAM_CLEANER: return "⚡";
            default: return "★";
        }
    }

    private void loadPreviewImage(String url, String fallbackTitle, int accentColor) {
        if (pendingPreviewTask != null) {
            main.removeCallbacks(pendingPreviewTask);
            pendingPreviewTask = null;
        }
        final int gen = previewGen.incrementAndGet();
        if (url == null || url.isEmpty()) {
            previewImage.setTag(null);
            renderPreviewPlaceholder(fallbackTitle, accentColor);
            return;
        }

        Bitmap mem = previewMemCache.get(url);
        if (mem != null) {
            previewImage.setTag(url);
            renderPreviewBitmap(mem);
            return;
        }

        previewImage.setTag(url);
        renderPreviewPlaceholder("Loading preview...", accentColor);
        final Runnable task = () -> {
            if (!open || previewGen.get() != gen || !url.equals(previewImage.getTag())) return;
            previewIo.execute(() -> {
                Bitmap bmp = loadPreviewFromDiskOrNetwork(url);
                main.post(() -> {
                    if (!open || previewGen.get() != gen || !url.equals(previewImage.getTag())) return;
                    if (bmp != null) {
                        previewMemCache.put(url, bmp);
                        renderPreviewBitmap(bmp);
                    } else {
                        renderPreviewPlaceholder(fallbackTitle + "\nPreview offline", accentColor);
                    }
                });
            });
        };
        pendingPreviewTask = task;
        main.postDelayed(task, PREVIEW_DEBOUNCE_MS);
    }

    private void renderPreviewBitmap(Bitmap bmp) {
        previewFrame.setBackground(null);
        ViewGroup.LayoutParams imgLp = previewImage.getLayoutParams();
        if (imgLp != null) {
            imgLp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            imgLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            previewImage.setLayoutParams(imgLp);
        }
        previewImage.setAdjustViewBounds(true);
        previewImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        previewImage.setMaxWidth(Math.round(440 * density));
        previewImage.setMaxHeight(Math.round(144 * density));
        previewPlaceholder.setVisibility(View.GONE);
        previewImage.setVisibility(View.VISIBLE);
        previewImage.setImageBitmap(bmp);
        previewImage.invalidateOutline();
    }

    private void showPreviewPlaceholder(String text, int accentColor) {
        if (pendingPreviewTask != null) {
            main.removeCallbacks(pendingPreviewTask);
            pendingPreviewTask = null;
        }
        previewGen.incrementAndGet();
        previewImage.setTag(null);
        renderPreviewPlaceholder(text, accentColor);
    }

    private void renderPreviewPlaceholder(String text, int accentColor) {
        previewFrame.setBackground(null);
        ViewGroup.LayoutParams imgLp = previewImage.getLayoutParams();
        if (imgLp != null) {
            imgLp.width = Math.round(288 * density);
            imgLp.height = Math.round(124 * density);
            previewImage.setLayoutParams(imgLp);
        }
        previewImage.setAdjustViewBounds(false);
        previewImage.setScaleType(ImageView.ScaleType.FIT_XY);
        int top = accentColor != 0 ? (0x33000000 | (accentColor & 0x00FFFFFF)) : 0xFF1A1C24;
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] {top, 0xFF111216}
        );
        gd.setCornerRadius(12f * density);
        previewImage.setImageDrawable(gd);
        previewImage.setVisibility(View.VISIBLE);
        previewImage.invalidateOutline();
        previewPlaceholder.setText(text);
        previewPlaceholder.setVisibility(View.VISIBLE);
    }

    private Bitmap loadPreviewFromDiskOrNetwork(String url) {
        File cacheDir = new File(context.getCacheDir(), "store_previews");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File diskFile = new File(cacheDir, sha1Hex(url) + ".img");

        if (diskFile.isFile() && diskFile.length() > 0) {
            Bitmap cached = decodeSampledFile(diskFile, 640);
            if (cached != null) return cached;
            diskFile.delete();
        }

        byte[] bytes = fetchPreviewBytes(url);
        if (bytes == null || bytes.length == 0) {
            String fallbackUrl = StoreCatalog.toJsDelivrFallbackUrl(url);
            if (fallbackUrl != null) {
                bytes = fetchPreviewBytes(fallbackUrl);
            }
        }
        if (bytes != null && bytes.length > 0) {
            Bitmap decoded = decodeSampledBytes(bytes, 640);
            if (decoded != null) {
                try (FileOutputStream out = new FileOutputStream(diskFile)) {
                    out.write(bytes);
                } catch (Exception ignored) {
                }
                return decoded;
            }
        }
        return null;
    }

    private byte[] fetchPreviewBytes(String url) {
        try {
            return StoreCatalog.downloadBytes(
                    url,
                    StoreCatalog.PREVIEW_CONNECT_TIMEOUT_MS,
                    StoreCatalog.PREVIEW_READ_TIMEOUT_MS
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Bitmap decodeSampledFile(File file, int targetW) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), o);
            o.inSampleSize = computeSampleSize(o.outWidth, targetW);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), o);
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap decodeSampledBytes(byte[] bytes, int targetW) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            o.inSampleSize = computeSampleSize(o.outWidth, targetW);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        } catch (Exception e) {
            return null;
        }
    }

    private static int computeSampleSize(int srcW, int targetW) {
        int s = 1;
        while (targetW > 0 && srcW / (s * 2) >= targetW) s *= 2;
        return s;
    }

    private static String sha1Hex(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static String formatBullets(List<String> features) {
        if (features == null || features.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < features.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append("•  ").append(features.get(i));
        }
        return sb.toString();
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        private List<StoreCatalog.ThemeItem> themes = new ArrayList<>();
        private List<StoreCatalog.AddonItem> addons = new ArrayList<>();
        private SettingItem[] settings = new SettingItem[0];
        private int mode = TAB_THEMES;
        private int selected = 0;
        private boolean listFocused = true;

        void setThemes(List<StoreCatalog.ThemeItem> items, int selected) {
            this.mode = TAB_THEMES;
            this.themes = items;
            this.selected = selected;
            notifyDataSetChanged();
        }

        void setAddons(List<StoreCatalog.AddonItem> items, int selected) {
            this.mode = TAB_ADDONS;
            this.addons = items;
            this.selected = selected;
            notifyDataSetChanged();
        }

        void setSettings(SettingItem[] items, int selected) {
            this.mode = TAB_SETTINGS;
            this.settings = items;
            this.selected = selected;
            notifyDataSetChanged();
        }

        void setSelected(int pos) {
            int old = selected;
            selected = pos;
            if (old >= 0 && old < getItemCount()) notifyItemChanged(old);
            if (pos >= 0 && pos < getItemCount()) notifyItemChanged(pos);
        }

        void setListFocused(boolean focused) {
            if (this.listFocused == focused) return;
            this.listFocused = focused;
            if (selected >= 0 && selected < getItemCount()) notifyItemChanged(selected);
        }

        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_store_card, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            boolean rowSel = position == selected;
            h.itemView.setBackgroundResource(rowSel
                    ? (listFocused ? R.drawable.menu_row_selected : R.drawable.chip_bg)
                    : 0);
            final int pos = position;
            h.itemView.setOnClickListener(v -> {
                if (!open || backupBusy) return;
                focusArea = FOCUS_LIST;
                if (pos == currentSel() && tab == TAB_SETTINGS && !isBackupRestoreSelected()) {
                    cycleSetting(pos, 1);
                } else {
                    setCurrentSel(pos);
                }
            });

            if (mode == TAB_THEMES) {
                StoreCatalog.ThemeItem t = themes.get(position);
                boolean active = t.id.equals(LauncherPrefs.getActiveThemeId(context));
                boolean downloaded = isThemeDownloadedCached(t.id);
                StoreDownloadManager.DownloadState dlState = downloadManager.getThemeState(t.id);
                boolean downloading = dlState != null && dlState.isActive();
                boolean paused = dlState != null && dlState.isPaused();
                h.title.setText(t.name);
                h.subtitle.setText(t.columns + " cols • " + t.dockCount + " dock");
                if (downloading || paused) {
                    h.badge.setText(dlState.badgeText());
                    h.badge.setTextColor(paused ? 0xFFFDE68A : 0xFF7DD3FC);
                    setDotColor(h.dot, paused ? 0xFFFBBF24 : 0xFF38BDF8);
                } else if (active) {
                    h.badge.setText("Active");
                    h.badge.setTextColor(0xFFA6F4C5);
                    setDotColor(h.dot, t.accentColor != 0 ? t.accentColor : 0x66FFFFFF);
                } else if (downloaded) {
                    h.badge.setText("Downloaded");
                    h.badge.setTextColor(0xFF93C5FD);
                    setDotColor(h.dot, t.accentColor != 0 ? t.accentColor : 0x66FFFFFF);
                } else {
                    h.badge.setText("Available");
                    h.badge.setTextColor(0xB3FFFFFF);
                    setDotColor(h.dot, t.accentColor != 0 ? t.accentColor : 0x66FFFFFF);
                }
            } else if (mode == TAB_ADDONS) {
                StoreCatalog.AddonItem a = addons.get(position);
                h.title.setText(a.name);
                h.subtitle.setText(a.category);
                if (a.isModule()) {
                    boolean enabled = LauncherPrefs.isModuleEnabled(context, a.id);
                    h.badge.setText(enabled ? "Enabled" : "Module");
                    h.badge.setTextColor(enabled ? 0xFFA6F4C5 : 0xFFFDE68A);
                    setDotColor(h.dot, enabled ? 0xFFA6F4C5 : 0xFFFBBF24);
                } else {
                    boolean installed = findInstalledPackageCached(a) != null;
                    StoreDownloadManager.DownloadState dlState = downloadManager.getAddonState(a.id);
                    boolean downloading = dlState != null && dlState.isActive();
                    boolean paused = dlState != null && dlState.isPaused();
                    boolean hasValidApk = downloadedAddonIds.contains(a.id);
                    if (installed) {
                        h.badge.setText("Installed");
                        h.badge.setTextColor(0xFF93C5FD);
                        setDotColor(h.dot, 0xFF93C5FD);
                    } else if (downloading || paused) {
                        h.badge.setText(dlState.badgeText());
                        h.badge.setTextColor(paused ? 0xFFFDE68A : 0xFF7DD3FC);
                        setDotColor(h.dot, paused ? 0xFFFBBF24 : 0xFF38BDF8);
                    } else if (hasValidApk) {
                        h.badge.setText("Ready");
                        h.badge.setTextColor(0xFFA6F4C5);
                        setDotColor(h.dot, 0xFFA6F4C5);
                    } else {
                        h.badge.setText("APK");
                        h.badge.setTextColor(0xB3FFFFFF);
                        setDotColor(h.dot, 0x55FFFFFF);
                    }
                }
            } else {
                SettingItem s = settings[position];
                h.title.setText(s.title);
                if ("ram_cleaner".equals(s.id)) {
                    h.subtitle.setText("Right/OK to clean RAM or open Storage Cleaner");
                    h.badge.setText(settingValueText(s.id));
                    h.badge.setTextColor(0xFFA6F4C5);
                    setDotColor(h.dot, 0xFF38BDF8);
                } else if ("app_updates".equals(s.id)) {
                    AppUpdateManager.UpdateInfo info = otaInfo != null
                            ? otaInfo : AppUpdateManager.getCachedInfo(context);
                    h.subtitle.setText(info.statusHeadline());
                    h.badge.setText(info.isUpdateAvailable() ? "Update" : settingValueText(s.id));
                    h.badge.setTextColor(info.isUpdateAvailable() ? 0xFFA6F4C5 : 0xFF7DD3FC);
                    setDotColor(h.dot, info.isUpdateAvailable() ? 0xFFA6F4C5 : 0xFF38BDF8);
                } else {
                    h.subtitle.setText(s.isAction ? "Instant restore"
                            : ("weather_location".equals(s.id) ? "Press OK to pick city or Auto IP"
                            : ("remote_cursor".equals(s.id) ? "Press OK to open remapper & cursor"
                            : ("backup_restore".equals(s.id) ? getLastBackupInfoCached()
                            : "D-pad Left/Right or OK"))));
                    h.badge.setText(s.isAction ? "Reset" : settingValueText(s.id));
                    h.badge.setTextColor(s.isAction ? 0xFFFF9B9B
                            : ("backup_restore".equals(s.id) ? 0xFF93C5FD : 0xFF7DD3FC));
                    setDotColor(h.dot, s.isAction ? 0xFFEF4444
                            : ("backup_restore".equals(s.id) ? 0xFF38BDF8 : 0xFF7DD3FC));
                }
            }
        }

        private void setDotColor(View dot, int color) {
            GradientDrawable gd = new GradientDrawable();
            gd.setCornerRadius(4f * context.getResources().getDisplayMetrics().density);
            gd.setColor(color);
            dot.setBackground(gd);
        }

        @Override
        public int getItemCount() {
            if (mode == TAB_THEMES) return themes.size();
            if (mode == TAB_ADDONS) return addons.size();
            return settings.length;
        }

        final class Holder extends RecyclerView.ViewHolder {
            final View dot;
            final TextView title, subtitle, badge;

            Holder(View v) {
                super(v);
                dot = v.findViewById(R.id.storeAccentDot);
                title = v.findViewById(R.id.storeCardTitle);
                subtitle = v.findViewById(R.id.storeCardSubtitle);
                badge = v.findViewById(R.id.storeCardBadge);
                title.setTypeface(Fonts.outfit(context, 400));
                subtitle.setTypeface(Fonts.outfit(context, 300));
                badge.setTypeface(Fonts.outfit(context, 400));
            }
        }
    }
}
