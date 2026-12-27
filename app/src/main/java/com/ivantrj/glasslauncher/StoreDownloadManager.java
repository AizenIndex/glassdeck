package com.ivantrj.glasslauncher;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Singleton background download manager for GlassDeck Store Add-on APKs, Themes,
 * and self-update APKs.
 *
 * Uses a fixed 3-thread pool so multiple items download in parallel and continue
 * running even while browsing other items or after closing the Store overlay.
 * Add-on APKs are saved persistently to:
 *   Download/GlassDeck/apks/<item_id>.apk
 * (streamed to <item_id>.apk.part first, then atomically renamed on completion).
 * Supports clean per-item Pause/Resume using HTTP Range requests across redirects.
 */
final class StoreDownloadManager {

    enum Status {
        IDLE,
        QUEUED,
        RESOLVING,
        DOWNLOADING,
        PAUSED,
        READY,
        FAILED,
        CANCELLED
    }

    static final class DownloadState {
        final String key;
        final String itemId;
        final String itemName;
        final boolean isTheme;
        final Status status;
        final int percent; // 0..100, or -1 if unknown total length
        final long bytesRead;
        final long bytesTotal;
        final String error;
        final File file;
        final StoreCatalog.ThemeItem resolvedTheme;
        final boolean hasWallpaper;

        DownloadState(String key, String itemId, String itemName, boolean isTheme,
                      Status status, int percent, long bytesRead, long bytesTotal,
                      String error, File file, StoreCatalog.ThemeItem resolvedTheme,
                      boolean hasWallpaper) {
            this.key = key;
            this.itemId = itemId;
            this.itemName = itemName;
            this.isTheme = isTheme;
            this.status = status;
            this.percent = percent;
            this.bytesRead = bytesRead;
            this.bytesTotal = bytesTotal;
            this.error = error;
            this.file = file;
            this.resolvedTheme = resolvedTheme;
            this.hasWallpaper = hasWallpaper;
        }

        boolean isActive() {
            return status == Status.QUEUED
                    || status == Status.RESOLVING
                    || status == Status.DOWNLOADING;
        }

        boolean isPaused() {
            return status == Status.PAUSED;
        }

        boolean isActiveOrPaused() {
            return isActive() || isPaused();
        }

        String badgeText() {
            switch (status) {
                case QUEUED:
                case RESOLVING:
                    return "Queued";
                case DOWNLOADING:
                    return percent >= 0 ? (percent + "%") : "DL";
                case PAUSED:
                    return "Paused";
                case READY:
                    return "Ready";
                default:
                    return "";
            }
        }

        String buttonText() {
            switch (status) {
                case QUEUED:
                case RESOLVING:
                    return "Pause (Queued)";
                case DOWNLOADING:
                    if (percent >= 0) {
                        return "Pause (" + percent + "%)";
                    }
                    return "Pause (" + formatBytesShort(bytesRead) + ")";
                case PAUSED:
                    if (percent >= 0) {
                        return "Resume (" + percent + "%)";
                    }
                    return bytesRead > 0L
                            ? ("Resume (" + formatBytesShort(bytesRead) + ")")
                            : "Resume";
                case READY:
                    return isTheme ? "Apply Theme" : "Install Downloaded APK";
                default:
                    return "";
            }
        }
    }

    interface Listener {
        void onDownloadStateChanged(DownloadState state);

        /**
         * Return true if the listener handled the completion UI inline (e.g., auto-launching
         * the APK installer or applying the theme because the user is currently viewing it).
         */
        boolean onDownloadCompleted(DownloadState state);

        void onDownloadFailed(DownloadState state);
    }

    private static final class ActiveTask {
        final AtomicInteger runGen = new AtomicInteger(0);
        volatile boolean cancelled;
        volatile boolean paused;
        volatile HttpURLConnection activeConn;
        volatile String resolvedUrl;
        volatile File partFile;
        volatile DownloadState state;
        volatile StoreCatalog.AddonItem addonRef;
        volatile StoreCatalog.ThemeItem themeRef;
        volatile boolean isDirectApk;

