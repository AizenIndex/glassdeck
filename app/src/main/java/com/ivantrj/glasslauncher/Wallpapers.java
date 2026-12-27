package com.ivantrj.glasslauncher;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.os.Environment;
import android.os.Handler;
import android.view.View;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Enumerates and applies built-in bundled wallpapers, OLED/gradient presets,
 * and custom images from /sdcard/Pictures/GlassWallpapers/ or device storage.
 */
final class Wallpapers {

    static final String ASSET_DIR = "wallpapers";
    static final String TYPE_FOLDER = "folder";
    static final String ACTION_BROWSE_STORAGE = "__browse_storage__";
    static final String ACTION_EMPTY_CUSTOM = "__empty_custom__";
    static final String ACTION_BROWSER_UP = "__browser_up__";
    static final String ACTION_BROWSER_BACK = "__browser_back__";

    static final class Item {
        final String type;
        final String value;
        final String title;
        final String subtitle;
        final int topColor;
        final int bottomColor;

        Item(String type, String value, String title, String subtitle, int topColor, int bottomColor) {
            this.type = type;
            this.value = value;
            this.title = title;
            this.subtitle = subtitle;
            this.topColor = topColor;
            this.bottomColor = bottomColor;
        }

        boolean isAction() {
            return TYPE_FOLDER.equals(type)
                    || ACTION_BROWSE_STORAGE.equals(value)
                    || ACTION_EMPTY_CUSTOM.equals(value)
                    || ACTION_BROWSER_UP.equals(value)
                    || ACTION_BROWSER_BACK.equals(value);
        }
    }

    private static final AtomicInteger APPLY_GEN = new AtomicInteger(0);

    static File sdcardRoot() {
        File ext = Environment.getExternalStorageDirectory();
        return ext != null ? ext : new File("/sdcard");
    }

    static File customFolder() {
        File pics = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        if (pics != null) return new File(pics, "GlassWallpapers");
        return new File("/sdcard/Pictures/GlassWallpapers");
    }

    static boolean hasStoragePermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    static void ensureCustomFolderExists(Context context) {
        if (!hasStoragePermission(context)) return;
        try {
            File dir = customFolder();
            if (!dir.exists()) dir.mkdirs();
        } catch (Exception ignored) {
        }
    }

