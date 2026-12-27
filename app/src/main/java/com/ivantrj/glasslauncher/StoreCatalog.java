package com.ivantrj.glasslauncher;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Loads the bundled Themes & Add-ons catalog (with optional remote JSON cache/refresh),
 * resolves latest GitHub Release APK assets matching the device ABI, and handles downloads.
 */
final class StoreCatalog {

    private static final String ASSET_FILE = "store_catalog.json";
    private static final String CACHE_FILE = "store_catalog_cache.json";
    private static final String REMOTE_THEMES_CACHE_FILE = "cleanyourtv_themes_cache.json";
    private static final String CLEANYOURTV_THEMES_API = "https://api.github.com/repos/Gathin23/cleanyourtv/contents/themes";
    private static final String CLEANYOURTV_RAW_BASE = "https://raw.githubusercontent.com/Gathin23/cleanyourtv/main/themes/";
    private static final String CLEANYOURTV_RAW_ROOT = "https://raw.githubusercontent.com/Gathin23/cleanyourtv/main/";
    private static final String CLEANYOURTV_JSDELIVR_ROOT = "https://cdn.jsdelivr.net/gh/Gathin23/cleanyourtv@main/";
    private static final long THEMES_CACHE_TTL_MS = 6L * 60L * 60L * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 12_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    static final int PREVIEW_CONNECT_TIMEOUT_MS = 6_000;
    static final int PREVIEW_READ_TIMEOUT_MS = 6_000;

    interface ProgressCallback {
        void onProgress(int percent, long downloadedBytes, long totalBytes);
    }

    static final class Catalog {
        final List<ThemeItem> themes;
        final List<AddonItem> addons;

        Catalog(List<ThemeItem> themes, List<AddonItem> addons) {
            this.themes = themes;
            this.addons = addons;
        }
    }

    static final class ThemeItem {
        final String id;
        final String name;
        final String summary;
        final List<String> features;
        final String previewUrl;
        final String wallpaperUrl;
        final String presetWallpaper;
        final int columns;
        final int dockCount;
        final int dimAlpha;
        final int accentColor;
        final String accentColorHex;
        final String backgroundColorHex; // empty = unchanged
        final Boolean dockRow;           // null = unchanged
        final Boolean dockBand;          // null = unchanged / keep default
        final Integer dockOpacity;       // null = unchanged
        final Boolean dockGlass;         // null = unchanged
        final Integer rowsBelowDock;     // null = unchanged
        final String glassStyle;         // empty = unchanged
        final Boolean showGreeting;      // null = unchanged
        final Boolean topBarIconsOnly;   // null = unchanged
        final Boolean showInputsPill;    // null = unchanged
        final Boolean showWifiPill;      // null = unchanged
        final Boolean dockTitle;         // null = unchanged
        final Boolean alwaysShowNames;   // null = unchanged
        final Integer skyIntensity;      // null = unchanged (0-100)
        final Boolean appGlow;           // null = unchanged
        final String clockLayout;        // empty = unchanged
        final boolean wallpaperDisabled;
        final boolean wallpaperFlagTrue;
        final boolean dynamicRemote;

        ThemeItem(String id, String name, String summary, List<String> features,
                  String previewUrl, String wallpaperUrl, String presetWallpaper,
                  int columns, int dockCount, int dimAlpha, int accentColor, String accentColorHex,
                  Boolean dockBand, String clockLayout, boolean dynamicRemote) {
            this(id, name, summary, features, previewUrl, wallpaperUrl, presetWallpaper,
                    columns, dockCount, dimAlpha, accentColor, accentColorHex,
                    "", null, dockBand, null, null, null, "", null,
                    null, null, null, null, null, null, null,
                    clockLayout, false, false, dynamicRemote);
        }

        ThemeItem(String id, String name, String summary, List<String> features,
                  String previewUrl, String wallpaperUrl, String presetWallpaper,
                  int columns, int dockCount, int dimAlpha, int accentColor, String accentColorHex,
                  String backgroundColorHex, Boolean dockRow, Boolean dockBand, Integer dockOpacity,
                  Boolean dockGlass, Integer rowsBelowDock, String glassStyle,
                  Boolean showGreeting, Boolean topBarIconsOnly,
                  Boolean showInputsPill, Boolean showWifiPill, Boolean dockTitle,
                  Boolean alwaysShowNames, Integer skyIntensity, Boolean appGlow,
                  String clockLayout,
                  boolean wallpaperDisabled, boolean wallpaperFlagTrue, boolean dynamicRemote) {
            this.id = id;
            this.name = name;
            this.summary = summary;
            this.features = features;
            this.previewUrl = previewUrl;
            this.wallpaperUrl = wallpaperUrl;
            this.presetWallpaper = presetWallpaper;
            this.columns = columns;
            this.dockCount = dockCount;
            this.dimAlpha = dimAlpha;
            this.accentColor = accentColor;
            this.accentColorHex = accentColorHex != null ? accentColorHex : "";
            this.backgroundColorHex = backgroundColorHex != null ? backgroundColorHex : "";
            this.dockRow = dockRow;
            this.dockBand = dockBand;
            this.dockOpacity = dockOpacity;
            this.dockGlass = dockGlass;
            this.rowsBelowDock = rowsBelowDock;
            this.glassStyle = glassStyle != null ? glassStyle : "";
            this.showGreeting = showGreeting;
            this.topBarIconsOnly = topBarIconsOnly;
            this.showInputsPill = showInputsPill;
            this.showWifiPill = showWifiPill;
            this.dockTitle = dockTitle;
            this.alwaysShowNames = alwaysShowNames;
            this.skyIntensity = skyIntensity;
            this.appGlow = appGlow;
            this.clockLayout = clockLayout != null ? clockLayout : "";
            this.wallpaperDisabled = wallpaperDisabled;
            this.wallpaperFlagTrue = wallpaperFlagTrue;
            this.dynamicRemote = dynamicRemote;
        }