        ActiveTask(DownloadState initial, File partFile) {
            this.state = initial;
            this.partFile = partFile;
        }
    }

    private static final int POOL_SIZE = 3;
    private static final String APKS_RELATIVE_DIR = "GlassDeck/apks";
    private static final String DISPLAY_DIR_PREFIX = "Download/GlassDeck/apks/";
    private static final long MIN_VALID_APK_BYTES = 1024L;
    private static final long PROGRESS_THROTTLE_MS = 250L;

    private static volatile StoreDownloadManager instance;

    static StoreDownloadManager getInstance(Context context) {
        StoreDownloadManager local = instance;
        if (local == null) {
            synchronized (StoreDownloadManager.class) {
                local = instance;
                if (local == null) {
                    local = new StoreDownloadManager(context.getApplicationContext());
                    instance = local;
                }
            }
        }
        return local;
    }

    private final Context appContext;
    private final ExecutorService pool = Executors.newFixedThreadPool(POOL_SIZE);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, ActiveTask> tasks = new ConcurrentHashMap<>();
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();

    private StoreDownloadManager(Context appContext) {
        this.appContext = appContext;
    }

    void addListener(Listener listener) {
        if (listener != null) listeners.add(listener);
    }

    void removeListener(Listener listener) {
        if (listener != null) listeners.remove(listener);
    }

    static String addonKey(String itemId) {
        return "addon:" + sanitizeId(itemId);
    }

    static String themeKey(String itemId) {
        return "theme:" + sanitizeId(itemId);
    }

    static String sanitizeId(String id) {
        if (id == null) return "item";
        return id.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    static File getApksDir() {
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return new File(downloads, APKS_RELATIVE_DIR);
    }

    static File getAddonApkFile(String itemId) {
        return new File(getApksDir(), sanitizeId(itemId) + ".apk");
    }

    static File getAddonPartFile(String itemId) {
        return new File(getApksDir(), sanitizeId(itemId) + ".apk.part");
    }

    static String getAddonDisplayPath(String itemId) {
        return DISPLAY_DIR_PREFIX + sanitizeId(itemId) + ".apk";
    }

    static boolean isValidApkFile(Context context, File file) {
        if (file == null || !file.isFile() || file.length() < MIN_VALID_APK_BYTES) {
            return false;
        }
        // Quick ZIP magic header check (PK\x03\x04)
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] hdr = new byte[4];
            if (fis.read(hdr) != 4) return false;
            if (hdr[0] != 0x50 || hdr[1] != 0x4B || hdr[2] != 0x03 || hdr[3] != 0x04) {
                return false;
            }
        } catch (Exception e) {
            return false;
        }
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageArchiveInfo(file.getAbsolutePath(), 0);
            return info != null && info.packageName != null && !info.packageName.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    Set<String> scanValidDownloadedAddonIds(List<StoreCatalog.AddonItem> addons) {
        Set<String> found = new HashSet<>();
        if (addons == null || addons.isEmpty()) return found;
        for (StoreCatalog.AddonItem a : addons) {
            if (a == null || a.isModule()) continue;
            File f = getAddonApkFile(a.id);
            if (isValidApkFile(appContext, f)) {
                found.add(a.id);
            }
        }
        return found;
    }

    DownloadState getAddonState(String itemId) {
        return getState(addonKey(itemId));
    }

    DownloadState getThemeState(String itemId) {
        return getState(themeKey(itemId));
    }

    private DownloadState getState(String key) {
        ActiveTask t = tasks.get(key);
        return t != null ? t.state : null;
    }

    boolean isAddonActive(String itemId) {
        DownloadState s = getAddonState(itemId);
        return s != null && s.isActive();
    }

