package com.ivantrj.glasslauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persists user customisations in SharedPreferences: hidden apps, dock order,
 * grid order, wallpaper selection, theme overrides, and on-demand add-on states.
 */
final class LauncherPrefs {

    static final int MIN_DOCK_SIZE = 4;
    static final int MAX_DOCK_SIZE = 8;
    static final int DEFAULT_DOCK_SIZE = 5;

    static final int MIN_GRID_COLUMNS = 4;
    static final int MAX_GRID_COLUMNS = 7;
    static final int DEFAULT_GRID_COLUMNS = 4;

    static final int DEFAULT_DIM_ALPHA = 95;
    static final int DEFAULT_ACCENT_COLOR = 0;
    static final String DEFAULT_THEME_ID = "default";
    static final String DEFAULT_BACKGROUND_COLOR = "#000000";
    static final boolean DEFAULT_DOCK_ROW = true;
    static final boolean DEFAULT_DOCK_BAND_VISIBLE = true;
    static final int DEFAULT_DOCK_OPACITY = 100;
    static final boolean DEFAULT_DOCK_GLASS = false;
    static final int DEFAULT_ROWS_BELOW_DOCK = -1;
    static final String GLASS_STYLE_FULL = "full";
    static final String GLASS_STYLE_RIM = "rim";
    static final String DEFAULT_GLASS_STYLE = GLASS_STYLE_FULL;
    static final boolean DEFAULT_SHOW_GREETING = true;
    static final boolean DEFAULT_TOP_BAR_ICONS_ONLY = false;

    static final String TOP_BAR_FULL = "full";
    static final String TOP_BAR_ICON_ONLY = "icon_only";
    static final String TOP_BAR_HIDDEN = "hidden";
    static final String DEFAULT_TOP_BAR_STYLE = TOP_BAR_FULL;

    static final boolean DEFAULT_SHOW_INPUTS_PILL = true;
    static final boolean DEFAULT_SHOW_WIFI_PILL = true;
    static final boolean DEFAULT_DOCK_TITLE = true;
    static final boolean DEFAULT_ALWAYS_SHOW_NAMES = false;
    static final int DEFAULT_SKY_INTENSITY = 0;
    static final boolean DEFAULT_APP_GLOW = true;
    static final boolean DEFAULT_FOLLOW_THEME = true;

    static final String CLOCK_CLASSIC_LEFT = "classic_left";
    static final String CLOCK_COMPACT_TOP = "compact_top";
    static final String CLOCK_CENTERED_HERO = "centered_hero";
    static final String CLOCK_MINIMAL_RIGHT = "minimal_right";
    static final String CLOCK_BOLD_STACKED = "bold_stacked";
    static final String CLOCK_BOTTOM_LEFT = "bottom_left";
    static final String CLOCK_STATS = "clock_stats";
    static final String CLOCK_HIDDEN = "hidden";
    static final String DEFAULT_CLOCK_LAYOUT = CLOCK_CLASSIC_LEFT;

    // Override key identifiers for "Follow Theme" vs "Keep My Overrides"
    static final String OVR_CLOCK_LAYOUT = "clock_layout";
    static final String OVR_TOP_BAR_STYLE = "top_bar_style";
    static final String OVR_SHOW_INPUTS_PILL = "show_inputs_pill";
    static final String OVR_SHOW_WIFI_PILL = "show_wifi_pill";
    static final String OVR_DOCK_TITLE = "dock_title";
    static final String OVR_ALWAYS_SHOW_NAMES = "always_show_names";
    static final String OVR_DOCK_BAND_STYLE = "dock_band_style";
    static final String OVR_GLASS_STYLE = "glass_style";
    static final String OVR_SKY_INTENSITY = "sky_intensity";
    static final String OVR_APP_GLOW = "app_glow";

    static final String PREFS_NAME = "glass_prefs";
    private static final String KEY_HIDDEN_INIT = "hidden_init";
    private static final String KEY_HIDDEN_PKGS = "hidden_pkgs";
    private static final String KEY_DOCK_INIT = "dock_init";
    private static final String KEY_DOCK_ORDER = "dock_order";
    private static final String KEY_DOCK_COUNT = "dock_count";
    private static final String KEY_DOCK_ROW = "theme_dock_row";
    private static final String KEY_DOCK_BAND_VISIBLE = "dock_band_visible";
    private static final String KEY_DOCK_OPACITY = "theme_dock_opacity";
    private static final String KEY_DOCK_GLASS = "theme_dock_glass";
    private static final String KEY_ROWS_BELOW_DOCK = "theme_rows_below_dock";
    private static final String KEY_BACKGROUND_COLOR = "theme_background_color";
    private static final String KEY_GLASS_STYLE = "theme_glass_style";
    private static final String KEY_SHOW_GREETING = "theme_show_greeting";
    private static final String KEY_TOP_BAR_ICONS_ONLY = "theme_top_bar_icons_only";
    private static final String KEY_TOP_BAR_STYLE = "theme_top_bar_style";
    private static final String KEY_SHOW_INPUTS_PILL = "theme_show_inputs_pill";
    private static final String KEY_SHOW_WIFI_PILL = "theme_show_wifi_pill";
    private static final String KEY_DOCK_TITLE = "theme_dock_title";
    private static final String KEY_ALWAYS_SHOW_NAMES = "theme_always_show_names";
    private static final String KEY_SKY_INTENSITY = "theme_sky_intensity";
    private static final String KEY_APP_GLOW = "theme_app_glow";
    private static final String KEY_FOLLOW_THEME = "follow_theme_mode";
    private static final String KEY_MANUAL_OVERRIDES = "manual_override_keys";
    private static final String KEY_GRID_ORDER = "grid_order";
    private static final String KEY_GRID_COLUMNS = "grid_columns";
    private static final String KEY_WP_TYPE = "wp_type";
    private static final String KEY_WP_VALUE = "wp_value";
    private static final String KEY_WP_DIM_ALPHA = "wp_dim_alpha";
    private static final String KEY_ACCENT_COLOR = "theme_accent_color";
    private static final String KEY_THEME_ID = "active_theme_id";
    private static final String KEY_CLOCK_LAYOUT = "clock_layout";

