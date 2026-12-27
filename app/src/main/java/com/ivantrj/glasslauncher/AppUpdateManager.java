package com.ivantrj.glasslauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Direct GitHub OTA self-updater for GlassDeck.
 *
 * Queries https://api.github.com/repos/AizenIndex/glassdeck/releases/latest
 * with User-Agent: GlassDeck/<version>, compares semver against BuildConfig.VERSION_NAME,
 * and routes APK downloads through StoreDownloadManager -> Download/GlassDeck/apks/.
 */
final class AppUpdateManager {

    static final String RELEASES_LATEST_URL =
            "https://api.github.com/repos/AizenIndex/glassdeck/releases/latest";
    static final String OTA_ITEM_ID = "glassdeck_ota_update";
    static final long CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    private static final String PREFS_NAME = "glass_ota";
    private static final String KEY_LAST_CHECK_MS = "last_check_ms";
    private static final String KEY_CACHED_TAG = "cached_tag";
    private static final String KEY_CACHED_VERSION = "cached_version";
    private static final String KEY_CACHED_NOTES = "cached_notes";
    private static final String KEY_CACHED_APK_URL = "cached_apk_url";
    private static final String KEY_CACHED_STATUS = "cached_status";

    enum Status {
        IDLE,
        CHECKING,
        UP_TO_DATE,
        UPDATE_AVAILABLE,
        NO_RELEASE,
        ERROR
    }

    static final class UpdateInfo {
        final Status status;
        final String currentVersion;
        final String latestTag;
        final String latestVersion;
        final String releaseNotes;
        final String apkUrl;
        final String errorMessage;
        final long lastCheckMs;

        UpdateInfo(Status status, String currentVersion, String latestTag, String latestVersion,
                   String releaseNotes, String apkUrl, String errorMessage, long lastCheckMs) {
            this.status = status;
            this.currentVersion = currentVersion != null ? currentVersion : BuildConfig.VERSION_NAME;
            this.latestTag = latestTag != null ? latestTag : "";
            this.latestVersion = latestVersion != null ? latestVersion : "";
            this.releaseNotes = releaseNotes != null ? releaseNotes : "";
            this.apkUrl = apkUrl != null ? apkUrl : "";
            this.errorMessage = errorMessage != null ? errorMessage : "";
            this.lastCheckMs = lastCheckMs;
        }

        boolean isUpdateAvailable() {
            return status == Status.UPDATE_AVAILABLE && !apkUrl.isEmpty() && !latestVersion.isEmpty();
        }

        String statusHeadline() {
            switch (status) {
                case CHECKING:
                    return "Checking GitHub for updates...";
                case UPDATE_AVAILABLE:
                    return "Update available: " + displayTag(latestTag, latestVersion);
                case UP_TO_DATE:
                    return "Up to date (v" + currentVersion + ")";
                case NO_RELEASE:
                    return "No public release found yet";
                case ERROR:
                    return errorMessage.isEmpty() ? "Could not check for updates" : errorMessage;
                default:
                    return "Current: v" + currentVersion;
            }
        }

        String apkFileName() {
            String rawTag = latestTag.isEmpty() ? ("v" + latestVersion) : latestTag;
            String safe = rawTag.replaceAll("[^a-zA-Z0-9._-]", "_");
            return "GlassDeck-" + safe + ".apk";
        }
    }

    interface Callback {
        void onResult(UpdateInfo info);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    static String currentVersion() {
        return BuildConfig.VERSION_NAME;
    }

    static String displayTag(String tag, String version) {
        if (tag != null && !tag.isEmpty()) {
            return tag.startsWith("v") || tag.startsWith("V") ? tag : ("v" + tag);
        }
        return "v" + version;
    }

    static String formatLastCheck(long ms) {
        if (ms <= 0L) return "Never checked";
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, h:mm a", Locale.US);
        return "Checked " + fmt.format(new Date(ms));
    }

    static UpdateInfo getCachedInfo(Context context) {
        SharedPreferences p = prefs(context);
        long lastCheck = p.getLong(KEY_LAST_CHECK_MS, 0L);
        String statusStr = p.getString(KEY_CACHED_STATUS, Status.IDLE.name());
        String tag = p.getString(KEY_CACHED_TAG, "");
        String ver = p.getString(KEY_CACHED_VERSION, "");
        String notes = p.getString(KEY_CACHED_NOTES, "");
        String apkUrl = p.getString(KEY_CACHED_APK_URL, "");
        Status st;
        try {
            st = Status.valueOf(statusStr);
        } catch (Exception ignored) {
            st = Status.IDLE;
        }
        // If user already upgraded to or past the cached release, treat as UP_TO_DATE
        if (st == Status.UPDATE_AVAILABLE && !ver.isEmpty()
                && compareSemver(ver, currentVersion()) <= 0) {
            st = Status.UP_TO_DATE;
        }
        return new UpdateInfo(st, currentVersion(), tag, ver, notes, apkUrl, "", lastCheck);
    }

    static boolean hasAvailableUpdate(Context context) {
        return getCachedInfo(context).isUpdateAvailable();
    }

    /**
     * Silent once-per-24h background check on launcher start.
     * Never shows a popup or toast; notifies onBadgeChanged on the main thread when complete.
     */
    static void checkIfDueInBackground(Context context, Handler main, Runnable onBadgeChanged) {
        long last = prefs(context).getLong(KEY_LAST_CHECK_MS, 0L);
        if (last > 0L && (System.currentTimeMillis() - last) < CHECK_INTERVAL_MS) {
            return;
        }
        checkForUpdates(context, main, info -> {
            if (onBadgeChanged != null) {
                onBadgeChanged.run();
            }
        });
    }