    boolean isThemeActive(String itemId) {
        DownloadState s = getThemeState(itemId);
        return s != null && s.isActive();
    }

    // ---------------------------------------------------------------- enqueue

    void enqueueAddon(StoreCatalog.AddonItem addon) {
        if (addon == null || addon.isModule()) return;
        String key = addonKey(addon.id);
        ActiveTask existing = tasks.get(key);
        if (existing != null) {
            if (existing.state.isActive()) return;
            if (existing.state.isPaused()) {
                resume(key);
                return;
            }
        }

        File apkFile = getAddonApkFile(addon.id);
        File partFile = getAddonPartFile(addon.id);
        long existingBytes = partFile.isFile() ? partFile.length() : 0L;

        DownloadState queued = new DownloadState(
                key, addon.id, addon.name, false,
                Status.QUEUED, -1, existingBytes, -1L, null, apkFile, null, false);
        ActiveTask task = new ActiveTask(queued, partFile);
        task.addonRef = addon;
        tasks.put(key, task);
        int gen = task.runGen.incrementAndGet();
        notifyState(queued);

        pool.execute(() -> runAddonDownload(task, gen, addon, apkFile, partFile));
    }

    /**
     * Downloads a direct APK URL (used by GitHub OTA self-updater) into
     * Download/GlassDeck/apks/<fileName> with full Pause/Resume/Cancel support.
     */
    void enqueueDirectApk(String itemId, String itemName, String directUrl, String fileName) {
        if (itemId == null || directUrl == null || directUrl.isEmpty()) return;
        String key = addonKey(itemId);
        ActiveTask existing = tasks.get(key);
        if (existing != null) {
            if (existing.state.isActive()) return;
            if (existing.state.isPaused()) {
                resume(key);
                return;
            }
        }

        String safeFile = (fileName != null && !fileName.isEmpty())
                ? fileName.replaceAll("[^a-zA-Z0-9._-]", "_")
                : (sanitizeId(itemId) + ".apk");
        if (!safeFile.toLowerCase(Locale.US).endsWith(".apk")) {
            safeFile += ".apk";
        }
        File apkFile = new File(getApksDir(), safeFile);
        File partFile = new File(getApksDir(), safeFile + ".part");
        long existingBytes = partFile.isFile() ? partFile.length() : 0L;

        DownloadState queued = new DownloadState(
                key, itemId, itemName != null ? itemName : itemId, false,
                Status.QUEUED, -1, existingBytes, -1L, null, apkFile, null, false);
        ActiveTask task = new ActiveTask(queued, partFile);
        task.resolvedUrl = directUrl;
        task.isDirectApk = true;
        tasks.put(key, task);
        int gen = task.runGen.incrementAndGet();
        notifyState(queued);

        pool.execute(() -> runDirectApkDownload(task, gen, apkFile, partFile));
    }

    void enqueueTheme(StoreCatalog.ThemeItem theme) {
        if (theme == null || theme.isResetDefault()) return;
        String key = themeKey(theme.id);
        ActiveTask existing = tasks.get(key);
        if (existing != null) {
            if (existing.state.isActive()) return;
            if (existing.state.isPaused()) {
                resume(key);
                return;
            }
        }

        File wpFile = StoreCatalog.getThemeWallpaperFile(appContext, theme.id);
        File dir = wpFile.getParentFile();
        File partFile = new File(dir, wpFile.getName() + ".part");
        long existingBytes = partFile.isFile() ? partFile.length() : 0L;

        DownloadState queued = new DownloadState(
                key, theme.id, theme.name, true,
                Status.QUEUED, -1, existingBytes, -1L, null, wpFile, theme, false);
        ActiveTask task = new ActiveTask(queued, partFile);
        task.themeRef = theme;
        tasks.put(key, task);
        int gen = task.runGen.incrementAndGet();
        notifyState(queued);

        pool.execute(() -> runThemeDownload(task, gen, theme, wpFile, partFile));
    }