    // Add-on modules state
    private static final String KEY_ENABLED_MODULES = "enabled_modules";
    private static final String KEY_WEATHER_JSON = "addon_weather_json";
    private static final String KEY_WEATHER_CITY = "addon_weather_city";
    private static final String KEY_WEATHER_MANUAL_ENABLED = "weatherManualEnabled";
    private static final String KEY_WEATHER_CITY_NAME = "weatherCityName";
    private static final String KEY_WEATHER_LAT = "addon_weather_lat";
    private static final String KEY_WEATHER_LON = "addon_weather_lon";
    private static final String KEY_WEATHER_UPDATED = "addon_weather_updated_ms";
    private static final String KEY_SLEEP_END_MS = "addon_sleep_end_ms";
    private static final String KEY_BRIGHTNESS_DIM = "addon_brightness_dim_pct";
    private static final String KEY_NIGHT_MODE = "addon_night_mode";
    private static final String KEY_QUIET_CAP_PCT = "addon_quiet_cap_pct";
    private static final String KEY_PHOTO_SAVER_CLOCK = "addon_photo_saver_clock";
    private static final String KEY_CLOCK_SAVER_IDLE = "addon_clock_saver_idle_5m";

    // Phase 3: Remote Button Remapper & Mouse Cursor
    static final String MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE = "DOUBLE_PLAY_PAUSE";
    static final String MOUSE_TRIGGER_DOUBLE_HOME = "DOUBLE_HOME";
    static final boolean DEFAULT_MOUSE_ENABLED = true;
    static final String DEFAULT_MOUSE_TRIGGER = MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE;
    static final int MIN_MOUSE_SPEED = 10;
    static final int MAX_MOUSE_SPEED = 32;
    static final int DEFAULT_MOUSE_SPEED = 18;
    static final boolean DEFAULT_REMAPPER_ENABLED = true;

    static final String ACTION_APP_PREFIX = "APP:";
    static final String ACTION_HOME = "ACTION_HOME";
    static final String ACTION_TOGGLE_MOUSE = "ACTION_TOGGLE_MOUSE";
    static final String ACTION_SETTINGS = "ACTION_SETTINGS";

    static final String PKG_PRIME_PRIMARY = "com.amazon.firebat";
    static final String PKG_PRIME_LEGACY = "com.amazon.avod";
    static final String PKG_NETFLIX = "com.netflix.ninja";
    static final String PKG_AMAZON_MUSIC = "com.amazon.bueller.music";
    static final String PKG_APPSTORE = "com.amazon.venezia";

    static final boolean DEFAULT_HIDE_HOME_FLASH = true;
    static final boolean DEFAULT_LONG_PRESS_MENU_HOME = true;

    static final long INTENTIONAL_LAUNCH_WINDOW_MS = 5000L;

    private static final String KEY_MOUSE_ENABLED = "phase3_mouse_enabled";
    private static final String KEY_MOUSE_TRIGGER = "phase3_mouse_trigger";
    private static final String KEY_MOUSE_SPEED = "phase3_mouse_speed";
    private static final String KEY_REMAPPER_ENABLED = "phase3_remapper_enabled";
    private static final String KEY_HIDE_HOME_FLASH = "phase3_hide_home_flash";
    private static final String KEY_LONG_PRESS_MENU_HOME = "phase3_long_press_menu_home";
    private static final String KEY_KEY_MAPPINGS = "phase3_key_mappings_json";
    private static final String KEY_APP_REDIRECTS = "phase3_app_redirects_json";

    private static volatile String lastIntentionalPkg;
    private static volatile long lastIntentionalAtMs;

    static final String WP_TYPE_BUNDLED = "bundled";
    static final String WP_TYPE_PRESET = "preset";
    static final String WP_TYPE_CUSTOM = "custom";
    static final String WP_DEFAULT_PRESET = "oled_black";

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- override mode

    static boolean isFollowTheme(Context context) {
        return prefs(context).getBoolean(KEY_FOLLOW_THEME, DEFAULT_FOLLOW_THEME);
    }

    static void setFollowTheme(Context context, boolean follow) {
        SharedPreferences.Editor e = prefs(context).edit().putBoolean(KEY_FOLLOW_THEME, follow);
        if (follow) e.remove(KEY_MANUAL_OVERRIDES);
        e.apply();
    }

    static boolean isOverridden(Context context, String overrideKey) {
        if (isFollowTheme(context)) return false;
        Set<String> set = prefs(context).getStringSet(KEY_MANUAL_OVERRIDES, Collections.emptySet());
        return set != null && set.contains(overrideKey);
    }

    static void markOverridden(Context context, String overrideKey) {
        if (overrideKey == null || overrideKey.isEmpty()) return;
        Set<String> existing = prefs(context).getStringSet(KEY_MANUAL_OVERRIDES, Collections.emptySet());
        Set<String> copy = new HashSet<>(existing != null ? existing : Collections.emptySet());
        copy.add(overrideKey);
        prefs(context).edit().putStringSet(KEY_MANUAL_OVERRIDES, copy).apply();
    }

    static void clearManualOverrides(Context context) {
        prefs(context).edit().remove(KEY_MANUAL_OVERRIDES).apply();
    }

    // ---------------------------------------------------------------- hidden apps

