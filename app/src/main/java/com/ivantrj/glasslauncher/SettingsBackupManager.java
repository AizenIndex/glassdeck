package com.ivantrj.glasslauncher;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Atomic JSON backup & restore for all GlassDeck SharedPreferences.
 *
 * Stored at public Downloads/GlassDeck/glassdeck-backup.json so backups
 * survive app uninstalls and reinstalls on Fire OS 7 (Android 9) and Android 10+.
 */
final class SettingsBackupManager {

    static final int BACKUP_VERSION = 1;
    static final String BACKUP_APP = "GlassDeck";
    static final String BACKUP_DIR_NAME = "GlassDeck";
    static final String BACKUP_FILE_NAME = "glassdeck-backup.json";
    static final String DISPLAY_PATH = "Download/GlassDeck/glassdeck-backup.json";

    private static final String TYPE_STR = "str";
    private static final String TYPE_INT = "int";
    private static final String TYPE_LONG = "long";
    private static final String TYPE_FLOAT = "float";
    private static final String TYPE_BOOL = "bool";
    private static final String TYPE_SET = "set";

    private static final String[] KNOWN_PREF_NAMES = new String[] {
            LauncherPrefs.PREFS_NAME,
            "focus"
    };

    static final class Result {
        final boolean success;
        final String message;
        final int count;
        final File file;
        final long timestamp;

        Result(boolean success, String message, int count, File file, long timestamp) {
            this.success = success;
            this.message = message;
            this.count = count;
            this.file = file;
            this.timestamp = timestamp;
        }
    }

    private static final class TypedValue {
        final String type;
        final Object value;

        TypedValue(String type, Object value) {
            this.type = type;
            this.value = value;
        }
    }

    static File getBackupDir() {
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return new File(downloads, BACKUP_DIR_NAME);
    }

    static File getBackupFile() {
        return new File(getBackupDir(), BACKUP_FILE_NAME);
    }