    // ---------------------------------------------------------------- pause / resume / cancel

    void pauseAddon(String itemId) {
        pause(addonKey(itemId));
    }

    void pauseTheme(String itemId) {
        pause(themeKey(itemId));
    }

    void pause(String itemIdOrKey) {
        ActiveTask task = findTask(itemIdOrKey);
        if (task == null) return;
        DownloadState prev = task.state;
        if (!prev.isActive()) return;

        task.paused = true;
        task.runGen.incrementAndGet(); // invalidate in-flight worker so it exits cleanly

        HttpURLConnection conn = task.activeConn;
        task.activeConn = null;
        if (conn != null) {
            disconnectAsync(conn);
        }

        File part = task.partFile;
        long onDisk = (part != null && part.isFile()) ? part.length() : 0L;
        long savedBytes = Math.max(prev.bytesRead, onDisk);
        int pct = prev.percent;
        if (prev.bytesTotal > 0L && savedBytes >= 0L) {
            pct = (int) Math.min(99L, (savedBytes * 100L) / prev.bytesTotal);
        }

        DownloadState pausedState = new DownloadState(
                prev.key, prev.itemId, prev.itemName, prev.isTheme,
                Status.PAUSED, pct, savedBytes, prev.bytesTotal,
                null, prev.file, prev.resolvedTheme, false);
        task.state = pausedState;
        notifyState(pausedState);
    }

    void resumeAddon(StoreCatalog.AddonItem addon) {
        if (addon == null) return;
        String key = addonKey(addon.id);
        ActiveTask task = tasks.get(key);
        if (task != null) {
            task.addonRef = addon;
            if (task.state.isPaused()) {
                resume(key);
                return;
            }
            if (task.state.isActive()) return;
        }
        enqueueAddon(addon);
    }

    void resumeTheme(StoreCatalog.ThemeItem theme) {
        if (theme == null) return;
        String key = themeKey(theme.id);
        ActiveTask task = tasks.get(key);
        if (task != null) {
            task.themeRef = theme;
            if (task.state.isPaused()) {
                resume(key);
                return;
            }
            if (task.state.isActive()) return;
        }
        enqueueTheme(theme);
    }

    void resume(String itemIdOrKey) {
        ActiveTask task = findTask(itemIdOrKey);
        if (task == null) return;
        DownloadState prev = task.state;
        if (!prev.isPaused()) return;

        task.paused = false;
        task.cancelled = false;

        File part = task.partFile;
        long existingBytes = (part != null && part.isFile()) ? part.length() : 0L;
        int pct = prev.percent;
        if (prev.bytesTotal > 0L) {
            pct = (int) Math.min(99L, (existingBytes * 100L) / prev.bytesTotal);
        }

        DownloadState queued = new DownloadState(
                prev.key, prev.itemId, prev.itemName, prev.isTheme,
                Status.QUEUED, pct, existingBytes, prev.bytesTotal,
                null, prev.file, prev.resolvedTheme, false);
        task.state = queued;
        int gen = task.runGen.incrementAndGet();
        notifyState(queued);

        if (task.isDirectApk) {
            pool.execute(() -> runDirectApkDownload(task, gen, prev.file, part));
        } else if (prev.isTheme && task.themeRef != null) {
            pool.execute(() -> runThemeDownload(task, gen, task.themeRef, prev.file, part));
        } else if (task.addonRef != null) {
            pool.execute(() -> runAddonDownload(task, gen, task.addonRef, prev.file, part));
        }
    }

    void cancelAddon(String itemId) {
        cancel(addonKey(itemId));
    }

    void cancelTheme(String itemId) {
        cancel(themeKey(itemId));
    }