    static Set<String> getHiddenPackages(Context context) {
        SharedPreferences p = prefs(context);
        if (!p.getBoolean(KEY_HIDDEN_INIT, false)) {
            Set<String> seed = new HashSet<>(Arrays.asList(
                    context.getResources().getStringArray(R.array.hidden_packages)));
            seed.addAll(AppLoader.readList(context, "hidden.txt"));
            p.edit()
                    .putStringSet(KEY_HIDDEN_PKGS, seed)
                    .putBoolean(KEY_HIDDEN_INIT, true)
                    .apply();
            return new HashSet<>(seed);
        }
        return new HashSet<>(p.getStringSet(KEY_HIDDEN_PKGS, Collections.emptySet()));
    }

    static void setAppHidden(Context context, String pkg, boolean hidden) {
        Set<String> set = getHiddenPackages(context);
        if (hidden) {
            set.add(pkg);
            List<String> dock = getRawList(context, KEY_DOCK_ORDER);
            if (dock.remove(pkg)) {
                saveRawList(context, KEY_DOCK_ORDER, dock);
            }
        } else {
            set.remove(pkg);
        }
        prefs(context).edit()
                .putStringSet(KEY_HIDDEN_PKGS, set)
                .putBoolean(KEY_HIDDEN_INIT, true)
                .apply();
    }

    // ---------------------------------------------------------------- theme & layout

    static int getDockCount(Context context) {
        int val = prefs(context).getInt(KEY_DOCK_COUNT, DEFAULT_DOCK_SIZE);
        return Math.max(MIN_DOCK_SIZE, Math.min(MAX_DOCK_SIZE, val));
    }

    static void setDockCount(Context context, int count) {
        int clamped = Math.max(MIN_DOCK_SIZE, Math.min(MAX_DOCK_SIZE, count));
        prefs(context).edit().putInt(KEY_DOCK_COUNT, clamped).apply();
        List<String> dock = getRawList(context, KEY_DOCK_ORDER);
        if (dock.size() > clamped) {
            saveRawList(context, KEY_DOCK_ORDER, dock.subList(0, clamped));
        }
    }

    static int getGridColumns(Context context) {
        int val = prefs(context).getInt(KEY_GRID_COLUMNS, DEFAULT_GRID_COLUMNS);
        return Math.max(MIN_GRID_COLUMNS, Math.min(MAX_GRID_COLUMNS, val));
    }

    static void setGridColumns(Context context, int cols) {
        int clamped = Math.max(MIN_GRID_COLUMNS, Math.min(MAX_GRID_COLUMNS, cols));
        prefs(context).edit().putInt(KEY_GRID_COLUMNS, clamped).apply();
    }

    static int getWallpaperDimAlpha(Context context) {
        int val = prefs(context).getInt(KEY_WP_DIM_ALPHA, DEFAULT_DIM_ALPHA);
        return Math.max(0, Math.min(220, val));
    }

    static void setWallpaperDimAlpha(Context context, int alpha) {
        int clamped = Math.max(0, Math.min(220, alpha));
        prefs(context).edit().putInt(KEY_WP_DIM_ALPHA, clamped).apply();
    }

    static int getAccentColor(Context context) {
        return prefs(context).getInt(KEY_ACCENT_COLOR, DEFAULT_ACCENT_COLOR);
    }

    static void setAccentColor(Context context, int color) {
        prefs(context).edit().putInt(KEY_ACCENT_COLOR, color).apply();
    }

    static String getActiveThemeId(Context context) {
        return prefs(context).getString(KEY_THEME_ID, DEFAULT_THEME_ID);
    }

    static void setActiveThemeId(Context context, String themeId) {
        prefs(context).edit()
                .putString(KEY_THEME_ID, themeId != null && !themeId.isEmpty() ? themeId : DEFAULT_THEME_ID)
                .apply();
    }

    static String getBackgroundColorHex(Context context) {
        String val = prefs(context).getString(KEY_BACKGROUND_COLOR, DEFAULT_BACKGROUND_COLOR);
        return (val != null && !val.trim().isEmpty()) ? val.trim() : DEFAULT_BACKGROUND_COLOR;
    }

    static void setBackgroundColorHex(Context context, String hex) {
        String clean = (hex != null && !hex.trim().isEmpty()) ? hex.trim() : DEFAULT_BACKGROUND_COLOR;
        prefs(context).edit().putString(KEY_BACKGROUND_COLOR, clean).apply();
    }

    static boolean isDockRowEnabled(Context context) {
        return prefs(context).getBoolean(KEY_DOCK_ROW, DEFAULT_DOCK_ROW);
    }

