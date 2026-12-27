package com.ivantrj.glasslauncher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.os.Handler;
import android.os.StatFs;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * RAM Booster & Internal Storage Cleaner backend for GlassDeck.
 *
 * All operations execute off the UI thread and deliver results on the provided Handler.
 * Never kills GlassDeck itself or critical Fire OS / Android system packages.
 */
final class SystemToolsManager {

    static final String MOD_RAM_CLEANER = "mod_ram_cleaner";

    static final String CAT_APKS = "Store APKs & Temp";
    static final String CAT_DOWNLOADS = "Downloads";
    static final String CAT_MEDIA = "Pictures / Movies / DCIM";
    static final String CAT_CACHE = "GlassDeck Cache";

    private static final long RAM_REMEASURE_DELAY_MS = 400L;
    private static final int MAX_LISTED_FILES = 120;

    private static final Set<String> EXCLUDED_PACKAGES = new HashSet<>(Arrays.asList(
            "io.github.aizenindex.glassdeck",
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.bluetooth",
            "com.android.shell",
            "com.android.inputmethod.latin",
            "com.android.networkstack",
            "com.android.keychain",
            "com.android.phone",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.amazon.tv.launcher",
            "com.amazon.tv.settings.v2",
            "com.amazon.tv.settings.core",
            "com.amazon.tv.settings",
            "com.amazon.tv.ime",
            "com.amazon.tv.keyguard",
            "com.amazon.tv.notificationcenter",
            "com.amazon.device.services",
            "com.amazon.device.settings",
            "com.amazon.whisperlink.core.android",
            "com.amazon.whisperplay.service.install",
            "com.amazon.imp",
            "com.amazon.dcp",
            "com.amazon.tcomm",
            "com.amazon.fireos.sdk",
            "com.amazon.tv.equipmentcontrol"
    ));

    static final class RamCleanResult {
        final int clearedApps;
        final long freedBytes;
        final long freeBytes;
        final long totalBytes;
        final String summary;

        RamCleanResult(int clearedApps, long freedBytes, long freeBytes, long totalBytes) {
            this.clearedApps = clearedApps;
            this.freedBytes = Math.max(0L, freedBytes);
            this.freeBytes = Math.max(0L, freeBytes);
            this.totalBytes = Math.max(1L, totalBytes);
            long freedMb = Math.round(this.freedBytes / (1024f * 1024f));
            long freeMb = Math.round(this.freeBytes / (1024f * 1024f));
            this.summary = "Cleared " + clearedApps + " background apps \u2022 Freed "
                    + freedMb + " MB \u2022 " + freeMb + " MB free";
        }
    }

    interface RamCleanCallback {
        void onComplete(RamCleanResult result);
    }

    static final class StorageStats {
        final long totalBytes;
        final long freeBytes;
        final long usedBytes;
        final int usedPct;

        StorageStats(long totalBytes, long freeBytes) {
            this.totalBytes = Math.max(1L, totalBytes);
            this.freeBytes = Math.max(0L, Math.min(this.totalBytes, freeBytes));
            this.usedBytes = Math.max(0L, this.totalBytes - this.freeBytes);
            this.usedPct = (int) Math.min(100, Math.round((this.usedBytes * 100.0) / this.totalBytes));
        }
    }

    static final class CleanableFile {
        final File file;
        final String name;
        final String category;
        final String displayPath;
        final long sizeBytes;
        final long lastModified;

        CleanableFile(File file, String category, String displayPath) {
            this.file = file;
            this.name = file.getName();
            this.category = category;
            this.displayPath = displayPath;
            this.sizeBytes = Math.max(0L, file.length());
            this.lastModified = file.lastModified();
        }
    }

    static final class CategorySummary {
        final String name;
        long totalBytes;
        int fileCount;

        CategorySummary(String name) {
            this.name = name;
        }
    }