    private void cancel(String key) {
        ActiveTask task = tasks.get(key);
        if (task == null) return;
        task.cancelled = true;
        task.paused = false;
        task.runGen.incrementAndGet();

        HttpURLConnection conn = task.activeConn;
        task.activeConn = null;
        if (conn != null) {
            disconnectAsync(conn);
        }

        DownloadState prev = task.state;
        tasks.remove(key);
        safeDelete(task.partFile);
        if (!prev.isTheme && task.partFile == null) {
            safeDelete(getAddonPartFile(prev.itemId));
        }
        if (prev.isActiveOrPaused()) {
            DownloadState cancelled = new DownloadState(
                    key, prev.itemId, prev.itemName, prev.isTheme,
                    Status.CANCELLED, -1, 0L, -1L, null, prev.file, prev.resolvedTheme, false);
            task.state = cancelled;
            notifyState(cancelled);
        }
    }

    boolean deleteAddonApk(String itemId) {
        String key = addonKey(itemId);
        cancel(key);
        tasks.remove(key);
        File apk = getAddonApkFile(itemId);
        File part = getAddonPartFile(itemId);
        safeDelete(part);
        return apk.exists() && apk.delete();
    }

    void clearThemeReady(String itemId) {
        String key = themeKey(itemId);
        ActiveTask t = tasks.get(key);
        if (t != null && !t.state.isActiveOrPaused()) {
            tasks.remove(key);
        }
    }

    void clearAddonReady(String itemId) {
        String key = addonKey(itemId);
        ActiveTask t = tasks.get(key);
        if (t != null && !t.state.isActiveOrPaused()) {
            tasks.remove(key);
        }
    }

    private ActiveTask findTask(String itemIdOrKey) {
        if (itemIdOrKey == null) return null;
        ActiveTask direct = tasks.get(itemIdOrKey);
        if (direct != null) return direct;
        ActiveTask addon = tasks.get(addonKey(itemIdOrKey));
        if (addon != null) return addon;
        return tasks.get(themeKey(itemIdOrKey));
    }

    // ---------------------------------------------------------------- workers

