package com.ivantrj.glasslauncher;

import android.Manifest;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.StatFs;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Backend logic for the 9 CleanYourTV built-in on-demand modules:
 * Weather (Open-Meteo + IP city), Capacity Stats, Sleep Timer, Brightness & Night Mode,
 * Quiet Hours (Volume Cap), Bluetooth Headphones, Photo Slideshow, Floating Clock, Ambient Glow.
 */
final class LauncherAddons {

    static final String MOD_WEATHER = "mod_weather";
    static final String MOD_CAPACITY = "mod_capacity_stats";
    static final String MOD_SLEEP = "mod_sleep_timer";
    static final String MOD_BRIGHTNESS = "mod_brightness";
    static final String MOD_QUIET = "mod_quiet_hours";
    static final String MOD_HEADPHONES = "mod_headphones";
    static final String MOD_PHOTO_SAVER = "mod_photo_saver";
    static final String MOD_CLOCK_SAVER = "mod_clock_saver";
    static final String MOD_AMBIENT_GLOW = "mod_ambient_glow";

    static final String[] ALL_MODULES = new String[] {
            MOD_WEATHER,
            MOD_CAPACITY,
            MOD_SLEEP,
            MOD_BRIGHTNESS,
            MOD_QUIET,
            MOD_HEADPHONES,
            MOD_PHOTO_SAVER,
            MOD_CLOCK_SAVER,
            MOD_AMBIENT_GLOW,
            SystemToolsManager.MOD_RAM_CLEANER
    };

    static final long WEATHER_CACHE_TTL_MS = 30L * 60L * 1000L;
    static final long IDLE_CLOCK_MS = 5L * 60L * 1000L;

    // ---------------------------------------------------------------- Weather (Open-Meteo)

    static final class ForecastDay {
        final String dayLabel;
        final String icon;
        final String desc;
        final int highC;
        final int lowC;
        final int rainPct;

        ForecastDay(String dayLabel, String icon, String desc, int highC, int lowC, int rainPct) {
            this.dayLabel = dayLabel;
            this.icon = icon;
            this.desc = desc;
            this.highC = highC;
            this.lowC = lowC;
            this.rainPct = rainPct;
        }
    }

    static final class WeatherData {
        final String city;
        final int tempC;
        final int feelsLikeC;
        final int humidity;
        final int windKmh;
        final int code;
        final String icon;
        final String desc;
        final int usAqi; // -1 if unavailable
        final List<ForecastDay> forecast;
        final long updatedMs;

        WeatherData(String city, int tempC, int feelsLikeC, int humidity, int windKmh,
                    int code, String icon, String desc, int usAqi,
                    List<ForecastDay> forecast, long updatedMs) {
            this.city = city;
            this.tempC = tempC;
            this.feelsLikeC = feelsLikeC;
            this.humidity = humidity;
            this.windKmh = windKmh;
            this.code = code;
            this.icon = icon;
            this.desc = desc;
            this.usAqi = usAqi;
            this.forecast = forecast;
            this.updatedMs = updatedMs;
        }
    }

    static final class LocationResult {
        final String name;
        final String admin1;
        final String country;
        final double latitude;
        final double longitude;

        LocationResult(String name, String admin1, String country, double latitude, double longitude) {
            this.name = name;
            this.admin1 = admin1;
            this.country = country;
            this.latitude = latitude;
            this.longitude = longitude;
        }

        String displayName() {
            StringBuilder sb = new StringBuilder();
            if (name != null && !name.isEmpty()) sb.append(name);
            if (admin1 != null && !admin1.isEmpty()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(admin1);
            }
            if (country != null && !country.isEmpty()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(country);
            }
            return sb.toString();
        }

        String shortName() {
            return (name != null && !name.isEmpty()) ? name : displayName();
        }
    }