    static boolean hasStoragePermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        boolean readOk = context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            boolean writeOk = context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
            return readOk && writeOk;
        }
        return readOk;
    }

    static String[] requiredStoragePermissions() {
        return new String[] {
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
        };
    }

    static boolean backupExists() {
        File f = getBackupFile();
        return f.isFile() && f.length() > 0;
    }

    /**
     * Returns formatted date/time if glassdeck-backup.json exists, or "No backup found yet".
     */
    static String getLastBackupInfo() {
        File f = getBackupFile();
        if (!f.isFile() || f.length() == 0) {
            return "No backup found yet";
        }
        long ts = f.lastModified();
        try {
            String raw = readFileUtf8(f);
            JSONObject root = new JSONObject(raw);
            long jsonTs = root.optLong("timestamp", 0L);
            if (jsonTs > 0L) {
                ts = jsonTs;
            }
        } catch (Exception ignored) {
            // Fall back to file lastModified timestamp
        }
        return formatTimestamp(ts);
    }

    static String formatTimestamp(long timestampMs) {
        if (timestampMs <= 0L) {
            return "Unknown date";
        }
        return new SimpleDateFormat("MMM d, yyyy 'at' h:mm a", Locale.getDefault())
                .format(new Date(timestampMs));
    }

    /**
     * Discovers all SharedPreferences files used by GlassDeck.
     */
    static List<String> discoverPrefNames(Context context) {
        Set<String> names = new LinkedHashSet<>();
        Collections.addAll(names, KNOWN_PREF_NAMES);

        File sharedPrefsDir = resolveSharedPrefsDir(context);
        if (sharedPrefsDir != null && sharedPrefsDir.isDirectory()) {
            File[] files = sharedPrefsDir.listFiles();
            if (files != null) {
                List<String> found = new ArrayList<>();
                for (File f : files) {
                    if (f == null || !f.isFile()) continue;
                    String fileName = f.getName();
                    if (fileName.startsWith(".") || !fileName.endsWith(".xml")) continue;
                    String prefName = fileName.substring(0, fileName.length() - 4);
                    if (!prefName.isEmpty()) {
                        found.add(prefName);
                    }
                }
                Collections.sort(found);
                names.addAll(found);
            }
        }
        return new ArrayList<>(names);
    }

    private static File resolveSharedPrefsDir(Context context) {
        try {
            String dataDir = context.getApplicationInfo().dataDir;
            if (dataDir != null && !dataDir.isEmpty()) {
                return new File(dataDir, "shared_prefs");
            }
        } catch (Exception ignored) {
        }
        try {
            File filesDir = context.getFilesDir();
            if (filesDir != null && filesDir.getParentFile() != null) {
                return new File(filesDir.getParentFile(), "shared_prefs");
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Serializes all GlassDeck SharedPreferences to Download/GlassDeck/glassdeck-backup.json
     * atomically (write temp file -> sync -> rename).
     */
    static Result backup(Context context) {
        File dir = getBackupDir();
        File target = new File(dir, BACKUP_FILE_NAME);
        File temp = new File(dir, BACKUP_FILE_NAME + ".tmp");
        long now = System.currentTimeMillis();

        try {
            if (!dir.exists() && !dir.mkdirs()) {
                return new Result(false, "Could not create " + DISPLAY_PATH, 0, target, 0L);
            }
            if (!dir.isDirectory()) {
                return new Result(false, "Backup path is not a directory", 0, target, 0L);
            }

            JSONObject prefsRoot = new JSONObject();
            int totalKeys = 0;

            List<String> prefNames = discoverPrefNames(context);
            for (String prefName : prefNames) {
                SharedPreferences sp = context.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                Map<String, ?> all = sp.getAll();
                if (all == null) continue;

                TreeMap<String, Object> sorted = new TreeMap<>(all);
                JSONObject prefObj = new JSONObject();
                for (Map.Entry<String, ?> entry : sorted.entrySet()) {
                    String key = entry.getKey();
                    Object val = entry.getValue();
                    if (key == null || val == null) continue;

                    JSONObject encoded = encodeValue(val);
                    if (encoded == null) continue;

                    prefObj.put(key, encoded);
                    totalKeys++;
                }
                prefsRoot.put(prefName, prefObj);
            }

            JSONObject root = new JSONObject();
            root.put("version", BACKUP_VERSION);
            root.put("app", BACKUP_APP);
            root.put("timestamp", now);
            root.put("prefs", prefsRoot);

            byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);
            writeAtomically(bytes, temp, target);

            return new Result(true,
                    "Settings backed up to " + DISPLAY_PATH,
                    totalKeys, target, now);
        } catch (Exception e) {
            if (temp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
            String err = e.getMessage();
            return new Result(false,
                    "Backup failed: " + (err != null && !err.isEmpty() ? err : e.getClass().getSimpleName()),
                    0, target, 0L);
        }
    }

    /**
     * Reads, validates, and restores all saved SharedPreferences from glassdeck-backup.json
     * using exact original types and synchronous commit().
     */
    static Result restore(Context context) {
        File file = getBackupFile();
        if (!file.isFile() || file.length() == 0) {
            return new Result(false, "No backup file found at " + DISPLAY_PATH, 0, file, 0L);
        }

        try {
            String raw = readFileUtf8(file);
            JSONObject root = new JSONObject(raw);

            int version = root.optInt("version", -1);
            if (version != BACKUP_VERSION) {
                return new Result(false,
                        "Unsupported backup version: " + version, 0, file, 0L);
            }
            String app = root.optString("app", "");
            if (!BACKUP_APP.equals(app)) {
                return new Result(false,
                        "Invalid backup file (unexpected app: " + app + ")", 0, file, 0L);
            }
            JSONObject prefsRoot = root.optJSONObject("prefs");
            if (prefsRoot == null) {
                return new Result(false,
                        "Invalid backup file (missing prefs section)", 0, file, 0L);
            }

            long timestamp = root.optLong("timestamp", file.lastModified());

            // Phase 1: parse and validate everything in memory before modifying any live prefs
            Map<String, Map<String, TypedValue>> parsedPrefs = new LinkedHashMap<>();
            int totalKeys = 0;

            Iterator<String> prefIt = prefsRoot.keys();
            while (prefIt.hasNext()) {
                String prefName = prefIt.next();
                if (prefName == null || prefName.isEmpty()) {
                    return new Result(false, "Invalid backup file (empty preference name)", 0, file, 0L);
                }
                JSONObject prefObj = prefsRoot.optJSONObject(prefName);
                if (prefObj == null) {
                    return new Result(false,
                            "Invalid backup file (preference '" + prefName + "' is not an object)", 0, file, 0L);
                }

                Map<String, TypedValue> entries = new LinkedHashMap<>();
                Iterator<String> keyIt = prefObj.keys();
                while (keyIt.hasNext()) {
                    String key = keyIt.next();
                    JSONObject wrapped = prefObj.optJSONObject(key);
                    if (wrapped == null) {
                        return new Result(false,
                                "Invalid backup entry for '" + prefName + "." + key + "'", 0, file, 0L);
                    }
                    TypedValue tv = decodeValue(prefName, key, wrapped);
                    entries.put(key, tv);
                    totalKeys++;
                }
                parsedPrefs.put(prefName, entries);
            }

            // Phase 2: apply all validated preferences atomically per file with commit()
            for (Map.Entry<String, Map<String, TypedValue>> prefEntry : parsedPrefs.entrySet()) {
                String prefName = prefEntry.getKey();
                SharedPreferences sp = context.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                SharedPreferences.Editor editor = sp.edit();
                editor.clear();

                for (Map.Entry<String, TypedValue> kv : prefEntry.getValue().entrySet()) {
                    String key = kv.getKey();
                    TypedValue tv = kv.getValue();
                    switch (tv.type) {
                        case TYPE_STR:
                            editor.putString(key, (String) tv.value);
                            break;
                        case TYPE_INT:
                            editor.putInt(key, (Integer) tv.value);
                            break;
                        case TYPE_LONG:
                            editor.putLong(key, (Long) tv.value);
                            break;
                        case TYPE_FLOAT:
                            editor.putFloat(key, (Float) tv.value);
                            break;
                        case TYPE_BOOL:
                            editor.putBoolean(key, (Boolean) tv.value);
                            break;
                        case TYPE_SET:
                            @SuppressWarnings("unchecked")
                            Set<String> set = (Set<String>) tv.value;
                            editor.putStringSet(key, new LinkedHashSet<>(set));
                            break;
                        default:
                            throw new IllegalStateException("Unexpected type: " + tv.type);
                    }
                }

                if (!editor.commit()) {
                    return new Result(false,
                            "Failed to save restored preferences (" + prefName + ")", 0, file, 0L);
                }
            }

            return new Result(true,
                    "Restored " + totalKeys + " settings from backup",
                    totalKeys, file, timestamp);
        } catch (JSONException e) {
            return new Result(false, "Backup file is corrupted or invalid JSON", 0, file, 0L);
        } catch (IllegalArgumentException e) {
            return new Result(false, "Invalid backup data: " + e.getMessage(), 0, file, 0L);
        } catch (Exception e) {
            String err = e.getMessage();
            return new Result(false,
                    "Restore failed: " + (err != null && !err.isEmpty() ? err : e.getClass().getSimpleName()),
                    0, file, 0L);
        }
    }

    private static JSONObject encodeValue(Object val) throws JSONException {
        JSONObject obj = new JSONObject();
        if (val instanceof String) {
            obj.put("t", TYPE_STR);
            obj.put("v", val);
            return obj;
        }
        if (val instanceof Integer) {
            obj.put("t", TYPE_INT);
            obj.put("v", ((Integer) val).intValue());
            return obj;
        }
        if (val instanceof Long) {
            obj.put("t", TYPE_LONG);
            obj.put("v", ((Long) val).longValue());
            return obj;
        }
        if (val instanceof Float) {
            float f = (Float) val;
            if (Float.isNaN(f) || Float.isInfinite(f)) {
                return null;
            }
            obj.put("t", TYPE_FLOAT);
            obj.put("v", (double) f);
            return obj;
        }
        if (val instanceof Boolean) {
            obj.put("t", TYPE_BOOL);
            obj.put("v", ((Boolean) val).booleanValue());
            return obj;
        }
        if (val instanceof Set<?>) {
            List<String> items = new ArrayList<>();
            for (Object item : (Set<?>) val) {
                if (item != null) {
                    items.add(String.valueOf(item));
                }
            }
            Collections.sort(items);
            JSONArray arr = new JSONArray();
            for (String s : items) {
                arr.put(s);
            }
            obj.put("t", TYPE_SET);
            obj.put("v", arr);
            return obj;
        }
        return null;
    }

    private static TypedValue decodeValue(String prefName, String key, JSONObject wrapped) {
        String type = wrapped.optString("t", "");
        if (!wrapped.has("v") || wrapped.isNull("v")) {
            throw new IllegalArgumentException("missing value for " + prefName + "." + key);
        }
        Object raw;
        try {
            raw = wrapped.get("v");
        } catch (JSONException e) {
            throw new IllegalArgumentException("unreadable value for " + prefName + "." + key);
        }
        switch (type) {
            case TYPE_STR:
                if (!(raw instanceof String)) {
                    throw new IllegalArgumentException("expected string for " + prefName + "." + key);
                }
                return new TypedValue(TYPE_STR, raw);
            case TYPE_INT:
                if (!(raw instanceof Number)) {
                    throw new IllegalArgumentException("expected int for " + prefName + "." + key);
                }
                return new TypedValue(TYPE_INT, ((Number) raw).intValue());
            case TYPE_LONG:
                if (!(raw instanceof Number)) {
                    throw new IllegalArgumentException("expected long for " + prefName + "." + key);
                }
                return new TypedValue(TYPE_LONG, ((Number) raw).longValue());
            case TYPE_FLOAT:
                if (!(raw instanceof Number)) {
                    throw new IllegalArgumentException("expected float for " + prefName + "." + key);
                }
                return new TypedValue(TYPE_FLOAT, ((Number) raw).floatValue());
            case TYPE_BOOL:
                if (!(raw instanceof Boolean)) {
                    throw new IllegalArgumentException("expected bool for " + prefName + "." + key);
                }
                return new TypedValue(TYPE_BOOL, raw);
            case TYPE_SET: {
                if (!(raw instanceof JSONArray)) {
                    throw new IllegalArgumentException("expected string set for " + prefName + "." + key);
                }
                JSONArray arr = (JSONArray) raw;
                Set<String> set = new LinkedHashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    Object elem = arr.opt(i);
                    if (!(elem instanceof String)) {
                        throw new IllegalArgumentException("expected string element in set " + prefName + "." + key);
                    }
                    set.add((String) elem);
                }
                return new TypedValue(TYPE_SET, set);
            }
            default:
                throw new IllegalArgumentException("unknown type '" + type + "' for " + prefName + "." + key);
        }
    }

    private static void writeAtomically(byte[] data, File temp, File target) throws IOException {
        FileOutputStream fos = new FileOutputStream(temp, false);
        try {
            fos.write(data);
            fos.flush();
            fos.getFD().sync();
        } finally {
            fos.close();
        }

        if (!temp.renameTo(target)) {
            if (target.exists() && !target.delete()) {
                throw new IOException("Could not replace existing backup file");
            }
            if (!temp.renameTo(target)) {
                throw new IOException("Could not finalize backup file rename");
            }
        }
    }

    private static String readFileUtf8(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private SettingsBackupManager() {}
}