    private void runAddonDownload(ActiveTask task, int myGen, StoreCatalog.AddonItem addon,
                                  File apkFile, File partFile) {
        try {
            if (isStopped(task, myGen)) return;
            String url = task.resolvedUrl;
            if (url == null || url.isEmpty()) {
                DownloadState prev = task.state;
                updateState(task, myGen, Status.RESOLVING, prev.percent, prev.bytesRead,
                        prev.bytesTotal, null, apkFile, null, false);
                url = StoreCatalog.resolveLatestApkUrl(addon);
                if (isStopped(task, myGen)) return;
                if (url == null || url.isEmpty()) {
                    throw new IOException("No APK release URL found");
                }
                task.resolvedUrl = url;
            }

            File dir = apkFile.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) {
                throw new IOException("Cannot create Download/GlassDeck/apks folder");
            }

            boolean completed = downloadWithPartFile(task, myGen, url, partFile, apkFile, null);
            if (!completed || isStopped(task, myGen)) {
                if (task.cancelled && !task.paused) safeDelete(partFile);
                return;
            }

            if (!isValidApkFile(appContext, apkFile)) {
                safeDelete(apkFile);
                throw new IOException("Downloaded file is not a valid APK");
            }

            DownloadState ready = new DownloadState(
                    task.state.key, addon.id, addon.name, false,
                    Status.READY, 100, apkFile.length(), apkFile.length(),
                    null, apkFile, null, false);
            task.state = ready;
            notifyCompleted(ready);
        } catch (Exception e) {
            if (task.paused || myGen != task.runGen.get()) return;
            safeDelete(partFile);
            if (task.cancelled) return;
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
            DownloadState failed = new DownloadState(
                    task.state.key, addon.id, addon.name, false,
                    Status.FAILED, -1, 0L, -1L, msg, apkFile, null, false);
            task.state = failed;
            tasks.remove(task.state.key);
            notifyFailed(failed);
        }
    }

    private void runDirectApkDownload(ActiveTask task, int myGen, File apkFile, File partFile) {
        try {
            if (isStopped(task, myGen)) return;
            String url = task.resolvedUrl;
            if (url == null || url.isEmpty()) {
                throw new IOException("Empty download URL");
            }

            File dir = apkFile.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) {
                throw new IOException("Cannot create Download/GlassDeck/apks folder");
            }

            boolean completed = downloadWithPartFile(task, myGen, url, partFile, apkFile, null);
            if (!completed || isStopped(task, myGen)) {
                if (task.cancelled && !task.paused) safeDelete(partFile);
                return;
            }

            if (!isValidApkFile(appContext, apkFile)) {
                safeDelete(apkFile);
                throw new IOException("Downloaded file is not a valid APK");
            }

            DownloadState ready = new DownloadState(
                    task.state.key, task.state.itemId, task.state.itemName, false,
                    Status.READY, 100, apkFile.length(), apkFile.length(),
                    null, apkFile, null, false);
            task.state = ready;
            notifyCompleted(ready);
        } catch (Exception e) {
            if (task.paused || myGen != task.runGen.get()) return;
            safeDelete(partFile);
            if (task.cancelled) return;
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
            DownloadState failed = new DownloadState(
                    task.state.key, task.state.itemId, task.state.itemName, false,
                    Status.FAILED, -1, 0L, -1L, msg, apkFile, null, false);
            task.state = failed;
            tasks.remove(task.state.key);
            notifyFailed(failed);
        }
    }

    private void runThemeDownload(ActiveTask task, int myGen, StoreCatalog.ThemeItem theme,
                                  File wpFile, File partFile) {
        try {
            if (isStopped(task, myGen)) return;
            StoreCatalog.ThemeItem resolved = task.state.resolvedTheme;
            if (resolved == null || task.resolvedUrl == null || task.resolvedUrl.isEmpty()) {
                DownloadState prev = task.state;
                updateState(task, myGen, Status.RESOLVING, prev.percent, prev.bytesRead,
                        prev.bytesTotal, null, wpFile, theme, false);
                resolved = StoreCatalog.fetchAndSaveThemeConfig(appContext, theme);
                if (isStopped(task, myGen)) return;
            }

            boolean hasWallpaper = false;
            if (resolved.wallpaperDisabled) {
                safeDelete(wpFile);
                safeDelete(partFile);
            } else {
                File dir = wpFile.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                String primaryUrl = (task.resolvedUrl != null && !task.resolvedUrl.isEmpty())
                        ? task.resolvedUrl
                        : ((resolved.wallpaperUrl != null && !resolved.wallpaperUrl.isEmpty())
                        ? resolved.wallpaperUrl
                        : ("https://raw.githubusercontent.com/Gathin23/cleanyourtv/main/themes/"
                        + resolved.id + "/wallpaper.jpg"));
                task.resolvedUrl = primaryUrl;

                try {
                    boolean done = downloadWithPartFile(task, myGen, primaryUrl, partFile, wpFile, resolved);
                    if (isStopped(task, myGen)) return;
                    hasWallpaper = done && wpFile.isFile() && wpFile.length() > 0L;
                } catch (Exception ignored) {
                    if (isStopped(task, myGen)) return;
                    safeDelete(partFile);
                }

                if (!hasWallpaper && !isStopped(task, myGen)) {
                    String folderUrl = StoreCatalog.resolveFirstWallpaperInFolder(resolved.id);
                    if (folderUrl != null && !folderUrl.isEmpty() && !isStopped(task, myGen)) {
                        task.resolvedUrl = folderUrl;
                        try {
                            boolean done = downloadWithPartFile(task, myGen, folderUrl, partFile, wpFile, resolved);
                            if (isStopped(task, myGen)) return;
                            hasWallpaper = done && wpFile.isFile() && wpFile.length() > 0L;
                        } catch (Exception ignored) {
                            if (isStopped(task, myGen)) return;
                            safeDelete(partFile);
                        }
                    }
                }

                if (!hasWallpaper && wpFile.isFile() && wpFile.length() > 0L) {
                    hasWallpaper = true;
                }
            }

            if (isStopped(task, myGen)) return;

            DownloadState ready = new DownloadState(
                    task.state.key, resolved.id, resolved.name, true,
                    Status.READY, 100, hasWallpaper ? wpFile.length() : 0L,
                    hasWallpaper ? wpFile.length() : 0L,
                    null, wpFile, resolved, hasWallpaper);
            task.state = ready;
            notifyCompleted(ready);
        } catch (Exception e) {
            if (task.paused || myGen != task.runGen.get()) return;
            if (task.cancelled) return;
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
            DownloadState failed = new DownloadState(
                    task.state.key, theme.id, theme.name, true,
                    Status.FAILED, -1, 0L, -1L, msg, wpFile, theme, false);
            task.state = failed;
            tasks.remove(task.state.key);
            notifyFailed(failed);
        }
    }

    /**
     * Streams urlStr to partFile and atomically renames to destFile on completion.
     * Supports resuming an existing partFile with HTTP Range: bytes=<size>-.
     * Returns true when finished completely, false if paused/cancelled/superseded.
     */
    private boolean downloadWithPartFile(ActiveTask task, int myGen, String urlStr,
                                         File partFile, File destFile,
                                         StoreCatalog.ThemeItem resolvedTheme) throws IOException {
        if (urlStr == null || urlStr.isEmpty()) {
            throw new IOException("Empty download URL");
        }
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create download folder");
        }

        long resumeFrom = partFile.isFile() ? partFile.length() : 0L;
        boolean retriedFromZero = false;

        while (true) {
            if (isStopped(task, myGen)) return false;

            HttpURLConnection conn = StoreCatalog.openWithRedirects(
                    urlStr, null, resumeFrom > 0L ? resumeFrom : -1L);
            task.activeConn = conn;
            try {
                if (isStopped(task, myGen)) return false;

                int code = conn.getResponseCode();
                if (code == 416 && resumeFrom > 0L && !retriedFromZero) {
                    // Server says range is invalid — delete .part and restart from byte 0
                    retriedFromZero = true;
                    safeDelete(partFile);
                    resumeFrom = 0L;
                    continue;
                }

                boolean append;
                long total;
                long read;

                if (code == HttpURLConnection.HTTP_PARTIAL && resumeFrom > 0L) {
                    append = true;
                    read = resumeFrom;
                    total = parseContentRangeTotal(conn.getHeaderField("Content-Range"));
                    if (total <= 0L) {
                        long remain = conn.getContentLengthLong();
                        total = remain > 0L ? (resumeFrom + remain) : -1L;
                    }
                } else if (code == HttpURLConnection.HTTP_OK) {
                    append = false;
                    read = 0L;
                    total = conn.getContentLengthLong();
                    if (resumeFrom > 0L) {
                        // Server ignored Range header — truncate/restart from byte 0
                        safeDelete(partFile);
                    }
                } else {
                    throw new IOException("HTTP " + code);
                }

                int initPct = total > 0L ? (int) Math.min(99L, (read * 100L) / total) : -1;
                updateState(task, myGen, Status.DOWNLOADING, initPct, read, total,
                        null, destFile, resolvedTheme, false);

                int lastPct = initPct;
                long lastNotifyMs = SystemClock.uptimeMillis();

                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream out = new FileOutputStream(partFile, append)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (isStopped(task, myGen)) {
                            out.flush();
                            if (task.cancelled && !task.paused && myGen == task.runGen.get()) {
                                safeDelete(partFile);
                            }
                            return false;
                        }
                        out.write(buf, 0, n);
                        read += n;

                        int pct = total > 0L ? (int) Math.min(100L, (read * 100L) / total) : -1;
                        long now = SystemClock.uptimeMillis();
                        if ((pct >= 0 && pct != lastPct)
                                || (pct < 0 && now - lastNotifyMs >= PROGRESS_THROTTLE_MS)) {
                            lastPct = pct;
                            lastNotifyMs = now;
                            updateState(task, myGen, Status.DOWNLOADING, pct, read, total,
                                    null, destFile, resolvedTheme, false);
                        }
                    }
                    out.flush();
                    try {
                        out.getFD().sync();
                    } catch (Exception ignored) {
                    }
                } catch (IOException ioe) {
                    if (isStopped(task, myGen)) {
                        if (task.cancelled && !task.paused && myGen == task.runGen.get()) {
                            safeDelete(partFile);
                        }
                        return false;
                    }
                    throw ioe;
                }

                if (isStopped(task, myGen)) {
                    if (task.cancelled && !task.paused && myGen == task.runGen.get()) {
                        safeDelete(partFile);
                    }
                    return false;
                }

                if (!partFile.renameTo(destFile)) {
                    if (destFile.exists() && !destFile.delete()) {
                        safeDelete(partFile);
                        throw new IOException("Could not replace existing file");
                    }
                    if (!partFile.renameTo(destFile)) {
                        safeDelete(partFile);
                        throw new IOException("Could not finalize downloaded file");
                    }
                }
                return true;
            } finally {
                if (task.activeConn == conn) {
                    task.activeConn = null;
                }
                conn.disconnect();
            }
        }
    }

    private static long parseContentRangeTotal(String header) {
        if (header == null || header.isEmpty()) return -1L;
        int slash = header.lastIndexOf('/');
        if (slash < 0 || slash >= header.length() - 1) return -1L;
        String totalStr = header.substring(slash + 1).trim();
        if ("*".equals(totalStr)) return -1L;
        try {
            return Long.parseLong(totalStr);
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static boolean isStopped(ActiveTask task, int myGen) {
        return task.cancelled || task.paused || myGen != task.runGen.get();
    }

    private static void disconnectAsync(HttpURLConnection conn) {
        Thread t = new Thread(() -> {
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }, "glassdeck-dl-abort");
        t.setDaemon(true);
        t.start();
    }

    private static String formatBytesShort(long bytes) {
        long kb = Math.max(1L, bytes / 1024L);
        return kb >= 1024L
                ? String.format(Locale.US, "%.1f MB", kb / 1024f)
                : (kb + " KB");
    }

    // ---------------------------------------------------------------- notifications

    private void updateState(ActiveTask task, int myGen, Status status, int percent, long read, long total,
                             String error, File file, StoreCatalog.ThemeItem resolvedTheme,
                             boolean hasWallpaper) {
        if (isStopped(task, myGen)) return;
        DownloadState next = new DownloadState(
                task.state.key, task.state.itemId, task.state.itemName, task.state.isTheme,
                status, percent, read, total, error, file, resolvedTheme, hasWallpaper);
        task.state = next;
        notifyState(next);
    }

    private void notifyState(DownloadState state) {
        main.post(() -> {
            for (Listener l : listeners) {
                l.onDownloadStateChanged(state);
            }
        });
    }

    private void notifyCompleted(DownloadState state) {
        main.post(() -> {
            boolean handledInline = false;
            for (Listener l : listeners) {
                if (l.onDownloadCompleted(state)) {
                    handledInline = true;
                }
            }
            if (!handledInline) {
                String msg = state.isTheme
                        ? (state.itemName + " ready to apply in Store")
                        : (state.itemName + " ready to install in Store");
                Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void notifyFailed(DownloadState state) {
        main.post(() -> {
            for (Listener l : listeners) {
                l.onDownloadFailed(state);
            }
            Toast.makeText(appContext,
                    "Download failed: " + state.itemName
                            + (state.error != null ? (" (" + state.error + ")") : ""),
                    Toast.LENGTH_LONG).show();
        });
    }

    private static void safeDelete(File f) {
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