    static void checkForUpdates(Context context, Handler main, Callback callback) {
        final Context app = context.getApplicationContext();
        Thread t = new Thread(() -> {
            UpdateInfo result = fetchLatestRelease(app);
            if (callback != null) {
                main.post(() -> callback.onResult(result));
            }
        }, "glassdeck-ota-check");
        t.setDaemon(true);
        t.start();
    }

    private static UpdateInfo fetchLatestRelease(Context context) {
        long now = System.currentTimeMillis();
        String curVer = currentVersion();
        HttpURLConnection conn = null;
        try {
            conn = openReleaseConnection(RELEASES_LATEST_URL, curVer);
            int code = conn.getResponseCode();

            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                saveCache(context, Status.NO_RELEASE, "", "", "", "", now);
                return new UpdateInfo(Status.NO_RELEASE, curVer, "", "",
                        "No public release has been published on GitHub yet.", "", "", now);
            }
            if (code < 200 || code >= 300) {
                String err = "GitHub returned HTTP " + code;
                saveLastCheckOnly(context, now);
                return new UpdateInfo(Status.ERROR, curVer, "", "", "", "", err, now);
            }

            String jsonBody;
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                jsonBody = out.toString(StandardCharsets.UTF_8.name());
            }

            JSONObject obj = new JSONObject(jsonBody);
            String rawTag = obj.optString("tag_name", "").trim();
            String latestVer = stripLeadingV(rawTag);
            String notes = obj.optString("body", "").trim();
            String apkUrl = findFirstApkAssetUrl(obj.optJSONArray("assets"));

            if (latestVer.isEmpty()) {
                saveCache(context, Status.NO_RELEASE, "", "", "", "", now);
                return new UpdateInfo(Status.NO_RELEASE, curVer, "", "",
                        "No public release found yet.", "", "", now);
            }

            if (compareSemver(latestVer, curVer) > 0) {
                if (apkUrl.isEmpty()) {
                    saveCache(context, Status.UP_TO_DATE, rawTag, latestVer, notes, "", now);
                    return new UpdateInfo(Status.ERROR, curVer, rawTag, latestVer, notes, "",
                            "Release " + displayTag(rawTag, latestVer) + " has no APK asset yet", now);
                }
                saveCache(context, Status.UPDATE_AVAILABLE, rawTag, latestVer, notes, apkUrl, now);
                return new UpdateInfo(Status.UPDATE_AVAILABLE, curVer, rawTag, latestVer, notes, apkUrl, "", now);
            }

            saveCache(context, Status.UP_TO_DATE, rawTag, latestVer, notes, "", now);
            return new UpdateInfo(Status.UP_TO_DATE, curVer, rawTag, latestVer, notes, "", "", now);
        } catch (IOException ioe) {
            saveLastCheckOnly(context, now);
            return new UpdateInfo(Status.ERROR, curVer, "", "", "", "",
                    "Offline or unable to reach GitHub", now);
        } catch (Exception e) {
            saveLastCheckOnly(context, now);
            return new UpdateInfo(Status.ERROR, curVer, "", "", "", "",
                    "Update check failed: " + e.getClass().getSimpleName(), now);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static HttpURLConnection openReleaseConnection(String urlStr, String curVer) throws IOException {
        String current = urlStr;
        for (int hops = 0; hops < 5; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(12_000);
            conn.setRequestProperty("User-Agent", "GlassDeck/" + curVer);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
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

    private static String findFirstApkAssetUrl(JSONArray assets) {
        if (assets == null) return "";
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name", "").trim();
            String url = a.optString("browser_download_url", "").trim();
            if (!url.isEmpty() && name.toLowerCase(Locale.US).endsWith(".apk")) {
                return url;
            }
        }
        return "";
    }

    static String stripLeadingV(String tag) {
        if (tag == null) return "";
        String t = tag.trim();
        if (t.startsWith("v") || t.startsWith("V")) {
            t = t.substring(1).trim();
        }
        return t;
    }

    static int compareSemver(String a, String b) {
        String cleanA = stripLeadingV(a).split("[-+]")[0];
        String cleanB = stripLeadingV(b).split("[-+]")[0];
        String[] pa = cleanA.isEmpty() ? new String[0] : cleanA.split("\\.");
        String[] pb = cleanB.isEmpty() ? new String[0] : cleanB.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int vb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static void saveCache(Context context, Status status, String tag, String ver,
                                  String notes, String apkUrl, long now) {
        prefs(context).edit()
                .putString(KEY_CACHED_STATUS, status.name())
                .putString(KEY_CACHED_TAG, tag != null ? tag : "")
                .putString(KEY_CACHED_VERSION, ver != null ? ver : "")
                .putString(KEY_CACHED_NOTES, notes != null ? notes : "")
                .putString(KEY_CACHED_APK_URL, apkUrl != null ? apkUrl : "")
                .putLong(KEY_LAST_CHECK_MS, now)
                .apply();
    }

    private static void saveLastCheckOnly(Context context, long now) {
        prefs(context).edit().putLong(KEY_LAST_CHECK_MS, now).apply();
    }

    private AppUpdateManager() {}
}