    static List<LocationResult> searchLocations(String query) throws Exception {
        List<LocationResult> out = new ArrayList<>();
        if (query == null || query.trim().isEmpty()) return out;
        String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name());
        String url = "https://geocoding-api.open-meteo.com/v1/search?name=" + encoded
                + "&count=5&language=en&format=json";
        JSONObject obj = new JSONObject(httpGet(url));
        JSONArray results = obj.optJSONArray("results");
        if (results == null) return out;
        for (int i = 0; i < results.length() && i < 5; i++) {
            JSONObject r = results.optJSONObject(i);
            if (r == null || !r.has("latitude") || !r.has("longitude")) continue;
            out.add(new LocationResult(
                    r.optString("name", "").trim(),
                    r.optString("admin1", "").trim(),
                    r.optString("country", "").trim(),
                    r.optDouble("latitude", Double.NaN),
                    r.optDouble("longitude", Double.NaN)
            ));
        }
        return out;
    }

    static void clearWeatherCache(Context context) {
        LauncherPrefs.clearWeatherCache(context);
    }

    static WeatherData readCachedWeather(Context context) {
        String raw = LauncherPrefs.getWeatherJson(context);
        if (raw == null || raw.isEmpty()) return null;
        try {
            String city = LauncherPrefs.isWeatherManualEnabled(context)
                    && !LauncherPrefs.getWeatherCityName(context).isEmpty()
                    ? LauncherPrefs.getWeatherCityName(context)
                    : LauncherPrefs.getWeatherCity(context);
            return parseWeatherBundle(raw, city, LauncherPrefs.getWeatherUpdatedMs(context));
        } catch (Exception ignored) {
            return null;
        }
    }

    static boolean isWeatherCacheStale(Context context) {
        long last = LauncherPrefs.getWeatherUpdatedMs(context);
        return last <= 0L || (System.currentTimeMillis() - last) >= WEATHER_CACHE_TTL_MS
                || LauncherPrefs.getWeatherJson(context).isEmpty();
    }

    static WeatherData fetchWeather(Context context) throws Exception {
        boolean manual = LauncherPrefs.isWeatherManualEnabled(context);
        String city;
        double lat = LauncherPrefs.getWeatherLat(context);
        double lon = LauncherPrefs.getWeatherLon(context);

        if (manual && !Double.isNaN(lat) && !Double.isNaN(lon)) {
            city = LauncherPrefs.getWeatherCityName(context);
            if (city.isEmpty()) city = LauncherPrefs.getWeatherCity(context);
            if (city.isEmpty()) city = "Custom";
        } else {
            city = LauncherPrefs.getWeatherCity(context);
            if (city.isEmpty() || Double.isNaN(lat) || Double.isNaN(lon)) {
                double[] coords = new double[2];
                String detectedCity = detectLocationByIp(coords);
                city = detectedCity;
                lat = coords[0];
                lon = coords[1];
            }
        }

        String weatherUrl = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                        + "&timezone=auto&forecast_days=4",
                lat, lon);
        String weatherRaw = httpGet(weatherUrl);

        int aqi = -1;
        try {
            String aqiUrl = String.format(Locale.US,
                    "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.4f&longitude=%.4f&current=us_aqi",
                    lat, lon);
            JSONObject aqiObj = new JSONObject(httpGet(aqiUrl));
            JSONObject cur = aqiObj.optJSONObject("current");
            if (cur != null && cur.has("us_aqi") && !cur.isNull("us_aqi")) {
                aqi = (int) Math.round(cur.optDouble("us_aqi", -1));
            }
        } catch (Exception ignored) {
        }

        JSONObject bundle = new JSONObject();
        bundle.put("weather", new JSONObject(weatherRaw));
        bundle.put("us_aqi", aqi);
        long now = System.currentTimeMillis();
        String bundleStr = bundle.toString();
        LauncherPrefs.saveWeatherCache(context, city, lat, lon, bundleStr, now);
        return parseWeatherBundle(bundleStr, city, now);
    }

    private static String detectLocationByIp(double[] outCoords) throws Exception {
        // Primary: ipwho.is (HTTPS, no key)
        try {
            JSONObject o = new JSONObject(httpGet("https://ipwho.is/"));
            if (o.optBoolean("success", true) && o.has("latitude") && o.has("longitude")) {
                outCoords[0] = o.getDouble("latitude");
                outCoords[1] = o.getDouble("longitude");
                String city = o.optString("city", "").trim();
                if (!city.isEmpty()) return city;
                String region = o.optString("region", "").trim();
                if (!region.isEmpty()) return region;
                return "Local";
            }
        } catch (Exception ignored) {
        }

        // Fallback: ip-api.com
        JSONObject o = new JSONObject(httpGet("http://ip-api.com/json/?fields=status,city,regionName,lat,lon"));
        if ("success".equalsIgnoreCase(o.optString("status")) && o.has("lat") && o.has("lon")) {
            outCoords[0] = o.getDouble("lat");
            outCoords[1] = o.getDouble("lon");
            String city = o.optString("city", "").trim();
            if (!city.isEmpty()) return city;
            String region = o.optString("regionName", "").trim();
            if (!region.isEmpty()) return region;
            return "Local";
        }
        throw new IOException("Could not detect city");
    }

    private static WeatherData parseWeatherBundle(String bundleStr, String city, long updatedMs) throws Exception {
        JSONObject bundle = new JSONObject(bundleStr);
        JSONObject w = bundle.getJSONObject("weather");
        JSONObject cur = w.getJSONObject("current");
        int tempC = (int) Math.round(cur.optDouble("temperature_2m", 0));
        int feelsC = (int) Math.round(cur.optDouble("apparent_temperature", tempC));
        int humidity = (int) Math.round(cur.optDouble("relative_humidity_2m", 0));
        int windKmh = (int) Math.round(cur.optDouble("wind_speed_10m", 0));
        int code = cur.optInt("weather_code", 0);
        int usAqi = bundle.optInt("us_aqi", -1);

        List<ForecastDay> forecast = new ArrayList<>();
        JSONObject daily = w.optJSONObject("daily");
        if (daily != null) {
            JSONArray times = daily.optJSONArray("time");
            JSONArray codes = daily.optJSONArray("weather_code");
            JSONArray highs = daily.optJSONArray("temperature_2m_max");
            JSONArray lows = daily.optJSONArray("temperature_2m_min");
            JSONArray rains = daily.optJSONArray("precipitation_probability_max");
            SimpleDateFormat inFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            SimpleDateFormat outFmt = new SimpleDateFormat("EEE", Locale.US);
            int count = times != null ? times.length() : 0;
            // Index 0 is today; take indices 1..3 for 3-day forecast (or 0..2 if fewer)
            int startIdx = count > 3 ? 1 : 0;
            for (int i = startIdx; i < count && forecast.size() < 3; i++) {
                String rawDate = times.optString(i, "");
                String dayLabel = rawDate;
                try {
                    Date d = inFmt.parse(rawDate);
                    if (d != null) dayLabel = (i == 0 ? "Today" : outFmt.format(d));
                } catch (Exception ignored) {
                }
                int dc = codes != null ? codes.optInt(i, 0) : 0;
                int hi = highs != null ? (int) Math.round(highs.optDouble(i, 0)) : 0;
                int lo = lows != null ? (int) Math.round(lows.optDouble(i, 0)) : 0;
                int rn = rains != null ? (int) Math.round(rains.optDouble(i, 0)) : 0;
                forecast.add(new ForecastDay(dayLabel, wmoIcon(dc), wmoDesc(dc), hi, lo, rn));
            }
        }
        return new WeatherData(
                city != null && !city.isEmpty() ? city : "Local",
                tempC, feelsC, humidity, windKmh, code, wmoIcon(code), wmoDesc(code), usAqi, forecast, updatedMs
        );
    }

    static String wmoIcon(int code) {
        if (code == 0) return "☀";
        if (code == 1 || code == 2) return "⛅";
        if (code == 3) return "☁";
        if (code == 45 || code == 48) return "🌫";
        if (code >= 51 && code <= 67) return "🌧";
        if (code >= 71 && code <= 77) return "❄";
        if (code >= 80 && code <= 82) return "🌦";
        if (code >= 85 && code <= 86) return "🌨";
        if (code >= 95) return "⛈";
        return "🌡";
    }

    static String wmoDesc(int code) {
        if (code == 0) return "Clear sky";
        if (code == 1) return "Mainly clear";
        if (code == 2) return "Partly cloudy";
        if (code == 3) return "Overcast";
        if (code == 45 || code == 48) return "Foggy";
        if (code >= 51 && code <= 55) return "Drizzle";
        if (code >= 56 && code <= 57) return "Freezing drizzle";
        if (code >= 61 && code <= 65) return "Rain";
        if (code >= 66 && code <= 67) return "Freezing rain";
        if (code >= 71 && code <= 77) return "Snow";
        if (code >= 80 && code <= 82) return "Rain showers";
        if (code >= 85 && code <= 86) return "Snow showers";
        if (code >= 95) return "Thunderstorm";
        return "Fair";
    }

    static String aqiLabel(int aqi) {
        if (aqi < 0) return "Unavailable";
        if (aqi <= 50) return aqi + " (Good)";
        if (aqi <= 100) return aqi + " (Moderate)";
        if (aqi <= 150) return aqi + " (Sensitive)";
        if (aqi <= 200) return aqi + " (Unhealthy)";
        if (aqi <= 300) return aqi + " (Very Unhealthy)";
        return aqi + " (Hazardous)";
    }

    // ---------------------------------------------------------------- Capacity Stats

    static final class CapacityInfo {
        final long ramUsedBytes;
        final long ramTotalBytes;
        final long ramAvailBytes;
        final int ramUsedPct;
        final long storageUsedBytes;
        final long storageTotalBytes;
        final long storageFreeBytes;
        final int storageUsedPct;

        CapacityInfo(long ramUsed, long ramTotal, long ramAvail,
                     long stUsed, long stTotal, long stFree) {
            this.ramUsedBytes = Math.max(0, ramUsed);
            this.ramTotalBytes = Math.max(1, ramTotal);
            this.ramAvailBytes = Math.max(0, ramAvail);
            this.ramUsedPct = (int) Math.min(100, Math.round((this.ramUsedBytes * 100.0) / this.ramTotalBytes));
            this.storageUsedBytes = Math.max(0, stUsed);
            this.storageTotalBytes = Math.max(1, stTotal);
            this.storageFreeBytes = Math.max(0, stFree);
            this.storageUsedPct = (int) Math.min(100, Math.round((this.storageUsedBytes * 100.0) / this.storageTotalBytes));
        }
    }

    static CapacityInfo readCapacity(Context context) {
        long ramTotal = 1, ramAvail = 0;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                ramTotal = Math.max(1L, mi.totalMem);
                ramAvail = Math.max(0L, mi.availMem);
            }
        } catch (Exception ignored) {
        }
        long stTotal = 1, stFree = 0;
        try {
            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            stTotal = Math.max(1L, stat.getTotalBytes());
            stFree = Math.max(0L, stat.getAvailableBytes());
        } catch (Exception ignored) {
        }
        return new CapacityInfo(ramTotal - ramAvail, ramTotal, ramAvail, stTotal - stFree, stTotal, stFree);
    }

    static String formatGb(long bytes) {
        float gb = bytes / (1024f * 1024f * 1024f);
        if (gb >= 1f) return String.format(Locale.US, "%.1f GB", gb);
        return Math.round(bytes / (1024f * 1024f)) + " MB";
    }

    static String formatGbShort(long bytes) {
        float gb = bytes / (1024f * 1024f * 1024f);
        if (gb >= 1f) return String.format(Locale.US, "%.1fG", gb);
        return Math.round(bytes / (1024f * 1024f)) + "M";
    }

    static String formatUptime() {
        long secs = SystemClock.elapsedRealtime() / 1000L;
        long hrs = secs / 3600L;
        long mins = (secs % 3600L) / 60L;
        if (hrs >= 24) {
            long days = hrs / 24;
            return days + "d " + (hrs % 24) + "h " + mins + "m";
        }
        return hrs + "h " + mins + "m";
    }

    // ---------------------------------------------------------------- Sleep Timer

    static String formatCountdown(long remainingMs) {
        if (remainingMs <= 0L) return "0:00";
        long totalSec = (remainingMs + 999L) / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    static void pauseMediaPlayback(Context context) {
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- Brightness & Night Mode

    static void applyDisplayOverlays(Context context, View dimmerView, View nightTintView) {
        boolean enabled = LauncherPrefs.isModuleEnabled(context, MOD_BRIGHTNESS);
        int dimPct = enabled ? LauncherPrefs.getBrightnessDimPct(context) : 0;
        boolean night = enabled && LauncherPrefs.isNightMode(context);

        if (dimmerView != null) {
            if (dimPct > 0) {
                int alpha = Math.round(dimPct * 2.55f);
                dimmerView.setBackgroundColor(Color.argb(Math.min(200, alpha), 0, 0, 0));
                dimmerView.setVisibility(View.VISIBLE);
            } else {
                dimmerView.setVisibility(View.GONE);
            }
        }
        if (nightTintView != null) {
            if (night) {
                nightTintView.setBackgroundColor(Color.argb(58, 255, 128, 0));
                nightTintView.setVisibility(View.VISIBLE);
            } else {
                nightTintView.setVisibility(View.GONE);
            }
        }
    }

    // ---------------------------------------------------------------- Quiet Hours (Volume Cap)

    static boolean enforceQuietCap(Context context) {
        if (!LauncherPrefs.isModuleEnabled(context, MOD_QUIET)) return false;
        int capPct = LauncherPrefs.getQuietCapPct(context);
        if (capPct <= 0) return false;
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int capVol = Math.max(0, (int) Math.floor((max * capPct) / 100.0));
            if (cur > capVol) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, capVol, 0);
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    static int currentVolumePct(Context context) {
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return 0;
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            return Math.round((cur * 100f) / max);
        } catch (Exception ignored) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- Bluetooth Headphones

    static final class BtResult {
        final List<String> audioDevices;
        final List<String> otherDevices;
        final String error;

        BtResult(List<String> audioDevices, List<String> otherDevices, String error) {
            this.audioDevices = audioDevices;
            this.otherDevices = otherDevices;
            this.error = error;
        }
    }

    @SuppressWarnings("MissingPermission")
    static BtResult listPairedAudioDevices() {
        List<String> audio = new ArrayList<>();
        List<String> other = new ArrayList<>();
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                return new BtResult(audio, other, "No Bluetooth adapter available on this device.");
            }
            if (!adapter.isEnabled()) {
                return new BtResult(audio, other, "Bluetooth is currently turned off.");
            }
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) {
                return new BtResult(audio, other, null);
            }
            for (BluetoothDevice d : bonded) {
                String name = d.getName();
                if (name == null || name.trim().isEmpty()) name = d.getAddress();
                BluetoothClass bc = d.getBluetoothClass();
                int major = bc != null ? bc.getMajorDeviceClass() : -1;
                if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) {
                    audio.add(name);
                } else {
                    other.add(name);
                }
            }
            return new BtResult(audio, other, null);
        } catch (SecurityException se) {
            return new BtResult(audio, other, "Bluetooth permission denied. Use the button below to manage devices in Fire TV Settings.");
        } catch (Exception e) {
            return new BtResult(audio, other, "Could not query Bluetooth devices (" + e.getMessage() + ").");
        }
    }

    // ---------------------------------------------------------------- Photo Slideshow Sources

    static final class PhotoSource {
        final boolean isAsset;
        final String path; // asset path or absolute file path

        PhotoSource(boolean isAsset, String path) {
            this.isAsset = isAsset;
            this.path = path;
        }
    }

    static List<PhotoSource> collectSlideshowPhotos(Context context) {
        List<PhotoSource> out = new ArrayList<>();

        // 1. /sdcard/Pictures (including GlassWallpapers) if storage permission granted
        if (context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) {
            File pics = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
            if (pics != null && pics.isDirectory()) {
                scanPhotos(pics, out, 0, 60);
            }
        }

        // 2. Downloaded theme wallpapers if Pictures is empty
        if (out.isEmpty()) {
            File themesDir = StoreCatalog.getThemesRoot(context);
            if (themesDir.isDirectory()) {
                File[] dirs = themesDir.listFiles();
                if (dirs != null) {
                    Arrays.sort(dirs);
                    for (File d : dirs) {
                        File wp = new File(d, "wallpaper.jpg");
                        if (wp.isFile() && wp.length() > 0) {
                            out.add(new PhotoSource(false, wp.getAbsolutePath()));
                        }
                    }
                }
            }
        }

        // 3. Bundled wallpapers fallback
        try {
            String[] assets = context.getAssets().list(Wallpapers.ASSET_DIR);
            if (assets != null) {
                Arrays.sort(assets);
                for (String name : assets) {
                    if (Wallpapers.isImageFile(name)) {
                        out.add(new PhotoSource(true, name));
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    private static void scanPhotos(File dir, List<PhotoSource> out, int depth, int max) {
        if (depth > 2 || out.size() >= max) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File f : files) {
            if (out.size() >= max) return;
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                scanPhotos(f, out, depth + 1, max);
            } else if (f.isFile() && Wallpapers.isImageFile(f.getName())) {
                out.add(new PhotoSource(false, f.getAbsolutePath()));
            }
        }
    }

    // ---------------------------------------------------------------- Weather Location Picker Dialog

    static void showLocationPickerDialog(Context context, ExecutorService io, Handler main, Runnable onLocationChanged) {
        float d = context.getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * d);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF5141720);
        bg.setCornerRadius(16 * d);
        bg.setStroke(Math.max(1, Math.round(d)), 0x33FFFFFF);
        root.setBackground(bg);

        TextView title = new TextView(context);
        title.setText("Change Weather Location");
        title.setTypeface(Fonts.outfit(context, 400));
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(19f);
        title.setIncludeFontPadding(true);
        root.addView(title);

        String currentLabel = LauncherPrefs.isWeatherManualEnabled(context)
                ? ("Current: " + LauncherPrefs.getWeatherCityName(context) + " (Manual)")
                : ("Current: " + (LauncherPrefs.getWeatherCity(context).isEmpty()
                        ? "Auto-Detect (IP)" : (LauncherPrefs.getWeatherCity(context) + " (Auto IP)")));
        TextView subtitle = new TextView(context);
        subtitle.setText(currentLabel);
        subtitle.setTypeface(Fonts.outfit(context, 300));
        subtitle.setTextColor(0xB3FFFFFF);
        subtitle.setTextSize(13f);
        subtitle.setIncludeFontPadding(true);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Math.round(4 * d);
        subLp.bottomMargin = Math.round(14 * d);
        root.addView(subtitle, subLp);

        LinearLayout searchRow = new LinearLayout(context);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        EditText input = new EditText(context);
        input.setHint("City name or postal/PIN code...");
        input.setHintTextColor(0x66FFFFFF);
        input.setTextColor(0xFFFFFFFF);
        input.setTextSize(14f);
        input.setTypeface(Fonts.outfit(context, 300));
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(Math.round(12 * d), Math.round(10 * d), Math.round(12 * d), Math.round(10 * d));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0x26FFFFFF);
        inputBg.setCornerRadius(10 * d);
        inputBg.setStroke(Math.max(1, Math.round(d)), 0x40FFFFFF);
        input.setBackground(inputBg);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inLp.setMarginEnd(Math.round(10 * d));
        searchRow.addView(input, inLp);

        TextView btnSearch = makeDialogButton(context, "Search", 0xFFFFFFFF, d);
        searchRow.addView(btnSearch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(40 * d)));
        root.addView(searchRow);

        TextView status = new TextView(context);
        status.setTypeface(Fonts.outfit(context, 300));
        status.setTextColor(0xA6FFFFFF);
        status.setTextSize(12.5f);
        status.setIncludeFontPadding(true);
        status.setText("Type a city or postal/PIN code and select Search.");
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = Math.round(12 * d);
        stLp.bottomMargin = Math.round(6 * d);
        root.addView(status, stLp);

        ScrollView resultsScroll = new ScrollView(context);
        resultsScroll.setClipToPadding(false);
        resultsScroll.setVerticalScrollBarEnabled(false);
        LinearLayout resultsList = new LinearLayout(context);
        resultsList.setOrientation(LinearLayout.VERTICAL);
        resultsList.setClipToPadding(false);
        resultsScroll.addView(resultsList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(190 * d));
        root.addView(resultsScroll, rsLp);

        LinearLayout bottomRow = new LinearLayout(context);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = Math.round(14 * d);

        TextView btnAuto = makeDialogButton(context, "Auto-Detect (IP)", 0xFFA6F4C5, d);
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(38 * d));
        autoLp.setMarginEnd(Math.round(10 * d));
        bottomRow.addView(btnAuto, autoLp);

        TextView btnCancel = makeDialogButton(context, "Cancel", 0xD9FFFFFF, d);
        bottomRow.addView(btnCancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(38 * d)));
        root.addView(bottomRow, brLp);

        TextView attribution = new TextView(context);
        attribution.setTypeface(Fonts.outfit(context, 300));
        attribution.setTextColor(0x66FFFFFF);
        attribution.setTextSize(10.5f);
        attribution.setText("Weather data by Open-Meteo.com • Geocoding via GeoNames");
        LinearLayout.LayoutParams attrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        attrLp.topMargin = Math.round(10 * d);
        root.addView(attribution, attrLp);

        AlertDialog dialog = new AlertDialog.Builder(context)
                .setView(root)
                .setCancelable(true)
                .create();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        Runnable doSearch = () -> {
            String q = input.getText() != null ? input.getText().toString().trim() : "";
            if (q.isEmpty()) {
                status.setText("Please enter a city name or postal/PIN code.");
                return;
            }
            InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            status.setText("Searching Open-Meteo for \"" + q + "\"...");
            resultsList.removeAllViews();
            io.execute(() -> {
                try {
                    List<LocationResult> results = searchLocations(q);
                    main.post(() -> {
                        if (!dialog.isShowing()) return;
                        resultsList.removeAllViews();
                        if (results.isEmpty()) {
                            status.setText("No matching locations found for \"" + q + "\".");
                            return;
                        }
                        status.setText("Select a location (" + results.size() + " found):");
                        for (int i = 0; i < results.size(); i++) {
                            final LocationResult loc = results.get(i);
                            TextView row = makeDialogButton(context, loc.displayName(), 0xFFFFFFFF, d);
                            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                            row.setSingleLine(false);
                            row.setMaxLines(2);
                            row.setPadding(Math.round(14 * d), Math.round(10 * d),
                                    Math.round(14 * d), Math.round(10 * d));
                            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            rLp.topMargin = i == 0 ? Math.round(4 * d) : Math.round(6 * d);
                            row.setOnClickListener(v -> {
                                LauncherPrefs.setWeatherManualLocation(
                                        context, loc.shortName(), loc.latitude, loc.longitude);
                                clearWeatherCache(context);
                                dialog.dismiss();
                                Toast.makeText(context, "Weather location: " + loc.shortName(),
                                        Toast.LENGTH_SHORT).show();
                                if (onLocationChanged != null) onLocationChanged.run();
                            });
                            resultsList.addView(row, rLp);
                            if (i == 0) row.requestFocus();
                        }
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        if (!dialog.isShowing()) return;
                        status.setText("Search failed: " + e.getMessage());
                    });
                }
            });
        };

        btnSearch.setOnClickListener(v -> doSearch.run());
        input.setOnEditorActionListener((tv, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER))) {
                doSearch.run();
                return true;
            }
            return false;
        });

        btnAuto.setOnClickListener(v -> {
            LauncherPrefs.clearWeatherManualLocation(context);
            clearWeatherCache(context);
            dialog.dismiss();
            Toast.makeText(context, "Weather location: Auto-Detect (IP)", Toast.LENGTH_SHORT).show();
            if (onLocationChanged != null) onLocationChanged.run();
        });

        btnCancel.setOnClickListener(v -> dialog.dismiss());

        dialog.show();
        if (w != null) {
            int width = Math.min(Math.round(520 * d),
                    context.getResources().getDisplayMetrics().widthPixels - Math.round(64 * d));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        input.requestFocus();
    }

    private static TextView makeDialogButton(Context context, String label, int textColor, float d) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTypeface(Fonts.outfit(context, 400));
        tv.setTextSize(13f);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(true);
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setPadding(Math.round(14 * d), Math.round(6 * d), Math.round(14 * d), Math.round(6 * d));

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

    // ---------------------------------------------------------------- HTTP helper

    private static String httpGet(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(12_000);
        conn.setRequestProperty("User-Agent", "GlassDeck/1.0");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            conn.disconnect();
        }
    }

    private LauncherAddons() {}
}