    static void setDockRowEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_DOCK_ROW, enabled).apply();
    }

    static boolean isDockBandVisible(Context context) {
        return prefs(context).getBoolean(KEY_DOCK_BAND_VISIBLE, DEFAULT_DOCK_BAND_VISIBLE);
    }

    static void setDockBandVisible(Context context, boolean visible) {
        prefs(context).edit().putBoolean(KEY_DOCK_BAND_VISIBLE, visible).apply();
    }

    static int getDockOpacity(Context context) {
        int val = prefs(context).getInt(KEY_DOCK_OPACITY, DEFAULT_DOCK_OPACITY);
        return Math.max(0, Math.min(100, val));
    }

    static void setDockOpacity(Context context, int opacity) {
        int clamped = Math.max(0, Math.min(100, opacity));
        prefs(context).edit().putInt(KEY_DOCK_OPACITY, clamped).apply();
    }

    static boolean isDockGlass(Context context) {
        return prefs(context).getBoolean(KEY_DOCK_GLASS, DEFAULT_DOCK_GLASS);
    }

    static void setDockGlass(Context context, boolean glass) {
        prefs(context).edit().putBoolean(KEY_DOCK_GLASS, glass).apply();
    }

    static int getRowsBelowDock(Context context) {
        int val = prefs(context).getInt(KEY_ROWS_BELOW_DOCK, DEFAULT_ROWS_BELOW_DOCK);
        return val < 0 ? -1 : val;
    }

    static void setRowsBelowDock(Context context, int rows) {
        prefs(context).edit().putInt(KEY_ROWS_BELOW_DOCK, rows < 0 ? -1 : rows).apply();
    }

    static String getGlassStyle(Context context) {
        String val = prefs(context).getString(KEY_GLASS_STYLE, DEFAULT_GLASS_STYLE);
        return GLASS_STYLE_RIM.equalsIgnoreCase(val) ? GLASS_STYLE_RIM : GLASS_STYLE_FULL;
    }

    static void setGlassStyle(Context context, String style) {
        String clean = (style != null && GLASS_STYLE_RIM.equalsIgnoreCase(style.trim()))
                ? GLASS_STYLE_RIM : GLASS_STYLE_FULL;
        prefs(context).edit().putString(KEY_GLASS_STYLE, clean).apply();
    }

    static boolean isShowGreeting(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_GREETING, DEFAULT_SHOW_GREETING);
    }

    static void setShowGreeting(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_GREETING, show).apply();
    }

    static boolean isTopBarIconsOnly(Context context) {
        String style = getTopBarStyle(context);
        return TOP_BAR_ICON_ONLY.equals(style);
    }

    static void setTopBarIconsOnly(Context context, boolean iconsOnly) {
        prefs(context).edit()
                .putBoolean(KEY_TOP_BAR_ICONS_ONLY, iconsOnly)
                .putString(KEY_TOP_BAR_STYLE, iconsOnly ? TOP_BAR_ICON_ONLY : TOP_BAR_FULL)
                .apply();
    }

    static String getTopBarStyle(Context context) {
        SharedPreferences p = prefs(context);
        if (p.contains(KEY_TOP_BAR_STYLE)) {
            String val = p.getString(KEY_TOP_BAR_STYLE, DEFAULT_TOP_BAR_STYLE);
            if (TOP_BAR_ICON_ONLY.equals(val) || TOP_BAR_HIDDEN.equals(val)) return val;
            return TOP_BAR_FULL;
        }
        return p.getBoolean(KEY_TOP_BAR_ICONS_ONLY, DEFAULT_TOP_BAR_ICONS_ONLY)
                ? TOP_BAR_ICON_ONLY : TOP_BAR_FULL;
    }

    static void setTopBarStyle(Context context, String style) {
        String clean = TOP_BAR_ICON_ONLY.equals(style) ? TOP_BAR_ICON_ONLY
                : TOP_BAR_HIDDEN.equals(style) ? TOP_BAR_HIDDEN : TOP_BAR_FULL;
        prefs(context).edit()
                .putString(KEY_TOP_BAR_STYLE, clean)
                .putBoolean(KEY_TOP_BAR_ICONS_ONLY, TOP_BAR_ICON_ONLY.equals(clean))
                .apply();
    }

    static boolean isShowInputsPill(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_INPUTS_PILL, DEFAULT_SHOW_INPUTS_PILL);
    }

    static void setShowInputsPill(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_INPUTS_PILL, show).apply();
    }

    static boolean isShowWifiPill(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_WIFI_PILL, DEFAULT_SHOW_WIFI_PILL);
    }

    static void setShowWifiPill(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_WIFI_PILL, show).apply();
    }

    static boolean isDockTitleEnabled(Context context) {
        return prefs(context).getBoolean(KEY_DOCK_TITLE, DEFAULT_DOCK_TITLE);
    }

    static void setDockTitleEnabled(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_DOCK_TITLE, show).apply();
    }

    static boolean isAlwaysShowNames(Context context) {
        return prefs(context).getBoolean(KEY_ALWAYS_SHOW_NAMES, DEFAULT_ALWAYS_SHOW_NAMES);
    }

    static void setAlwaysShowNames(Context context, boolean always) {
        prefs(context).edit().putBoolean(KEY_ALWAYS_SHOW_NAMES, always).apply();
    }

    static int getSkyIntensity(Context context) {
        int val = prefs(context).getInt(KEY_SKY_INTENSITY, DEFAULT_SKY_INTENSITY);
        return Math.max(0, Math.min(100, val));
    }

    static void setSkyIntensity(Context context, int intensity) {
        int clamped = Math.max(0, Math.min(100, intensity));
        prefs(context).edit().putInt(KEY_SKY_INTENSITY, clamped).apply();
    }

    static boolean isAppGlowEnabled(Context context) {
        return prefs(context).getBoolean(KEY_APP_GLOW, DEFAULT_APP_GLOW);
    }

    static void setAppGlowEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_APP_GLOW, enabled).apply();
    }

    static String getClockLayout(Context context) {
        String val = prefs(context).getString(KEY_CLOCK_LAYOUT, DEFAULT_CLOCK_LAYOUT);
        return normalizeClockLayout(val);
    }

    static void setClockLayout(Context context, String layout) {
        prefs(context).edit().putString(KEY_CLOCK_LAYOUT, normalizeClockLayout(layout)).apply();
    }

    static String normalizeClockLayout(String layout) {
        if (layout == null) return DEFAULT_CLOCK_LAYOUT;
        switch (layout.trim().toLowerCase()) {
            case CLOCK_COMPACT_TOP:
            case "compact":
            case "top-bar":
            case "top_bar":
                return CLOCK_COMPACT_TOP;
            case CLOCK_CENTERED_HERO:
            case "centered":
            case "center":
            case "hero":
                return CLOCK_CENTERED_HERO;
            case CLOCK_MINIMAL_RIGHT:
            case "minimal":
            case "right":
                return CLOCK_MINIMAL_RIGHT;
            case CLOCK_BOLD_STACKED:
            case "stacked":
            case "bold-stacked":
            case "vertical":
                return CLOCK_BOLD_STACKED;
            case CLOCK_BOTTOM_LEFT:
            case "bottom-left":
            case "bottom":
                return CLOCK_BOTTOM_LEFT;
            case CLOCK_STATS:
            case "stats":
            case "system_stats":
            case "clock-stats":
                return CLOCK_STATS;
            case CLOCK_HIDDEN:
            case "none":
            case "off":
                return CLOCK_HIDDEN;
            default:
                return CLOCK_CLASSIC_LEFT;
        }
    }

    static String clockLayoutDisplayName(String layout) {
        switch (normalizeClockLayout(layout)) {
            case CLOCK_COMPACT_TOP: return "Compact Top Bar";
            case CLOCK_CENTERED_HERO: return "Centered Hero";
            case CLOCK_MINIMAL_RIGHT: return "Minimal Right";
            case CLOCK_BOLD_STACKED: return "Bold Stacked";
            case CLOCK_BOTTOM_LEFT: return "Bottom-Left Corner";
            case CLOCK_STATS: return "Clock + System Stats";
            case CLOCK_HIDDEN: return "Hidden";
            default: return "Classic Left";
        }
    }

    static void resetThemeToDefault(Context context) {
        prefs(context).edit()
                .putString(KEY_THEME_ID, DEFAULT_THEME_ID)
                .putInt(KEY_GRID_COLUMNS, DEFAULT_GRID_COLUMNS)
                .putInt(KEY_DOCK_COUNT, DEFAULT_DOCK_SIZE)
                .putString(KEY_BACKGROUND_COLOR, DEFAULT_BACKGROUND_COLOR)
                .putBoolean(KEY_DOCK_ROW, DEFAULT_DOCK_ROW)
                .putBoolean(KEY_DOCK_BAND_VISIBLE, DEFAULT_DOCK_BAND_VISIBLE)
                .putInt(KEY_DOCK_OPACITY, DEFAULT_DOCK_OPACITY)
                .putBoolean(KEY_DOCK_GLASS, DEFAULT_DOCK_GLASS)
                .putInt(KEY_ROWS_BELOW_DOCK, DEFAULT_ROWS_BELOW_DOCK)
                .putString(KEY_GLASS_STYLE, DEFAULT_GLASS_STYLE)
                .putBoolean(KEY_SHOW_GREETING, DEFAULT_SHOW_GREETING)
                .putBoolean(KEY_TOP_BAR_ICONS_ONLY, DEFAULT_TOP_BAR_ICONS_ONLY)
                .putString(KEY_TOP_BAR_STYLE, DEFAULT_TOP_BAR_STYLE)
                .putBoolean(KEY_SHOW_INPUTS_PILL, DEFAULT_SHOW_INPUTS_PILL)
                .putBoolean(KEY_SHOW_WIFI_PILL, DEFAULT_SHOW_WIFI_PILL)
                .putBoolean(KEY_DOCK_TITLE, DEFAULT_DOCK_TITLE)
                .putBoolean(KEY_ALWAYS_SHOW_NAMES, DEFAULT_ALWAYS_SHOW_NAMES)
                .putInt(KEY_SKY_INTENSITY, DEFAULT_SKY_INTENSITY)
                .putBoolean(KEY_APP_GLOW, DEFAULT_APP_GLOW)
                .putBoolean(KEY_FOLLOW_THEME, DEFAULT_FOLLOW_THEME)
                .remove(KEY_MANUAL_OVERRIDES)
                .putString(KEY_CLOCK_LAYOUT, DEFAULT_CLOCK_LAYOUT)
                .putInt(KEY_WP_DIM_ALPHA, DEFAULT_DIM_ALPHA)
                .putInt(KEY_ACCENT_COLOR, DEFAULT_ACCENT_COLOR)
                .putString(KEY_WP_TYPE, WP_TYPE_PRESET)
                .putString(KEY_WP_VALUE, WP_DEFAULT_PRESET)
                .apply();
    }

    // ---------------------------------------------------------------- on-demand modules

    static boolean isModuleEnabled(Context context, String moduleId) {
        if (moduleId == null || moduleId.isEmpty()) return false;
        Set<String> set = prefs(context).getStringSet(KEY_ENABLED_MODULES, Collections.emptySet());
        return set != null && set.contains(moduleId);
    }

    static Set<String> getEnabledModules(Context context) {
        Set<String> set = prefs(context).getStringSet(KEY_ENABLED_MODULES, Collections.emptySet());
        return new HashSet<>(set != null ? set : Collections.emptySet());
    }

    static void setModuleEnabled(Context context, String moduleId, boolean enabled) {
        if (moduleId == null || moduleId.isEmpty()) return;
        Set<String> set = getEnabledModules(context);
        if (enabled) set.add(moduleId);
        else set.remove(moduleId);
        prefs(context).edit().putStringSet(KEY_ENABLED_MODULES, set).apply();
    }

    static String getWeatherJson(Context context) {
        return prefs(context).getString(KEY_WEATHER_JSON, "");
    }

    static String getWeatherCity(Context context) {
        return prefs(context).getString(KEY_WEATHER_CITY, "");
    }

    static boolean isWeatherManualEnabled(Context context) {
        return prefs(context).getBoolean(KEY_WEATHER_MANUAL_ENABLED, false);
    }

    static String getWeatherCityName(Context context) {
        return prefs(context).getString(KEY_WEATHER_CITY_NAME, "");
    }

    static void setWeatherManualLocation(Context context, String cityName, double lat, double lon) {
        String cleanName = cityName != null ? cityName.trim() : "";
        prefs(context).edit()
                .putBoolean(KEY_WEATHER_MANUAL_ENABLED, true)
                .putString(KEY_WEATHER_CITY_NAME, cleanName)
                .putString(KEY_WEATHER_CITY, cleanName)
                .putFloat(KEY_WEATHER_LAT, (float) lat)
                .putFloat(KEY_WEATHER_LON, (float) lon)
                .putString(KEY_WEATHER_JSON, "")
                .putLong(KEY_WEATHER_UPDATED, 0L)
                .apply();
    }

    static void clearWeatherManualLocation(Context context) {
        prefs(context).edit()
                .putBoolean(KEY_WEATHER_MANUAL_ENABLED, false)
                .putString(KEY_WEATHER_CITY_NAME, "")
                .putString(KEY_WEATHER_CITY, "")
                .putFloat(KEY_WEATHER_LAT, Float.NaN)
                .putFloat(KEY_WEATHER_LON, Float.NaN)
                .putString(KEY_WEATHER_JSON, "")
                .putLong(KEY_WEATHER_UPDATED, 0L)
                .apply();
    }

    static void clearWeatherCache(Context context) {
        SharedPreferences.Editor e = prefs(context).edit()
                .putString(KEY_WEATHER_JSON, "")
                .putLong(KEY_WEATHER_UPDATED, 0L);
        if (!isWeatherManualEnabled(context)) {
            e.putString(KEY_WEATHER_CITY, "")
                    .putFloat(KEY_WEATHER_LAT, Float.NaN)
                    .putFloat(KEY_WEATHER_LON, Float.NaN);
        }
        e.apply();
    }

    static float getWeatherLat(Context context) {
        return prefs(context).getFloat(KEY_WEATHER_LAT, Float.NaN);
    }

    static float getWeatherLon(Context context) {
        return prefs(context).getFloat(KEY_WEATHER_LON, Float.NaN);
    }

    static long getWeatherUpdatedMs(Context context) {
        return prefs(context).getLong(KEY_WEATHER_UPDATED, 0L);
    }

    static void saveWeatherCache(Context context, String city, double lat, double lon, String json, long timestampMs) {
        prefs(context).edit()
                .putString(KEY_WEATHER_CITY, city != null ? city : "")
                .putFloat(KEY_WEATHER_LAT, (float) lat)
                .putFloat(KEY_WEATHER_LON, (float) lon)
                .putString(KEY_WEATHER_JSON, json != null ? json : "")
                .putLong(KEY_WEATHER_UPDATED, timestampMs)
                .apply();
    }

    static long getSleepEndMs(Context context) {
        return prefs(context).getLong(KEY_SLEEP_END_MS, 0L);
    }

    static void setSleepEndMs(Context context, long endMs) {
        prefs(context).edit().putLong(KEY_SLEEP_END_MS, Math.max(0L, endMs)).apply();
    }

    static int getBrightnessDimPct(Context context) {
        return Math.max(0, Math.min(70, prefs(context).getInt(KEY_BRIGHTNESS_DIM, 0)));
    }

    static void setBrightnessDimPct(Context context, int pct) {
        prefs(context).edit().putInt(KEY_BRIGHTNESS_DIM, Math.max(0, Math.min(70, pct))).apply();
    }

    static boolean isNightMode(Context context) {
        return prefs(context).getBoolean(KEY_NIGHT_MODE, false);
    }

    static void setNightMode(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_NIGHT_MODE, on).apply();
    }

    static int getQuietCapPct(Context context) {
        int val = prefs(context).getInt(KEY_QUIET_CAP_PCT, 0);
        return val <= 0 ? 0 : Math.max(10, Math.min(100, val));
    }

    static void setQuietCapPct(Context context, int pct) {
        prefs(context).edit().putInt(KEY_QUIET_CAP_PCT, pct <= 0 ? 0 : Math.max(10, Math.min(100, pct))).apply();
    }

    static boolean isPhotoSaverClock(Context context) {
        return prefs(context).getBoolean(KEY_PHOTO_SAVER_CLOCK, true);
    }

    static void setPhotoSaverClock(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_PHOTO_SAVER_CLOCK, show).apply();
    }

    static boolean isClockSaverIdleEnabled(Context context) {
        return prefs(context).getBoolean(KEY_CLOCK_SAVER_IDLE, false);
    }

    static void setClockSaverIdleEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_CLOCK_SAVER_IDLE, enabled).apply();
    }

    // ---------------------------------------------------------------- dock & grid order

    static List<String> getDockOrder(Context context, Collection<String> availablePackages) {
        SharedPreferences p = prefs(context);
        int limit = getDockCount(context);
        if (!p.getBoolean(KEY_DOCK_INIT, false)) {
            List<String> seed = AppLoader.readList(context, "dock.txt");
            if (seed.isEmpty()) {
                seed = Arrays.asList(context.getResources().getStringArray(R.array.dock_packages));
            }
            List<String> initial = new ArrayList<>();
            for (String pkg : seed) {
                if (availablePackages.contains(pkg) && !initial.contains(pkg)) {
                    initial.add(pkg);
                    if (initial.size() >= limit) break;
                }
            }
            if (!availablePackages.isEmpty()) {
                p.edit()
                        .putString(KEY_DOCK_ORDER, TextUtils.join("\n", initial))
                        .putBoolean(KEY_DOCK_INIT, true)
                        .apply();
            }
            return initial;
        }
        List<String> saved = getRawList(context, KEY_DOCK_ORDER);
        if (saved.size() > limit) {
            return new ArrayList<>(saved.subList(0, limit));
        }
        return saved;
    }

    static List<String> getSavedDockOrder(Context context) {
        return getRawList(context, KEY_DOCK_ORDER);
    }

    static void saveDockOrder(Context context, List<String> order) {
        int limit = getDockCount(context);
        List<String> clean = new ArrayList<>(new LinkedHashSet<>(order));
        if (clean.size() > limit) {
            clean = clean.subList(0, limit);
        }
        prefs(context).edit()
                .putString(KEY_DOCK_ORDER, TextUtils.join("\n", clean))
                .putBoolean(KEY_DOCK_INIT, true)
                .apply();
    }

    static Boolean toggleDockPin(Context context, String pkg) {
        int limit = getDockCount(context);
        List<String> dock = getRawList(context, KEY_DOCK_ORDER);
        if (dock.contains(pkg)) {
            dock.remove(pkg);
            saveDockOrder(context, dock);
            return Boolean.FALSE;
        }
        if (dock.size() >= limit) {
            return null;
        }
        dock.add(pkg);
        saveDockOrder(context, dock);
        Set<String> hidden = getHiddenPackages(context);
        if (hidden.remove(pkg)) {
            prefs(context).edit()
                    .putStringSet(KEY_HIDDEN_PKGS, hidden)
                    .putBoolean(KEY_HIDDEN_INIT, true)
                    .apply();
        }
        return Boolean.TRUE;
    }

    static List<String> getGridOrder(Context context) {
        return getRawList(context, KEY_GRID_ORDER);
    }

    static void saveGridOrder(Context context, List<String> order) {
        saveRawList(context, KEY_GRID_ORDER, new ArrayList<>(new LinkedHashSet<>(order)));
    }

    static void syncExternalConfigFiles(Context context) {
        SharedPreferences.Editor e = prefs(context).edit();
        File hiddenFile = new File(context.getFilesDir(), "hidden.txt");
        if (hiddenFile.isFile()) {
            Set<String> set = new HashSet<>(Arrays.asList(
                    context.getResources().getStringArray(R.array.hidden_packages)));
            set.addAll(AppLoader.readList(context, "hidden.txt"));
            e.putStringSet(KEY_HIDDEN_PKGS, set).putBoolean(KEY_HIDDEN_INIT, true);
        }
        File dockFile = new File(context.getFilesDir(), "dock.txt");
        if (dockFile.isFile()) {
            int limit = getDockCount(context);
            List<String> dock = AppLoader.readList(context, "dock.txt");
            if (dock.size() > limit) dock = dock.subList(0, limit);
            e.putString(KEY_DOCK_ORDER, TextUtils.join("\n", dock)).putBoolean(KEY_DOCK_INIT, true);
        }
        e.apply();
    }

    static String getWallpaperType(Context context) {
        return prefs(context).getString(KEY_WP_TYPE, WP_TYPE_PRESET);
    }

    static String getWallpaperValue(Context context) {
        return prefs(context).getString(KEY_WP_VALUE, WP_DEFAULT_PRESET);
    }

    static void saveWallpaper(Context context, String type, String value) {
        prefs(context).edit()
                .putString(KEY_WP_TYPE, type)
                .putString(KEY_WP_VALUE, value)
                .apply();
    }

    private static List<String> getRawList(Context context, String key) {
        String raw = prefs(context).getString(key, "");
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !out.contains(trimmed)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static void saveRawList(Context context, String key, List<String> list) {
        prefs(context).edit().putString(key, TextUtils.join("\n", list)).apply();
    }

    // ---------------------------------------------------------------- phase 3: mouse cursor & remapper

    static boolean isMouseEnabled(Context context) {
        return prefs(context).getBoolean(KEY_MOUSE_ENABLED, DEFAULT_MOUSE_ENABLED);
    }

    static void setMouseEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_MOUSE_ENABLED, enabled).apply();
    }

    static String getMouseTrigger(Context context) {
        String val = prefs(context).getString(KEY_MOUSE_TRIGGER, DEFAULT_MOUSE_TRIGGER);
        return MOUSE_TRIGGER_DOUBLE_HOME.equals(val)
                ? MOUSE_TRIGGER_DOUBLE_HOME : MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE;
    }

    static void setMouseTrigger(Context context, String trigger) {
        String clean = MOUSE_TRIGGER_DOUBLE_HOME.equals(trigger)
                ? MOUSE_TRIGGER_DOUBLE_HOME : MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE;
        prefs(context).edit().putString(KEY_MOUSE_TRIGGER, clean).apply();
    }

    static int getMouseSpeed(Context context) {
        int val = prefs(context).getInt(KEY_MOUSE_SPEED, DEFAULT_MOUSE_SPEED);
        return Math.max(MIN_MOUSE_SPEED, Math.min(MAX_MOUSE_SPEED, val));
    }

    static void setMouseSpeed(Context context, int speed) {
        int clamped = Math.max(MIN_MOUSE_SPEED, Math.min(MAX_MOUSE_SPEED, speed));
        prefs(context).edit().putInt(KEY_MOUSE_SPEED, clamped).apply();
    }

    static boolean isRemapperEnabled(Context context) {
        return prefs(context).getBoolean(KEY_REMAPPER_ENABLED, DEFAULT_REMAPPER_ENABLED);
    }

    static void setRemapperEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_REMAPPER_ENABLED, enabled).apply();
    }

    static boolean isHideHomeFlashEnabled(Context context) {
        return prefs(context).getBoolean(KEY_HIDE_HOME_FLASH, DEFAULT_HIDE_HOME_FLASH);
    }

    static void setHideHomeFlashEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_HIDE_HOME_FLASH, enabled).apply();
    }

    static boolean isLongPressMenuHomeEnabled(Context context) {
        return prefs(context).getBoolean(KEY_LONG_PRESS_MENU_HOME, DEFAULT_LONG_PRESS_MENU_HOME);
    }

    static void setLongPressMenuHomeEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_LONG_PRESS_MENU_HOME, enabled).apply();
    }

    static Map<Integer, String> getKeyMappings(Context context) {
        Map<Integer, String> out = new LinkedHashMap<>();
        String raw = prefs(context).getString(KEY_KEY_MAPPINGS, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONObject obj = new JSONObject(raw);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = obj.optString(k, "");
                if (!v.isEmpty()) {
                    try {
                        out.put(Integer.parseInt(k), v);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static void setKeyMapping(Context context, int keyCode, String action) {
        Map<Integer, String> map = getKeyMappings(context);
        if (action == null || action.isEmpty()) {
            map.remove(keyCode);
        } else {
            map.put(keyCode, action);
        }
        saveKeyMappings(context, map);
    }

    static void removeKeyMapping(Context context, int keyCode) {
        Map<Integer, String> map = getKeyMappings(context);
        if (map.remove(keyCode) != null) {
            saveKeyMappings(context, map);
        }
    }

    private static void saveKeyMappings(Context context, Map<Integer, String> map) {
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<Integer, String> e : map.entrySet()) {
                obj.put(String.valueOf(e.getKey()), e.getValue());
            }
        } catch (Exception ignored) {
        }
        prefs(context).edit().putString(KEY_KEY_MAPPINGS, obj.toString()).apply();
    }

    static Map<String, String> getAppButtonRedirects(Context context) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = prefs(context).getString(KEY_APP_REDIRECTS, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONObject obj = new JSONObject(raw);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = obj.optString(k, "");
                if (!k.isEmpty() && !v.isEmpty()) {
                    out.put(k, v);
                }
            }
        } catch (Exception ignored) {
        }
        // Migrate legacy Prime Video key (com.amazon.avod) -> com.amazon.firebat
        if (out.containsKey(PKG_PRIME_LEGACY)) {
            String legacyAction = out.remove(PKG_PRIME_LEGACY);
            if (!out.containsKey(PKG_PRIME_PRIMARY) && legacyAction != null && !legacyAction.isEmpty()) {
                out.put(PKG_PRIME_PRIMARY, legacyAction);
            }
            saveAppRedirects(context, out);
        }
        return out;
    }

    static void setAppButtonRedirect(Context context, String sourcePackage, String action) {
        if (sourcePackage == null || sourcePackage.isEmpty()) return;
        Map<String, String> map = getAppButtonRedirects(context);
        String key = PKG_PRIME_LEGACY.equals(sourcePackage) ? PKG_PRIME_PRIMARY : sourcePackage;
        if (PKG_PRIME_PRIMARY.equals(key)) {
            map.remove(PKG_PRIME_LEGACY);
        }
        if (action == null || action.isEmpty()) {
            map.remove(key);
        } else {
            map.put(key, action);
        }
        saveAppRedirects(context, map);
    }

    static void removeAppButtonRedirect(Context context, String sourcePackage) {
        if (sourcePackage == null || sourcePackage.isEmpty()) return;
        Map<String, String> map = getAppButtonRedirects(context);
        boolean changed = map.remove(sourcePackage) != null;
        if (PKG_PRIME_PRIMARY.equals(sourcePackage) || PKG_PRIME_LEGACY.equals(sourcePackage)) {
            changed |= map.remove(PKG_PRIME_LEGACY) != null;
            changed |= map.remove(PKG_PRIME_PRIMARY) != null;
        }
        if (changed) {
            saveAppRedirects(context, map);
        }
    }

    private static void saveAppRedirects(Context context, Map<String, String> map) {
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, String> e : map.entrySet()) {
                obj.put(e.getKey(), e.getValue());
            }
        } catch (Exception ignored) {
        }
        prefs(context).edit().putString(KEY_APP_REDIRECTS, obj.toString()).apply();
    }

    static void markIntentionalLaunch(String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        lastIntentionalPkg = packageName;
        lastIntentionalAtMs = SystemClock.elapsedRealtime();
    }

    static boolean isIntentionalLaunch(String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        String last = lastIntentionalPkg;
        if (last == null || !last.equals(packageName)) return false;
        return (SystemClock.elapsedRealtime() - lastIntentionalAtMs) <= INTENTIONAL_LAUNCH_WINDOW_MS;
    }

    static String formatKeyCodeName(int keyCode) {
        String raw = KeyEvent.keyCodeToString(keyCode);
        if (raw == null || raw.isEmpty()) return "Key " + keyCode;
        if (raw.startsWith("KEYCODE_")) raw = raw.substring("KEYCODE_".length());
        String[] parts = raw.toLowerCase().split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.length() > 0 ? sb.toString() : ("Key " + keyCode);
    }

    static String resolveAppLabel(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return "";
        switch (packageName) {
            case "com.amazon.firebat":
            case "com.amazon.avod": return "Prime Video";
            case "com.netflix.ninja": return "Netflix";
            case "com.amazon.bueller.music": return "Amazon Music";
            case "com.amazon.venezia": return "Apps";
        }
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (!TextUtils.isEmpty(label)) return String.valueOf(label);
        } catch (Exception ignored) {
        }
        return packageName;
    }

    static String formatActionLabel(Context context, String action) {
        if (action == null || action.isEmpty()) return "None";
        if (ACTION_HOME.equals(action)) return "Go Home";
        if (ACTION_TOGGLE_MOUSE.equals(action)) return "Toggle Mouse Cursor";
        if (ACTION_SETTINGS.equals(action)) return "Open Settings";
        if (action.startsWith(ACTION_APP_PREFIX)) {
            String pkg = action.substring(ACTION_APP_PREFIX.length());
            return resolveAppLabel(context, pkg);
        }
        return action;
    }

    private LauncherPrefs() {}
}