        boolean isResetDefault() {
            return LauncherPrefs.DEFAULT_THEME_ID.equals(id);
        }
    }

    static File getThemesRoot(Context context) {
        return new File(context.getFilesDir(), "themes");
    }

    static File getThemeDir(Context context, String themeId) {
        return new File(getThemesRoot(context), themeId);
    }

    static File getThemeConfigFile(Context context, String themeId) {
        return new File(getThemeDir(context, themeId), "config.json");
    }

    static File getThemeWallpaperFile(Context context, String themeId) {
        return new File(getThemeDir(context, themeId), "wallpaper.jpg");
    }

    static boolean isThemeDownloaded(Context context, String themeId) {
        if (themeId == null || themeId.isEmpty() || LauncherPrefs.DEFAULT_THEME_ID.equals(themeId)) {
            return false;
        }
        File dir = getThemeDir(context, themeId);
        if (!dir.isDirectory()) return false;
        File[] files = dir.listFiles();
        return files != null && files.length > 0;
    }

    static boolean deleteTheme(Context context, String themeId) {
        if (themeId == null || themeId.isEmpty() || LauncherPrefs.DEFAULT_THEME_ID.equals(themeId)) {
            return false;
        }
        File dir = getThemeDir(context, themeId);
        return deleteRecursive(dir);
    }