    static final class StorageScanResult {
        final StorageStats stats;
        final List<CategorySummary> categories;
        final List<CleanableFile> files;
        final long totalCleanableBytes;
        final long apkBytes;
        final int apkCount;
        final long cacheBytes;
        final int cacheCount;

        StorageScanResult(StorageStats stats, List<CategorySummary> categories,
                          List<CleanableFile> files, long totalCleanableBytes,
                          long apkBytes, int apkCount, long cacheBytes, int cacheCount) {
            this.stats = stats;
            this.categories = categories;
            this.files = files;
            this.totalCleanableBytes = totalCleanableBytes;
            this.apkBytes = apkBytes;
            this.apkCount = apkCount;
            this.cacheBytes = cacheBytes;
            this.cacheCount = cacheCount;
        }
    }

    static final class CleanActionResult {
        final int deletedCount;
        final long freedBytes;
        final String message;

        CleanActionResult(int deletedCount, long freedBytes, String message) {
            this.deletedCount = deletedCount;
            this.freedBytes = Math.max(0L, freedBytes);
            this.message = message;
        }
    }

    // ---------------------------------------------------------------- RAM Booster

    static void cleanRam(Context context, Handler main, RamCleanCallback callback) {
        final Context app = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            PackageManager pm = app.getPackageManager();
            String selfPkg = app.getPackageName();

            long beforeAvail = 0L;
            long totalMem = 1L;
            if (am != null) {
                ActivityManager.MemoryInfo before = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(before);
                beforeAvail = Math.max(0L, before.availMem);
                totalMem = Math.max(1L, before.totalMem);
            }

            Set<String> targets = new HashSet<>();

            // 1. Running app processes visible to us
            if (am != null) {
                try {
                    List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                    if (procs != null) {
                        for (ActivityManager.RunningAppProcessInfo p : procs) {
                            if (p == null || p.pkgList == null) continue;
                            if (p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                                continue;
                            }
                            for (String pkg : p.pkgList) {
                                if (!isExcludedPackage(pkg, selfPkg)) {
                                    targets.add(pkg);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            // 2. Active (non-stopped, non-persistent) user-installed packages
            if (pm != null) {
                try {
                    List<PackageInfo> installed = pm.getInstalledPackages(0);
                    if (installed != null) {
                        for (PackageInfo pi : installed) {
                            if (pi == null || pi.applicationInfo == null) continue;
                            ApplicationInfo ai = pi.applicationInfo;
                            String pkg = pi.packageName;
                            if (isExcludedPackage(pkg, selfPkg)) continue;
                            boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                            boolean isUpdatedSystem = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                            boolean isPersistent = (ai.flags & ApplicationInfo.FLAG_PERSISTENT) != 0;
                            boolean isStopped = (ai.flags & ApplicationInfo.FLAG_STOPPED) != 0;
                            if (isPersistent || isStopped) continue;
                            if (!isSystem || isUpdatedSystem) {
                                targets.add(pkg);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            int cleared = 0;
            if (am != null) {
                for (String pkg : targets) {
                    try {
                        am.killBackgroundProcesses(pkg);
                        cleared++;
                    } catch (Throwable ignored) {
                    }
                }
            }

            final int finalCleared = cleared;
            final long finalBefore = beforeAvail;
            final long finalTotal = totalMem;

            main.postDelayed(() -> {
                long afterAvail = finalBefore;
                long total = finalTotal;
                try {
                    ActivityManager am2 = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                    if (am2 != null) {
                        ActivityManager.MemoryInfo after = new ActivityManager.MemoryInfo();
                        am2.getMemoryInfo(after);
                        afterAvail = Math.max(0L, after.availMem);
                        total = Math.max(1L, after.totalMem);
                    }
                } catch (Throwable ignored) {
                }
                long freed = Math.max(0L, afterAvail - finalBefore);
                if (callback != null) {
                    callback.onComplete(new RamCleanResult(finalCleared, freed, afterAvail, total));
                }
            }, RAM_REMEASURE_DELAY_MS);
        }, "glassdeck-ram-clean");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean isExcludedPackage(String pkg, String selfPkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.equals(selfPkg)) return true;
        if (EXCLUDED_PACKAGES.contains(pkg)) return true;
        if (pkg.startsWith("com.android.providers.")) return true;
        if (pkg.startsWith("com.android.internal.")) return true;
        if (pkg.startsWith("com.amazon.tv.settings")) return true;
        if (pkg.startsWith("com.amazon.whisperlink")) return true;
        return false;
    }

    // ---------------------------------------------------------------- Internal Storage Cleaner

    static StorageStats readStorageStats() {
        try {
            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            return new StorageStats(stat.getTotalBytes(), stat.getAvailableBytes());
        } catch (Throwable ignored) {
            return new StorageStats(1L, 0L);
        }
    }

    static StorageScanResult scanSafeStorage(Context context) {
        StorageStats stats = readStorageStats();
        Map<String, CategorySummary> catMap = new LinkedHashMap<>();
        catMap.put(CAT_APKS, new CategorySummary(CAT_APKS));
        catMap.put(CAT_DOWNLOADS, new CategorySummary(CAT_DOWNLOADS));
        catMap.put(CAT_MEDIA, new CategorySummary(CAT_MEDIA));
        catMap.put(CAT_CACHE, new CategorySummary(CAT_CACHE));

        List<CleanableFile> allFiles = new ArrayList<>();
        Set<String> seenCanonical = new HashSet<>();

        // 1. GlassDeck downloaded APKs & leftover .part files
        File apksDir = StoreDownloadManager.getApksDir();
        scanDir(apksDir, CAT_APKS, "Download/GlassDeck/apks/", 0, 2, allFiles, seenCanonical);

        // 2. Public Download folder (deduplicated against apksDir)
        File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        scanDir(downloadsDir, CAT_DOWNLOADS, "Download/", 0, 3, allFiles, seenCanonical);

        // 3. Public Pictures / Movies / DCIM
        File picsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        File moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES);
        File dcimDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM);
        scanDir(picsDir, CAT_MEDIA, "Pictures/", 0, 3, allFiles, seenCanonical);
        scanDir(moviesDir, CAT_MEDIA, "Movies/", 0, 3, allFiles, seenCanonical);
        scanDir(dcimDir, CAT_MEDIA, "DCIM/", 0, 3, allFiles, seenCanonical);

        // 4. GlassDeck's own cache dirs
        scanDir(context.getCacheDir(), CAT_CACHE, "cache/", 0, 4, allFiles, seenCanonical);
        File extCache = context.getExternalCacheDir();
        if (extCache != null) {
            scanDir(extCache, CAT_CACHE, "extCache/", 0, 4, allFiles, seenCanonical);
        }

        long totalBytes = 0L;
        long apkBytes = 0L;
        int apkCount = 0;
        long cacheBytes = 0L;
        int cacheCount = 0;

        for (CleanableFile cf : allFiles) {
            CategorySummary cs = catMap.get(cf.category);
            if (cs != null) {
                cs.totalBytes += cf.sizeBytes;
                cs.fileCount++;
            }
            totalBytes += cf.sizeBytes;
            if (CAT_APKS.equals(cf.category)) {
                apkBytes += cf.sizeBytes;
                apkCount++;
            } else if (CAT_CACHE.equals(cf.category)) {
                cacheBytes += cf.sizeBytes;
                cacheCount++;
            }
        }

        Collections.sort(allFiles, (a, b) -> Long.compare(b.sizeBytes, a.sizeBytes));
        List<CleanableFile> trimmed = allFiles.size() > MAX_LISTED_FILES
                ? new ArrayList<>(allFiles.subList(0, MAX_LISTED_FILES))
                : allFiles;

        return new StorageScanResult(
                stats,
                new ArrayList<>(catMap.values()),
                trimmed,
                totalBytes,
                apkBytes,
                apkCount,
                cacheBytes,
                cacheCount
        );
    }

    private static void scanDir(File dir, String category, String prefix, int depth, int maxDepth,
                                List<CleanableFile> out, Set<String> seen) {
        if (dir == null || !dir.isDirectory() || depth > maxDepth) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f == null || f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                scanDir(f, category, prefix + f.getName() + "/", depth + 1, maxDepth, out, seen);
            } else if (f.isFile()) {
                String key;
                try {
                    key = f.getCanonicalPath();
                } catch (IOException e) {
                    key = f.getAbsolutePath();
                }
                if (seen.add(key)) {
                    out.add(new CleanableFile(f, category, prefix + f.getName()));
                }
            }
        }
    }

    static CleanActionResult deleteSingleFile(Context context, CleanableFile cf) {
        if (cf == null || cf.file == null || !cf.file.exists()) {
            return new CleanActionResult(0, 0L, "File already removed");
        }
        long size = Math.max(0L, cf.file.length());
        boolean deleted = cf.file.delete();
        if (deleted) {
            // Keep StoreDownloadManager synced if an addon APK or .part was removed
            if (CAT_APKS.equals(cf.category)) {
                String name = cf.file.getName();
                if (name.endsWith(".apk.part")) {
                    String id = name.substring(0, name.length() - ".apk.part".length());
                    StoreDownloadManager.getInstance(context).cancelAddon(id);
                } else if (name.endsWith(".apk")) {
                    String id = name.substring(0, name.length() - ".apk".length());
                    StoreDownloadManager.getInstance(context).clearAddonReady(id);
                }
            }
            return new CleanActionResult(1, size, "Deleted " + cf.name + " (" + formatSize(size) + ")");
        }
        return new CleanActionResult(0, 0L, "Could not delete " + cf.name);
    }

    static CleanActionResult deleteAllDownloadedApks(Context context) {
        File dir = StoreDownloadManager.getApksDir();
        if (!dir.isDirectory()) {
            return new CleanActionResult(0, 0L, "No downloaded APKs found");
        }
        int[] stats = new int[1];
        long[] bytes = new long[1];
        deleteDirContents(dir, stats, bytes, false);
        return new CleanActionResult(stats[0], bytes[0],
                stats[0] > 0
                        ? ("Deleted " + stats[0] + " APK files \u2022 Freed " + formatSize(bytes[0]))
                        : "No downloaded APKs to delete");
    }

    static CleanActionResult clearGlassDeckCache(Context context) {
        int[] stats = new int[1];
        long[] bytes = new long[1];
        deleteDirContents(context.getCacheDir(), stats, bytes, false);
        File extCache = context.getExternalCacheDir();
        if (extCache != null) {
            deleteDirContents(extCache, stats, bytes, false);
        }
        return new CleanActionResult(stats[0], bytes[0],
                stats[0] > 0
                        ? ("Cleared cache \u2022 Freed " + formatSize(bytes[0]))
                        : "GlassDeck cache is already empty");
    }

    private static void deleteDirContents(File dir, int[] deletedCount, long[] freedBytes, boolean deleteSelf) {
        if (dir == null || !dir.exists()) return;
        if (dir.isDirectory()) {
            File[] children = dir.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteDirContents(child, deletedCount, freedBytes, true);
                }
            }
        }
        if (deleteSelf) {
            long len = dir.isFile() ? Math.max(0L, dir.length()) : 0L;
            if (dir.delete()) {
                if (len > 0L) freedBytes[0] += len;
                deletedCount[0]++;
            }
        }
    }

    static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024f * 1024f * 1024f));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
        }
        if (bytes >= 1024L) {
            return Math.round(bytes / 1024f) + " KB";
        }
        return bytes + " B";
    }

    private SystemToolsManager() {}
}