    static boolean isImageFile(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".jpg")
                || lower.endsWith(".jpeg")
                || lower.endsWith(".png")
                || lower.endsWith(".webp");
    }

    static List<Item> loadAll(Context context) {
        List<Item> out = new ArrayList<>();

        // 1. Built-in bundled wallpapers from assets/wallpapers/
        try {
            String[] assets = context.getAssets().list(ASSET_DIR);
            if (assets != null) {
                Arrays.sort(assets);
                for (String name : assets) {
                    if (isImageFile(name)) {
                        out.add(new Item(
                                LauncherPrefs.WP_TYPE_BUNDLED,
                                name,
                                formatAssetName(name),
                                "Built-in Wallpaper",
                                0,
                                0
                        ));
                    }
                }
            }
        } catch (IOException ignored) {
        }

        // 2. Solid OLED dark & gradient presets
        out.add(preset("oled_black", "OLED Pure Black", "Solid OLED Dark", 0xFF000000, 0xFF000000));
        out.add(preset("deep_charcoal", "Deep Charcoal", "OLED Dark Preset", 0xFF101116, 0xFF060608));
        out.add(preset("midnight_slate", "Midnight Slate", "Gradient Preset", 0xFF0D162B, 0xFF04060D));
        out.add(preset("abyssal_indigo", "Abyssal Indigo", "Gradient Preset", 0xFF191133, 0xFF06050F));
        out.add(preset("obsidian_teal", "Obsidian Teal", "Gradient Preset", 0xFF082226, 0xFF03090B));
        out.add(preset("velvet_burgundy", "Velvet Burgundy", "Gradient Preset", 0xFF260C18, 0xFF080306));
        out.add(preset("warm_carbon", "Warm Carbon", "Gradient Preset", 0xFF1E1712, 0xFF080605));

        // 3. Custom wallpapers: Browse Storage button + GlassWallpapers & internal custom files
        out.add(new Item(
                LauncherPrefs.WP_TYPE_CUSTOM,
                ACTION_BROWSE_STORAGE,
                "Browse Storage...",
                hasStoragePermission(context)
                        ? "Pick .jpg, .png, or .webp from device folders"
                        : "Allow storage access to browse device folders",
                0xFF282E3D,
                0xFF151822
        ));

        boolean foundCustom = false;
        if (hasStoragePermission(context)) {
            ensureCustomFolderExists(context);
            File dir = customFolder();
            File[] files = dir.listFiles();
            if (files != null) {
                Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (File f : files) {
                    if (f.isFile() && isImageFile(f.getName())) {
                        out.add(new Item(
                                LauncherPrefs.WP_TYPE_CUSTOM,
                                f.getAbsolutePath(),
                                stripExt(f.getName()),
                                "Custom (/Pictures/GlassWallpapers)",
                                0,
                                0
                        ));
                        foundCustom = true;
                    }
                }
            }
        }

        // App-private custom / legacy wallpapers
        File[] internalFiles = context.getFilesDir().listFiles();
        if (internalFiles != null) {
            Arrays.sort(internalFiles, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
            for (File f : internalFiles) {
                if (!f.isFile()) continue;
                String n = f.getName();
                if ((n.equals("wallpaper.jpg") || n.equals("wallpaper.png") || n.startsWith("custom_"))
                        && isImageFile(n)) {
                    String title = n.startsWith("custom_") ? stripExt(n.substring("custom_".length())) : "Custom (" + n + ")";
                    out.add(new Item(
                            LauncherPrefs.WP_TYPE_CUSTOM,
                            f.getAbsolutePath(),
                            title,
                            "Custom (Saved)",
                            0,
                            0
                    ));
                    foundCustom = true;
                }
            }
        }

        // Downloaded CleanYourTV theme wallpapers
        File themesDir = StoreCatalog.getThemesRoot(context);
        if (themesDir.isDirectory()) {
            File[] themeDirs = themesDir.listFiles();
            if (themeDirs != null) {
                Arrays.sort(themeDirs, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (File td : themeDirs) {
                    if (!td.isDirectory()) continue;
                    File wp = new File(td, "wallpaper.jpg");
                    if (wp.isFile() && wp.length() > 0) {
                        out.add(new Item(
                                LauncherPrefs.WP_TYPE_CUSTOM,
                                wp.getAbsolutePath(),
                                td.getName(),
                                "Theme Wallpaper",
                                0,
                                0
                        ));
                        foundCustom = true;
                    }
                }
            }
        }

        if (hasStoragePermission(context) && !foundCustom) {
            out.add(new Item(
                    LauncherPrefs.WP_TYPE_CUSTOM,
                    ACTION_EMPTY_CUSTOM,
                    "No Custom Wallpapers Yet",
                    "Use Browse Storage... or add images to /sdcard/Pictures/GlassWallpapers/",
                    0xFF1C1C22,
                    0xFF121216
            ));
        }

        return out;
    }

    static List<Item> loadQuickJumpFolders(Context context) {
        ensureCustomFolderExists(context);
        List<Item> out = new ArrayList<>();
        addQuickJump(out, "Download", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS));
        addQuickJump(out, "Pictures", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES));
        addQuickJump(out, "DCIM", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM));
        addQuickJump(out, "GlassWallpapers", customFolder());
        addQuickJump(out, "Internal Storage (/sdcard)", sdcardRoot());
        out.add(new Item(
                TYPE_FOLDER,
                ACTION_BROWSER_BACK,
                "← Back to Wallpapers",
                "Return to wallpaper presets",
                0xFF1E1E26,
                0xFF121217
        ));
        return out;
    }

    static List<Item> loadDirectory(File dir) {
        List<Item> out = new ArrayList<>();
        out.add(new Item(
                TYPE_FOLDER,
                ACTION_BROWSER_UP,
                "..",
                "Parent folder",
                0xFF22242E,
                0xFF14151B
        ));
        File[] children = dir.listFiles();
        if (children == null) return out;

        List<File> dirs = new ArrayList<>();
        List<File> images = new ArrayList<>();
        for (File f : children) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) dirs.add(f);
            else if (f.isFile() && isImageFile(f.getName())) images.add(f);
        }
        Comparator<File> byName = Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER);
        dirs.sort(byName);
        images.sort(byName);

        for (File d : dirs) {
            out.add(new Item(
                    TYPE_FOLDER,
                    d.getAbsolutePath(),
                    d.getName(),
                    "Folder",
                    0xFF2B3242,
                    0xFF171B24
            ));
        }
        for (File img : images) {
            out.add(new Item(
                    LauncherPrefs.WP_TYPE_CUSTOM,
                    img.getAbsolutePath(),
                    img.getName(),
                    formatFileSize(img.length()),
                    0,
                    0
            ));
        }
        return out;
    }

    /** Copies the chosen image into GlassWallpapers (or internal app storage fallback) and returns its path. */
    static String copyToCustomStorage(Context context, File src) {
        if (src == null || !src.isFile()) return null;
        ensureCustomFolderExists(context);
        File extDir = customFolder();
        if (src.getParentFile() != null && src.getParentFile().equals(extDir)) {
            return src.getAbsolutePath();
        }
        if (extDir.isDirectory() || extDir.mkdirs()) {
            File extDest = new File(extDir, src.getName());
            if (copyFile(src, extDest)) return extDest.getAbsolutePath();
        }
        File intDest = new File(context.getFilesDir(), "custom_" + src.getName());
        if (copyFile(src, intDest)) return intDest.getAbsolutePath();
        return src.getAbsolutePath();
    }

    private static boolean copyFile(File src, File dst) {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int len;
            while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void addQuickJump(List<Item> out, String label, File dir) {
        if (dir == null) return;
        out.add(new Item(
                TYPE_FOLDER,
                dir.getAbsolutePath(),
                label,
                dir.getAbsolutePath(),
                0xFF2B3242,
                0xFF171B24
        ));
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
    }

    static Item findPreset(String id) {
        switch (id) {
            case "deep_charcoal": return preset(id, "Deep Charcoal", "OLED Dark Preset", 0xFF101116, 0xFF060608);
            case "midnight_slate": return preset(id, "Midnight Slate", "Gradient Preset", 0xFF0D162B, 0xFF04060D);
            case "abyssal_indigo": return preset(id, "Abyssal Indigo", "Gradient Preset", 0xFF191133, 0xFF06050F);
            case "obsidian_teal": return preset(id, "Obsidian Teal", "Gradient Preset", 0xFF082226, 0xFF03090B);
            case "velvet_burgundy": return preset(id, "Velvet Burgundy", "Gradient Preset", 0xFF260C18, 0xFF080306);
            case "warm_carbon": return preset(id, "Warm Carbon", "Gradient Preset", 0xFF1E1712, 0xFF080605);
            case "oled_black":
            default: return preset("oled_black", "OLED Pure Black", "Solid OLED Dark", 0xFF000000, 0xFF000000);
        }
    }

    static void applySaved(Context context, ImageView target, ExecutorService io, Handler main) {
        String type = LauncherPrefs.getWallpaperType(context);
        String value = LauncherPrefs.getWallpaperValue(context);
        apply(context, type, value, target, io, main);
    }

    static void apply(
            Context context,
            String type,
            String value,
            ImageView target,
            ExecutorService io,
            Handler main
    ) {
        final int gen = APPLY_GEN.incrementAndGet();

        if (LauncherPrefs.WP_TYPE_PRESET.equals(type)) {
            Item p = findPreset(value);
            target.clearColorFilter();
            if (LauncherPrefs.WP_DEFAULT_PRESET.equals(p.value)) {
                target.setImageDrawable(null);
                target.setVisibility(View.GONE);
            } else {
                GradientDrawable gd = new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {p.topColor, p.bottomColor}
                );
                target.setImageDrawable(gd);
                target.setVisibility(View.VISIBLE);
            }
            return;
        }

        final int screenW = Math.max(720, context.getResources().getDisplayMetrics().widthPixels);
        io.execute(() -> {
            Bitmap bmp = null;
            if (LauncherPrefs.WP_TYPE_BUNDLED.equals(type)) {
                bmp = decodeAsset(context, ASSET_DIR + "/" + value, screenW);
            } else if (LauncherPrefs.WP_TYPE_CUSTOM.equals(type)) {
                bmp = decodeFile(value, screenW);
            }
            final Bitmap finalBmp = bmp;
            main.post(() -> {
                if (APPLY_GEN.get() != gen) return;
                if (finalBmp == null) {
                    target.clearColorFilter();
                    target.setImageDrawable(null);
                    target.setVisibility(View.GONE);
                    return;
                }
                target.setImageBitmap(finalBmp);
                int dimAlpha = LauncherPrefs.getWallpaperDimAlpha(context);
                if (dimAlpha > 0) {
                    target.setColorFilter(Color.argb(dimAlpha, 0, 0, 0), PorterDuff.Mode.SRC_ATOP);
                } else {
                    target.clearColorFilter();
                }
                target.setVisibility(View.VISIBLE);
            });
        });
    }

    static Bitmap decodeThumbAsset(Context context, String assetName, int targetW) {
        return decodeAsset(context, ASSET_DIR + "/" + assetName, targetW);
    }

    static Bitmap decodeThumbFile(String path, int targetW) {
        return decodeFile(path, targetW);
    }

    private static Bitmap decodeAsset(Context context, String assetPath, int targetW) {
        try (InputStream boundsIn = context.getAssets().open(assetPath)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(boundsIn, null, o);
            o.inSampleSize = computeSampleSize(o.outWidth, targetW);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            try (InputStream imgIn = context.getAssets().open(assetPath)) {
                return BitmapFactory.decodeStream(imgIn, null, o);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap decodeFile(String path, int targetW) {
        File f = new File(path);
        if (!f.isFile()) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            o.inSampleSize = computeSampleSize(o.outWidth, targetW);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path, o);
        } catch (Exception e) {
            return null;
        }
    }

    private static int computeSampleSize(int srcWidth, int targetW) {
        int sample = 1;
        if (targetW <= 0) return sample;
        while (srcWidth / (sample * 2) >= targetW) sample *= 2;
        return sample;
    }

    private static Item preset(String id, String title, String subtitle, int top, int bottom) {
        return new Item(LauncherPrefs.WP_TYPE_PRESET, id, title, subtitle, top, bottom);
    }

    private static String formatAssetName(String fileName) {
        String name = stripExt(fileName);
        if (name.length() > 3 && Character.isDigit(name.charAt(0))
                && Character.isDigit(name.charAt(1)) && name.charAt(2) == '_') {
            name = name.substring(3);
        }
        return name.replace('_', ' ');
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private Wallpapers() {}
}