    private static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return false;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        return f.delete();
    }

    static final class AddonItem {
        static final String TYPE_APK = "apk";
        static final String TYPE_MODULE = "module";

        final String id;
        final String type; // "module" (built-in on-demand) or "apk" (GitHub download)
        final String name;
        final String category;
        final String packageName;
        final List<String> altPackages;
        final String summary;
        final List<String> features;
        final String previewUrl;
        final String githubRepo;
        final String apkUrl;

        AddonItem(String id, String type, String name, String category, String packageName, List<String> altPackages,
                  String summary, List<String> features, String previewUrl, String githubRepo, String apkUrl) {
            this.id = id;
            this.type = TYPE_MODULE.equalsIgnoreCase(type) ? TYPE_MODULE : TYPE_APK;
            this.name = name;
            this.category = category;
            this.packageName = packageName;
            this.altPackages = altPackages;
            this.summary = summary;
            this.features = features;
            this.previewUrl = previewUrl;
            this.githubRepo = githubRepo;
            this.apkUrl = apkUrl;
        }

        boolean isModule() {
            return TYPE_MODULE.equals(type);
        }
    }

    static String defaultClockForTheme(String themeId) {
        if (themeId == null) return LauncherPrefs.CLOCK_CLASSIC_LEFT;
        switch (themeId.trim().toLowerCase(Locale.US)) {
            case "aurora":
            case "six-columns":
            case "dock-glass":
            case "ambient-glass":
            case "glass-gallery":
                return LauncherPrefs.CLOCK_COMPACT_TOP;
            case "cinematic":
            case "glass":
                return LauncherPrefs.CLOCK_CENTERED_HERO;
            case "retro":
                return LauncherPrefs.CLOCK_BOLD_STACKED;
            case "pure-black":
                return LauncherPrefs.CLOCK_MINIMAL_RIGHT;
            case "default":
            default:
                return LauncherPrefs.CLOCK_CLASSIC_LEFT;
        }
    }

    static Boolean defaultIconOnlyForTheme(String themeId) {
        if (themeId == null) return null;
        switch (themeId.trim().toLowerCase(Locale.US)) {
            case "dock-glass":
            case "ambient-glass":
            case "retro":
            case "cinematic":
            case "glass-gallery":
                return Boolean.TRUE;
            case "default":
            case "aurora":
            case "six-columns":
            case "pure-black":
            case "glass":
                return Boolean.FALSE;
            default:
                return null;
        }
    }

    static Integer defaultSkyIntensityForTheme(String themeId) {
        if (themeId == null) return null;
        switch (themeId.trim().toLowerCase(Locale.US)) {
            case "aurora":
            case "ambient-glass":
                return 35;
            case "retro":
                return 55;
            default:
                return null;
        }
    }

    static Set<String> getDownloadedThemeIds(Context context) {
        Set<String> out = new HashSet<>();
        File root = getThemesRoot(context);
        if (!root.isDirectory()) return out;
        File[] dirs = root.listFiles();
        if (dirs == null) return out;
        for (File dir : dirs) {
            if (!dir.isDirectory()) continue;
            String id = dir.getName();
            if (id.isEmpty() || LauncherPrefs.DEFAULT_THEME_ID.equals(id)) continue;
            File[] files = dir.listFiles();
            if (files != null && files.length > 0) {
                out.add(id);
            }
        }
        return out;
    }

    static Set<String> getInstalledPackages(Context context, List<AddonItem> addons) {
        Set<String> installed = new HashSet<>();
        if (addons == null || addons.isEmpty()) return installed;
        PackageManager pm = context.getPackageManager();
        for (AddonItem addon : addons) {
            if (addon == null || addon.isModule()) continue;
            if (isPackageInstalled(pm, addon.packageName)) {
                installed.add(addon.packageName);
            }
            for (String alt : addon.altPackages) {
                if (isPackageInstalled(pm, alt)) {
                    installed.add(alt);
                }
            }
        }
        return installed;
    }

    static String toJsDelivrFallbackUrl(String url) {
        if (url == null || !url.startsWith(CLEANYOURTV_RAW_ROOT)) return null;
        return CLEANYOURTV_JSDELIVR_ROOT + url.substring(CLEANYOURTV_RAW_ROOT.length());
    }

    static Catalog load(Context context) {
        Catalog bundled = new Catalog(Collections.emptyList(), Collections.emptyList());
        try (InputStream in = context.getAssets().open(ASSET_FILE)) {
            bundled = parseJson(readAllUtf8(in));
        } catch (Exception ignored) {
        }

        File cached = new File(context.getFilesDir(), CACHE_FILE);
        if (cached.isFile()) {
            try (InputStream in = new FileInputStream(cached)) {
                Catalog c = parseJson(readAllUtf8(in));
                if (!c.themes.isEmpty() || !c.addons.isEmpty()) {
                    return mergeCatalogs(bundled, c);
                }
            } catch (Exception ignored) {
            }
        }
        return bundled;
    }

    /**
     * Merges a cached/remote catalog into the bundled catalog while guaranteeing that all
     * bundled themes, all 9 built-in on-demand modules, and all bundled GitHub APK tools
     * remain present even if an older cache file on disk omits them.
     */
    private static Catalog mergeCatalogs(Catalog bundled, Catalog cached) {
        LinkedHashMap<String, ThemeItem> themeMap = new LinkedHashMap<>();
        for (ThemeItem t : bundled.themes) {
            if (t != null && !t.id.isEmpty()) themeMap.put(t.id, t);
        }
        for (ThemeItem t : cached.themes) {
            if (t != null && !t.id.isEmpty() && !themeMap.containsKey(t.id)) {
                themeMap.put(t.id, t);
            }
        }

        LinkedHashMap<String, AddonItem> addonMap = new LinkedHashMap<>();
        for (AddonItem a : bundled.addons) {
            if (a != null && !a.id.isEmpty()) addonMap.put(a.id, a);
        }
        for (AddonItem a : cached.addons) {
            if (a != null && !a.id.isEmpty() && !addonMap.containsKey(a.id)) {
                addonMap.put(a.id, a);
            }
        }
        return new Catalog(new ArrayList<>(themeMap.values()), new ArrayList<>(addonMap.values()));
    }

    /** Optional remote catalog refresh for future OTA catalog updates. */
    static Catalog refreshFromUrl(Context context, String remoteUrl) throws Exception {
        String body = fetchString(remoteUrl, "application/json");
        Catalog parsed = parseJson(body);
        if (parsed.themes.isEmpty() && parsed.addons.isEmpty()) {
            throw new IOException("Empty catalog payload");
        }
        File cached = new File(context.getFilesDir(), CACHE_FILE);
        try (FileOutputStream out = new FileOutputStream(cached)) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        }
        return parsed;
    }

    /**
     * Merges bundled curated themes with the live list of theme directories from CleanYourTV on GitHub.
     * Results are cached on disk for 6 hours. Runs off the main thread.
     */
    static List<ThemeItem> fetchAndMergeCleanYourTvThemes(Context context, List<ThemeItem> baseThemes, boolean forceRefresh) {
        List<String> dirNames = readCachedThemeDirs(context, forceRefresh);
        if (dirNames == null) {
            try {
                String json = fetchString(CLEANYOURTV_THEMES_API, "application/vnd.github+json");
                JSONArray arr = new JSONArray(json);
                dirNames = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject entry = arr.optJSONObject(i);
                    if (entry == null) continue;
                    String type = entry.optString("type", "");
                    String name = entry.optString("name", "").trim();
                    if ("dir".equalsIgnoreCase(type) && !name.isEmpty() && !"default".equalsIgnoreCase(name)) {
                        dirNames.add(name);
                    }
                }
                if (!dirNames.isEmpty()) {
                    writeCachedThemeDirs(context, dirNames);
                }
            } catch (Exception ignored) {
                dirNames = readCachedThemeDirs(context, false);
            }
        }
        if (dirNames == null || dirNames.isEmpty()) {
            return baseThemes;
        }
        return mergeThemes(baseThemes, dirNames);
    }

    static List<ThemeItem> mergeThemesWithCache(Context context, List<ThemeItem> baseThemes) {
        List<String> cached = readCachedThemeDirs(context, false);
        if (cached == null || cached.isEmpty()) return baseThemes;
        return mergeThemes(baseThemes, cached);
    }

    private static List<ThemeItem> mergeThemes(List<ThemeItem> baseThemes, List<String> remoteDirs) {
        java.util.LinkedHashMap<String, ThemeItem> map = new java.util.LinkedHashMap<>();
        for (ThemeItem t : baseThemes) {
            map.put(t.id, t);
        }
        for (String id : remoteDirs) {
            if (map.containsKey(id)) continue;
            String title = formatThemeName(id);
            String base = CLEANYOURTV_RAW_BASE + id + "/";
            List<String> features = Arrays.asList(
                    "Live CleanYourTV community theme",
                    "Full screenshot preview & wallpaper",
                    "Reads config.json on apply when available",
                    "One-tap reset back to Default anytime"
            );
            map.put(id, new ThemeItem(
                    id,
                    title,
                    "CleanYourTV theme synced dynamically from GitHub (" + id + ").",
                    features,
                    base + "screenshot.jpg",
                    base + "wallpaper.jpg",
                    "",
                    LauncherPrefs.DEFAULT_GRID_COLUMNS,
                    LauncherPrefs.DEFAULT_DOCK_SIZE,
                    55,
                    0,
                    "",
                    "",
                    null,
                    null,
                    null,
                    null,
                    null,
                    "",
                    null,
                    defaultIconOnlyForTheme(id),
                    null,
                    null,
                    null,
                    null,
                    defaultSkyIntensityForTheme(id),
                    null,
                    defaultClockForTheme(id),
                    false,
                    false,
                    true
            ));
        }
        return new ArrayList<>(map.values());
    }

    /**
     * Fetches config.json for a CleanYourTV theme, saves it to filesDir/themes/<id>/config.json,
     * and parses all supported CleanYourTV layout, styling, and wallpaper keys.
     */
    static ThemeItem fetchAndSaveThemeConfig(Context context, ThemeItem theme) {
        if (theme == null || theme.isResetDefault()) return theme;
        try {
            String base = CLEANYOURTV_RAW_BASE + theme.id + "/";
            String raw = fetchString(base + "config.json", "application/json");
            File configFile = getThemeConfigFile(context, theme.id);
            File parent = configFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream out = new FileOutputStream(configFile)) {
                out.write(raw.getBytes(StandardCharsets.UTF_8));
            }
            return parseThemeFromConfig(theme, raw);
        } catch (Exception ignored) {
            return loadLocalThemeConfig(context, theme);
        }
    }

    static ThemeItem loadLocalThemeConfig(Context context, ThemeItem theme) {
        if (theme == null || theme.isResetDefault()) return theme;
        File configFile = getThemeConfigFile(context, theme.id);
        if (!configFile.isFile()) return theme;
        try (InputStream in = new FileInputStream(configFile)) {
            return parseThemeFromConfig(theme, readAllUtf8(in));
        } catch (Exception ignored) {
            return theme;
        }
    }

    static ThemeItem parseThemeFromConfig(ThemeItem theme, String raw) {
        try {
            String base = CLEANYOURTV_RAW_BASE + theme.id + "/";
            JSONObject o = new JSONObject(raw);
            boolean hasExplicitDockCount = o.has("dockCount") || o.has("dock_count");
            int cols = o.has("columns") ? o.optInt("columns", theme.columns)
                    : o.optInt("grid_columns", theme.columns);
            int clampedCols = clamp(cols, LauncherPrefs.MIN_GRID_COLUMNS, LauncherPrefs.MAX_GRID_COLUMNS);
            int dockCount = o.has("dockCount") ? o.optInt("dockCount", theme.dockCount)
                    : (o.has("dock_count") ? o.optInt("dock_count", theme.dockCount)
                    : (o.has("columns") ? clampedCols : theme.dockCount));
            int dimAlpha = o.has("dimAlpha") ? o.optInt("dimAlpha", theme.dimAlpha)
                    : o.optInt("dim_alpha", theme.dimAlpha);
            String accentHex = o.has("accentColor") ? o.optString("accentColor", theme.accentColorHex)
                    : o.optString("accent_color", o.optString("accent", theme.accentColorHex));
            accentHex = accentHex != null ? accentHex.trim() : "";

            String bgHex = theme.backgroundColorHex;
            if (o.has("background_color")) bgHex = o.optString("background_color", bgHex);
            else if (o.has("backgroundColor")) bgHex = o.optString("backgroundColor", bgHex);
            else if (o.has("bg_color")) bgHex = o.optString("bg_color", bgHex);
            bgHex = bgHex != null ? bgHex.trim() : "";

            Boolean dockRow = theme.dockRow;
            if (o.has("dock_row")) dockRow = o.optBoolean("dock_row", true);
            else if (o.has("dockRow")) dockRow = o.optBoolean("dockRow", true);

            Boolean dockBand = theme.dockBand;
            if (o.has("dock_band")) dockBand = o.optBoolean("dock_band", true);
            else if (o.has("dockBand")) dockBand = o.optBoolean("dockBand", true);

            Integer dockOpacity = theme.dockOpacity;
            if (o.has("dock_opacity")) dockOpacity = clamp(o.optInt("dock_opacity", 100), 0, 100);
            else if (o.has("dockOpacity")) dockOpacity = clamp(o.optInt("dockOpacity", 100), 0, 100);

            Boolean dockGlass = theme.dockGlass;
            if (o.has("dock_glass")) dockGlass = o.optBoolean("dock_glass", false);
            else if (o.has("dockGlass")) dockGlass = o.optBoolean("dockGlass", false);

            Integer rowsBelowDock = theme.rowsBelowDock;
            if (o.has("rows_below_dock")) rowsBelowDock = o.optInt("rows_below_dock", -1);
            else if (o.has("rowsBelowDock")) rowsBelowDock = o.optInt("rowsBelowDock", -1);

            String glassStyle = theme.glassStyle;
            if (o.has("glass_style")) glassStyle = o.optString("glass_style", glassStyle);
            else if (o.has("glassStyle")) glassStyle = o.optString("glassStyle", glassStyle);
            glassStyle = glassStyle != null ? glassStyle.trim() : "";

            Boolean showGreeting = theme.showGreeting;
            if (o.has("show_greeting")) showGreeting = o.optBoolean("show_greeting", true);
            else if (o.has("showGreeting")) showGreeting = o.optBoolean("showGreeting", true);

            Boolean topBarIconsOnly = theme.topBarIconsOnly;
            if (o.has("icon_only_buttons")) topBarIconsOnly = o.optBoolean("icon_only_buttons", false);
            else if (o.has("iconOnlyButtons")) topBarIconsOnly = o.optBoolean("iconOnlyButtons", false);
            else if (o.has("top_bar_icons_only")) topBarIconsOnly = o.optBoolean("top_bar_icons_only", false);
            else if (o.has("topBarIconsOnly")) topBarIconsOnly = o.optBoolean("topBarIconsOnly", false);
            else if (o.has("icon_only_top_bar")) topBarIconsOnly = o.optBoolean("icon_only_top_bar", false);
            else if (o.has("icon_only_pills")) topBarIconsOnly = o.optBoolean("icon_only_pills", false);
            if (topBarIconsOnly == null) topBarIconsOnly = defaultIconOnlyForTheme(theme.id);

            Boolean showInputsPill = theme.showInputsPill;
            if (o.has("show_inputs_pill")) showInputsPill = o.optBoolean("show_inputs_pill", true);
            else if (o.has("showInputsPill")) showInputsPill = o.optBoolean("showInputsPill", true);

            Boolean showWifiPill = theme.showWifiPill;
            if (o.has("show_wifi_pill")) showWifiPill = o.optBoolean("show_wifi_pill", true);
            else if (o.has("showWifiPill")) showWifiPill = o.optBoolean("showWifiPill", true);

            Boolean dockTitle = theme.dockTitle;
            if (o.has("dock_title")) dockTitle = o.optBoolean("dock_title", true);
            else if (o.has("dockTitle")) dockTitle = o.optBoolean("dockTitle", true);

            Boolean alwaysShowNames = theme.alwaysShowNames;
            if (o.has("always_show_names")) alwaysShowNames = o.optBoolean("always_show_names", false);
            else if (o.has("alwaysShowNames")) alwaysShowNames = o.optBoolean("alwaysShowNames", false);

            Integer skyIntensity = theme.skyIntensity;
            if (o.has("sky_intensity")) skyIntensity = clamp(o.optInt("sky_intensity", 0), 0, 100);
            else if (o.has("skyIntensity")) skyIntensity = clamp(o.optInt("skyIntensity", 0), 0, 100);
            if (skyIntensity == null) skyIntensity = defaultSkyIntensityForTheme(theme.id);

            Boolean appGlow = theme.appGlow;
            if (o.has("app_glow")) appGlow = o.optBoolean("app_glow", true);
            else if (o.has("appGlow")) appGlow = o.optBoolean("appGlow", true);

            String clockLayout = o.has("clock_layout") ? o.optString("clock_layout", theme.clockLayout)
                    : o.optString("clockLayout", theme.clockLayout);
            if (clockLayout == null || clockLayout.trim().isEmpty()) {
                clockLayout = defaultClockForTheme(theme.id);
            }

            String wallpaperUrl = theme.wallpaperUrl;
            String presetWallpaper = theme.presetWallpaper;
            boolean wallpaperDisabled = false;
            boolean wallpaperFlagTrue = false;
            if (o.has("wallpaper")) {
                Object wpObj = o.opt("wallpaper");
                if (wpObj instanceof Boolean) {
                    if ((Boolean) wpObj) {
                        wallpaperFlagTrue = true;
                        if (wallpaperUrl == null || wallpaperUrl.isEmpty()) {
                            wallpaperUrl = base + "wallpaper.jpg";
                        }
                    } else {
                        wallpaperDisabled = true;
                        wallpaperUrl = "";
                        presetWallpaper = LauncherPrefs.WP_DEFAULT_PRESET;
                    }
                } else {
                    String wp = wpObj != null ? String.valueOf(wpObj).trim() : "";
                    if ("false".equalsIgnoreCase(wp) || "none".equalsIgnoreCase(wp)
                            || "black".equalsIgnoreCase(wp) || wp.isEmpty()) {
                        wallpaperDisabled = true;
                        wallpaperUrl = "";
                        presetWallpaper = LauncherPrefs.WP_DEFAULT_PRESET;
                    } else if ("true".equalsIgnoreCase(wp)) {
                        wallpaperFlagTrue = true;
                        if (wallpaperUrl == null || wallpaperUrl.isEmpty()) {
                            wallpaperUrl = base + "wallpaper.jpg";
                        }
                    } else if (wp.startsWith("http://") || wp.startsWith("https://")) {
                        wallpaperUrl = wp;
                    } else {
                        wallpaperUrl = base + wp;
                    }
                }
            }

            if (!hasExplicitDockCount && o.has("columns")) {
                dockCount = clampedCols;
            }

            return new ThemeItem(
                    theme.id,
                    theme.name,
                    theme.summary,
                    theme.features,
                    theme.previewUrl,
                    wallpaperUrl,
                    presetWallpaper,
                    clampedCols,
                    clamp(dockCount, LauncherPrefs.MIN_DOCK_SIZE, LauncherPrefs.MAX_DOCK_SIZE),
                    clamp(dimAlpha, 0, 220),
                    parseColorSafe(accentHex),
                    accentHex,
                    bgHex,
                    dockRow,
                    dockBand,
                    dockOpacity,
                    dockGlass,
                    rowsBelowDock,
                    glassStyle,
                    showGreeting,
                    topBarIconsOnly,
                    showInputsPill,
                    showWifiPill,
                    dockTitle,
                    alwaysShowNames,
                    skyIntensity,
                    appGlow,
                    clockLayout,
                    wallpaperDisabled,
                    wallpaperFlagTrue,
                    false
            );
        } catch (Exception ignored) {
            return theme;
        }
    }

    /**
     * Queries GitHub Contents API for themes/<id>/wallpapers and returns the download URL
     * of the first supported image file (.jpg/.jpeg/.png/.webp), or null if none found.
     */
    static String resolveFirstWallpaperInFolder(String themeId) {
        if (themeId == null || themeId.isEmpty()) return null;
        try {
            String apiUrl = CLEANYOURTV_THEMES_API + "/" + themeId + "/wallpapers";
            String json = fetchString(apiUrl, "application/vnd.github+json");
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject entry = arr.optJSONObject(i);
                if (entry == null) continue;
                String name = entry.optString("name", "").trim();
                String type = entry.optString("type", "");
                if (!"file".equalsIgnoreCase(type) || !Wallpapers.isImageFile(name)) continue;
                String downloadUrl = entry.optString("download_url", "").trim();
                if (!downloadUrl.isEmpty()) return downloadUrl;
                return CLEANYOURTV_RAW_BASE + themeId + "/wallpapers/" + name;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Downloads a theme wallpaper into filesDir/themes/<id>/wallpaper.jpg.
     * Returns true if a wallpaper file was successfully saved, false if disabled or not available.
     */
    static boolean downloadThemeWallpaper(Context context, ThemeItem theme, ProgressCallback cb) {
        if (theme == null || theme.isResetDefault()) return false;
        File dest = getThemeWallpaperFile(context, theme.id);
        if (theme.wallpaperDisabled) {
            if (dest.exists()) dest.delete();
            return false;
        }

        String primaryUrl = (theme.wallpaperUrl != null && !theme.wallpaperUrl.isEmpty())
                ? theme.wallpaperUrl
                : (CLEANYOURTV_RAW_BASE + theme.id + "/wallpaper.jpg");

        // 1. Try direct wallpaper.jpg (or explicit URL from config.json)
        try {
            if (downloadToFile(primaryUrl, dest, cb)) {
                return true;
            }
        } catch (Exception ignored) {
        }

        // 2. Fall back to themes/<id>/wallpapers/ folder via GitHub Contents API
        String folderUrl = resolveFirstWallpaperInFolder(theme.id);
        if (folderUrl != null && !folderUrl.isEmpty()) {
            try {
                if (downloadToFile(folderUrl, dest, cb)) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private static List<String> readCachedThemeDirs(Context context, boolean respectTtl) {
        File f = new File(context.getFilesDir(), REMOTE_THEMES_CACHE_FILE);
        if (!f.isFile()) return null;
        if (respectTtl && System.currentTimeMillis() - f.lastModified() > THEMES_CACHE_TTL_MS) {
            return null;
        }
        try (InputStream in = new FileInputStream(f)) {
            JSONArray arr = new JSONArray(readAllUtf8(in));
            return readStringList(arr);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeCachedThemeDirs(Context context, List<String> dirs) {
        try {
            JSONArray arr = new JSONArray();
            for (String d : dirs) arr.put(d);
            File f = new File(context.getFilesDir(), REMOTE_THEMES_CACHE_FILE);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static String formatThemeName(String id) {
        if (id == null || id.isEmpty()) return id;
        String[] parts = id.replace('_', '-').split("-");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0)));
            if (p.length() > 1) sb.append(p.substring(1).toLowerCase(Locale.US));
        }
        return sb.length() > 0 ? sb.toString() : id;
    }

    private static Catalog parseJson(String raw) throws Exception {
        JSONObject root = new JSONObject(raw);
        List<ThemeItem> themes = new ArrayList<>();
        JSONArray tArr = root.optJSONArray("themes");
        if (tArr != null) {
            for (int i = 0; i < tArr.length(); i++) {
                try {
                    JSONObject o = tArr.optJSONObject(i);
                    if (o == null) continue;
                    String themeId = o.optString("id", "").trim();
                    if (themeId.isEmpty()) continue;
                    String accentHex = o.optString("accentColor", "").trim();
                    String bgHex = o.optString("background_color", o.optString("backgroundColor", "")).trim();
                    Boolean dockRow = null;
                    if (o.has("dock_row")) dockRow = o.optBoolean("dock_row", true);
                    else if (o.has("dockRow")) dockRow = o.optBoolean("dockRow", true);
                    Boolean dockBand = null;
                    if (o.has("dockBand")) dockBand = o.optBoolean("dockBand", true);
                    else if (o.has("dock_band")) dockBand = o.optBoolean("dock_band", true);
                    Boolean dockGlass = null;
                    if (o.has("dock_glass")) dockGlass = o.optBoolean("dock_glass", false);
                    else if (o.has("dockGlass")) dockGlass = o.optBoolean("dockGlass", false);
                    Integer dockOpacity = o.has("dock_opacity")
                            ? Integer.valueOf(clamp(o.optInt("dock_opacity", 100), 0, 100)) : null;
                    Integer rowsBelowDock = o.has("rows_below_dock")
                            ? Integer.valueOf(o.optInt("rows_below_dock", -1)) : null;
                    String glassStyle = o.optString("glass_style", o.optString("glassStyle", "")).trim();
                    Boolean showGreeting = o.has("show_greeting")
                            ? Boolean.valueOf(o.optBoolean("show_greeting", true)) : null;
                    Boolean topBarIconsOnly;
                    if (o.has("icon_only_buttons")) {
                        topBarIconsOnly = o.optBoolean("icon_only_buttons", false);
                    } else if (o.has("top_bar_icons_only")) {
                        topBarIconsOnly = o.optBoolean("top_bar_icons_only", false);
                    } else {
                        topBarIconsOnly = defaultIconOnlyForTheme(themeId);
                    }
                    Boolean showInputsPill = o.has("show_inputs_pill")
                            ? Boolean.valueOf(o.optBoolean("show_inputs_pill", true)) : null;
                    Boolean showWifiPill = o.has("show_wifi_pill")
                            ? Boolean.valueOf(o.optBoolean("show_wifi_pill", true)) : null;
                    Boolean dockTitle = o.has("dock_title")
                            ? Boolean.valueOf(o.optBoolean("dock_title", true)) : null;
                    Boolean alwaysShowNames = o.has("always_show_names")
                            ? Boolean.valueOf(o.optBoolean("always_show_names", false)) : null;
                    Integer skyIntensity;
                    if (o.has("sky_intensity")) {
                        skyIntensity = clamp(o.optInt("sky_intensity", 0), 0, 100);
                    } else {
                        skyIntensity = defaultSkyIntensityForTheme(themeId);
                    }
                    Boolean appGlow = o.has("app_glow")
                            ? Boolean.valueOf(o.optBoolean("app_glow", true)) : null;
                    String clockLayout = o.optString("clockLayout", o.optString("clock_layout", "")).trim();
                    if (clockLayout.isEmpty()) clockLayout = defaultClockForTheme(themeId);
                    themes.add(new ThemeItem(
                            themeId,
                            o.optString("name", themeId),
                            o.optString("summary", ""),
                            readStringList(o.optJSONArray("features")),
                            o.optString("previewUrl", ""),
                            o.optString("wallpaperUrl", ""),
                            o.optString("presetWallpaper", ""),
                            clamp(o.optInt("columns", LauncherPrefs.DEFAULT_GRID_COLUMNS),
                                    LauncherPrefs.MIN_GRID_COLUMNS, LauncherPrefs.MAX_GRID_COLUMNS),
                            clamp(o.optInt("dockCount", LauncherPrefs.DEFAULT_DOCK_SIZE),
                                    LauncherPrefs.MIN_DOCK_SIZE, LauncherPrefs.MAX_DOCK_SIZE),
                            clamp(o.optInt("dimAlpha", LauncherPrefs.DEFAULT_DIM_ALPHA), 0, 220),
                            parseColorSafe(accentHex),
                            accentHex,
                            bgHex,
                            dockRow,
                            dockBand,
                            dockOpacity,
                            dockGlass,
                            rowsBelowDock,
                            glassStyle,
                            showGreeting,
                            topBarIconsOnly,
                            showInputsPill,
                            showWifiPill,
                            dockTitle,
                            alwaysShowNames,
                            skyIntensity,
                            appGlow,
                            clockLayout,
                            false,
                            false,
                            false
                    ));
                } catch (Exception ignored) {
                }
            }
        }

        List<AddonItem> addons = new ArrayList<>();
        JSONArray aArr = root.optJSONArray("addons");
        if (aArr != null) {
            for (int i = 0; i < aArr.length(); i++) {
                try {
                    JSONObject o = aArr.optJSONObject(i);
                    if (o == null) continue;
                    String addonId = o.optString("id", "").trim();
                    if (addonId.isEmpty()) continue;
                    addons.add(new AddonItem(
                            addonId,
                            o.optString("type", AddonItem.TYPE_APK),
                            o.optString("name", addonId),
                            o.optString("category", ""),
                            o.optString("packageName", ""),
                            readStringList(o.optJSONArray("altPackages")),
                            o.optString("summary", ""),
                            readStringList(o.optJSONArray("features")),
                            o.optString("previewUrl", ""),
                            o.optString("githubRepo", ""),
                            o.optString("apkUrl", "")
                    ));
                } catch (Exception ignored) {
                }
            }
        }
        return new Catalog(themes, addons);
    }

    private static List<String> readStringList(JSONArray arr) {
        if (arr == null) return Collections.emptyList();
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    static String findInstalledPackage(Context context, AddonItem addon) {
        if (addon == null) return null;
        PackageManager pm = context.getPackageManager();
        if (isPackageInstalled(pm, addon.packageName)) return addon.packageName;
        for (String alt : addon.altPackages) {
            if (isPackageInstalled(pm, alt)) return alt;
        }
        return null;
    }

    private static boolean isPackageInstalled(PackageManager pm, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /**
     * Resolves the best matching .apk asset URL from GitHub Releases API, falling back
     * to addon.apkUrl if the API fails or rate-limits.
     */
    static String resolveLatestApkUrl(AddonItem addon) {
        if (addon.githubRepo != null && !addon.githubRepo.isEmpty()) {
            try {
                String apiUrl = "https://api.github.com/repos/" + addon.githubRepo + "/releases/latest";
                String json = fetchString(apiUrl, "application/vnd.github+json");
                JSONObject release = new JSONObject(json);
                JSONArray assets = release.optJSONArray("assets");
                String picked = pickBestApkAsset(assets);
                if (picked != null && !picked.isEmpty()) {
                    return picked;
                }
            } catch (Exception ignored) {
            }
        }
        return addon.apkUrl;
    }

    static String pickBestApkAsset(JSONArray assets) {
        if (assets == null || assets.length() == 0) return null;
        List<String> abis = Arrays.asList(Build.SUPPORTED_ABIS);
        String primaryAbi = abis.isEmpty() ? "armeabi-v7a" : abis.get(0);
        boolean supportsArm64 = abis.contains("arm64-v8a");
        boolean supportsArm32 = abis.contains("armeabi-v7a");
        boolean isArmDevice = supportsArm64 || supportsArm32;

        String bestUrl = null;
        int bestScore = Integer.MIN_VALUE;

        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name", "");
            String url = a.optString("browser_download_url", "");
            if (url.isEmpty() || !name.toLowerCase(Locale.US).endsWith(".apk")) continue;

            String lower = name.toLowerCase(Locale.US);
            int score = 0;

            boolean hasArm64 = lower.contains("arm64") || lower.contains("aarch64");
            boolean hasArm32 = lower.contains("armeabi-v7a") || lower.contains("arm32") || lower.contains("armv7");
            boolean hasX86_64 = lower.contains("x86_64") || lower.contains("x64");
            boolean hasX86 = !hasX86_64 && lower.contains("x86");
            boolean hasUniversal = lower.contains("universal");
            boolean hasAnyArchToken = hasArm64 || hasArm32 || hasX86_64 || hasX86 || hasUniversal;

            if (lower.contains("google-play")) score -= 30;
            if (lower.contains("debug")) score -= 40;
            if (lower.contains("geckoincluded")) score += 10;

            if (isArmDevice && (hasX86 || hasX86_64)) {
                score -= 200;
            } else if ("arm64-v8a".equals(primaryAbi) && hasArm64) {
                score += 120;
            } else if ("armeabi-v7a".equals(primaryAbi) && hasArm32) {
                score += 120;
            } else if (supportsArm64 && hasArm64) {
                score += 100;
            } else if (supportsArm32 && hasArm32) {
                score += 95;
            } else if (hasUniversal) {
                score += 85;
            } else if (!hasAnyArchToken) {
                score += 80;
            } else if (abis.contains("x86_64") && hasX86_64) {
                score += 90;
            } else if (abis.contains("x86") && hasX86) {
                score += 90;
            }

            if (score > bestScore) {
                bestScore = score;
                bestUrl = url;
            }
        }
        return bestUrl;
    }

    static boolean downloadToFile(String urlStr, File destFile, ProgressCallback cb) throws IOException {
        if (urlStr == null || urlStr.isEmpty()) return false;
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        HttpURLConnection conn = openWithRedirects(urlStr, null);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            File tmp = new File(parent, destFile.getName() + ".tmp");
            if (tmp.exists()) tmp.delete();

            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                long read = 0;
                int lastPct = -1;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    read += n;
                    if (cb != null) {
                        int pct = total > 0 ? (int) Math.min(100L, (read * 100L) / total) : -1;
                        if (pct != lastPct || total <= 0) {
                            lastPct = pct;
                            cb.onProgress(pct, read, total);
                        }
                    }
                }
                out.flush();
            }
            if (destFile.exists()) destFile.delete();
            if (!tmp.renameTo(destFile)) {
                throw new IOException("Failed to finalize downloaded file");
            }
            return true;
        } finally {
            conn.disconnect();
        }
    }

    static byte[] downloadBytes(String urlStr) throws IOException {
        return downloadBytes(urlStr, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    static byte[] downloadBytes(String urlStr, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlStr, null, connectTimeoutMs, readTimeoutMs);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static String fetchString(String urlStr, String accept) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlStr, accept, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                return readAllUtf8(in);
            }
        } finally {
            conn.disconnect();
        }
    }

    static HttpURLConnection openWithRedirects(String urlStr, String accept) throws IOException {
        return openWithRedirects(urlStr, accept, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, -1L);
    }

    static HttpURLConnection openWithRedirects(String urlStr, String accept, long rangeStart) throws IOException {
        return openWithRedirects(urlStr, accept, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, rangeStart);
    }

    private static HttpURLConnection openWithRedirects(String urlStr, String accept,
                                                       int connectTimeoutMs, int readTimeoutMs) throws IOException {
        return openWithRedirects(urlStr, accept, connectTimeoutMs, readTimeoutMs, -1L);
    }

    private static HttpURLConnection openWithRedirects(String urlStr, String accept,
                                                       int connectTimeoutMs, int readTimeoutMs,
                                                       long rangeStart) throws IOException {
        String current = urlStr;
        for (int hops = 0; hops < 6; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", "GlassDeck/" + BuildConfig.VERSION_NAME);
            if (accept != null) conn.setRequestProperty("Accept", accept);
            if (rangeStart > 0L) conn.setRequestProperty("Range", "bytes=" + rangeStart + "-");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("Redirect without Location");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static String readAllUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static int parseColorSafe(String hex) {
        if (hex == null || hex.isEmpty()) return 0;
        try {
            return Color.parseColor(hex);
        } catch (IllegalArgumentException e) {
            return 0;
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private StoreCatalog() {}
}
