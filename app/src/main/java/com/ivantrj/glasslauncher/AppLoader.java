package com.ivantrj.glasslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Finds launchable apps and splits them into the dock and the grid. Runs off the main thread. */
final class AppLoader {

    static final class Result {
        final List<AppInfo> dock = new ArrayList<>();
        final List<AppInfo> grid = new ArrayList<>();
    }

    static final class ManageEntry {
        final String packageName;
        final String label;
        final Drawable icon;
        final boolean isTvApp;
        boolean hidden;
        boolean docked;

        ManageEntry(String packageName, String label, Drawable icon, boolean isTvApp, boolean hidden, boolean docked) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
            this.isTvApp = isTvApp;
            this.hidden = hidden;
            this.docked = docked;
        }
    }

    static Result load(Context context) {
        PackageManager pm = context.getPackageManager();
        Map<String, ActivityInfo> activities = new LinkedHashMap<>();
        Map<String, String> categories = new LinkedHashMap<>();
        // TV (leanback) activities win over phone-style ones from the same package
        collect(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, activities, categories);
        collect(pm, Intent.CATEGORY_LAUNCHER, activities, categories);
        activities.remove(context.getPackageName());

        Set<String> hidden = LauncherPrefs.getHiddenPackages(context);
        for (String pkg : hidden) activities.remove(pkg);

        Map<String, AppInfo> apps = new LinkedHashMap<>();
        for (Map.Entry<String, ActivityInfo> entry : activities.entrySet()) {
            AppInfo app = toApp(context, pm, entry.getValue(), categories.get(entry.getKey()));
            if (app != null) apps.put(app.packageName, app);
        }

        Result result = new Result();
        int dockLimit = LauncherPrefs.getDockCount(context);
        List<String> dock = LauncherPrefs.getDockOrder(context, apps.keySet());
        for (String pkg : dock) {
            AppInfo app = apps.remove(pkg);
            if (app != null && result.dock.size() < dockLimit) {
                result.dock.add(app);
            }
        }

        // Preserve saved custom grid order first, then append newly installed apps alphabetically
        List<String> savedGrid = LauncherPrefs.getGridOrder(context);
        for (String pkg : savedGrid) {
            AppInfo app = apps.remove(pkg);
            if (app != null) result.grid.add(app);
        }
        if (!apps.isEmpty()) {
            List<AppInfo> remaining = new ArrayList<>(apps.values());
            Collator collator = Collator.getInstance();
            remaining.sort((a, b) -> collator.compare(a.label, b.label));
            result.grid.addAll(remaining);
        }
        return result;
    }

    /** Loads every launchable TV and sideloaded Android app for the Manage Apps dialog. */
    static List<ManageEntry> loadAllForManage(Context context) {
        PackageManager pm = context.getPackageManager();
        Map<String, ActivityInfo> activities = new LinkedHashMap<>();
        Map<String, String> categories = new LinkedHashMap<>();
        collect(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, activities, categories);
        collect(pm, Intent.CATEGORY_LAUNCHER, activities, categories);
        activities.remove(context.getPackageName());

        Set<String> hidden = LauncherPrefs.getHiddenPackages(context);
        List<String> dockOrder = LauncherPrefs.getSavedDockOrder(context);
        List<ManageEntry> out = new ArrayList<>();
        for (Map.Entry<String, ActivityInfo> entry : activities.entrySet()) {
            ActivityInfo ai = entry.getValue();
            String pkg = ai.packageName;
            try {
                String label = String.valueOf(ai.loadLabel(pm));
                Drawable icon = ai.loadIcon(pm);
                boolean isTv = Intent.CATEGORY_LEANBACK_LAUNCHER.equals(categories.get(pkg));
                out.add(new ManageEntry(pkg, label, icon, isTv, hidden.contains(pkg), dockOrder.contains(pkg)));
            } catch (Exception ignored) {
            }
        }
        Collator collator = Collator.getInstance();
        out.sort((a, b) -> collator.compare(a.label, b.label));
        return out;
    }

    /**
     * One package per line from a file in the app's private files dir. configure.sh
     * writes these over ADB: dock.txt replaces the dock from res/values/config.xml,
     * hidden.txt adds to the built-in hidden list.
     */
    static List<String> readList(Context context, String fileName) {
        List<String> pkgs = new ArrayList<>();
        File file = new File(context.getFilesDir(), fileName);
        if (!file.isFile()) return pkgs;
        try (BufferedReader r = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) pkgs.add(line);
            }
        } catch (Exception ignored) {
        }
        return pkgs;
    }

    private static void collect(
            PackageManager pm,
            String category,
            Map<String, ActivityInfo> out,
            Map<String, String> categories
    ) {
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(category);
        for (ResolveInfo ri : pm.queryIntentActivities(intent, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (ai != null && !out.containsKey(ai.packageName)) {
                out.put(ai.packageName, ai);
                categories.put(ai.packageName, category);
            }
        }
    }

    private static AppInfo toApp(Context context, PackageManager pm, ActivityInfo ai, String category) {
        try {
            Intent launch = null;
            boolean usingStoreIntent = false;
            if (LauncherPrefs.PKG_APPSTORE.equals(ai.packageName)) {
                Intent storeIntent = new Intent("com.amazon.venezia.ade.FEATURED_LAUNCH")
                        .setComponent(new ComponentName(
                                LauncherPrefs.PKG_APPSTORE,
                                "com.amazon.venezia.ade.ADEHomeActivity"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                if (pm.resolveActivity(storeIntent, 0) != null) {
                    launch = storeIntent;
                    usingStoreIntent = true;
                }
            }
            if (launch == null) launch = pm.getLeanbackLaunchIntentForPackage(ai.packageName);
            if (launch == null) launch = pm.getLaunchIntentForPackage(ai.packageName);
            if (launch == null && ai.exported) {
                launch = new Intent(Intent.ACTION_MAIN)
                        .addCategory(category != null ? category : Intent.CATEGORY_LAUNCHER)
                        .setClassName(ai.packageName, ai.name);
            }
            if (launch == null) return null;
            if (!usingStoreIntent) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            }
            String label = String.valueOf(ai.loadLabel(pm));
            Drawable banner = ai.loadBanner(pm);
            if (banner == null) banner = ai.applicationInfo.loadBanner(pm);
            Drawable icon = ai.loadIcon(pm);
            boolean wideBanner = isWideBanner(banner);
            int glow = sampleColor(wideBanner ? banner : (icon != null ? icon : banner));
            if (!wideBanner) {
                banner = generateWideBanner(context, icon != null ? icon : banner, label, glow);
            }
            return new AppInfo(ai.packageName, label, banner, icon, glow, launch);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isWideBanner(Drawable d) {
        if (d == null) return false;
        int w = d.getIntrinsicWidth();
        int h = d.getIntrinsicHeight();
        if (w <= 0 || h <= 0) return false;
        return (float) w / (float) h >= 1.3f;
    }

    /**
     * Generates a sleek 16:9 TV banner BitmapDrawable for apps that only ship a square icon.
     * Samples the icon's dominant color into a two-tone dark gradient, draws the icon on the
     * left with a subtle shadow, and auto-fits the white title (max 2 lines) beside it.
     */
    private static Drawable generateWideBanner(Context context, Drawable icon, String label, int accentColor) {
        final int W = 384;
        final int H = 216;
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);

        float[] hsv = new float[3];
        Color.colorToHSV(accentColor, hsv);
        float hue = hsv[0];
        float sat = Math.max(0.28f, Math.min(0.75f, hsv[1]));

        int topLeft = Color.HSVToColor(new float[] {hue, sat * 0.85f, 0.36f});
        int bottomRight = Color.HSVToColor(new float[] {(hue + 22f) % 360f, sat * 0.65f, 0.10f});

        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setShader(new LinearGradient(0, 0, W, H, topLeft, bottomRight, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, W, H, bgPaint);

        // Subtle radial glow behind the icon
        int glowCenter = Color.HSVToColor(92, new float[] {hue, Math.min(0.8f, sat + 0.15f), 0.90f});
        Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        glowPaint.setShader(new RadialGradient(86f, H / 2f, 128f, glowCenter, 0x00000000, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, W, H, glowPaint);

        // Faint top edge specular sheen for glass feel
        Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        rimPaint.setShader(new LinearGradient(0, 0, 0, 54f, 0x1EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, W, 54f, rimPaint);

        if (icon != null) {
            int iconSize = 96;
            int ix = 34;
            int iy = (H - iconSize) / 2;

            // Soft drop shadow behind icon
            Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            shadowPaint.setShader(new RadialGradient(
                    ix + iconSize / 2f, iy + iconSize / 2f + 6f,
                    iconSize * 0.64f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawCircle(ix + iconSize / 2f, iy + iconSize / 2f + 6f, iconSize * 0.64f, shadowPaint);

            Rect oldBounds = new Rect(icon.getBounds());
            icon.setBounds(ix, iy, ix + iconSize, iy + iconSize);
            icon.draw(canvas);
            icon.setBounds(oldBounds);
        }

        if (label != null && !label.trim().isEmpty()) {
            String title = label.trim();
            int textX = icon != null ? 148 : 32;
            int maxTextW = W - textX - 24;
            int maxTextH = H - 56;

            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(0xF7FFFFFF);
            tp.setTypeface(Fonts.outfit(context, 500));
            tp.setShadowLayer(4f, 0f, 2f, 0x66000000);

            StaticLayout layout = null;
            for (float size = 34f; size >= 20f; size -= 2f) {
                tp.setTextSize(size);
                layout = StaticLayout.Builder.obtain(title, 0, title.length(), tp, maxTextW)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setMaxLines(2)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .setIncludePad(false)
                        .build();
                if (layout.getLineCount() <= 2 && layout.getHeight() <= maxTextH) {
                    boolean truncated = false;
                    for (int i = 0; i < layout.getLineCount(); i++) {
                        if (layout.getEllipsisCount(i) > 0) {
                            truncated = true;
                            break;
                        }
                    }
                    if (!truncated || size == 20f) break;
                }
            }
            if (layout != null) {
                canvas.save();
                canvas.translate(textX, (H - layout.getHeight()) / 2f);
                layout.draw(canvas);
                canvas.restore();
            }
        }

        return new BitmapDrawable(context.getResources(), bmp);
    }

    /** Weighted mean of the colourful pixels, pushed to a bright, saturated glow colour. */
    static int sampleColor(Drawable d) {
        if (d == null) return 0xFF8E8E9E;
        Bitmap bmp = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
        Rect old = new Rect(d.getBounds());
        d.setBounds(0, 0, 32, 18);
        d.draw(new Canvas(bmp));
        d.setBounds(old);
        double sx = 0, sy = 0, ss = 0, wsum = 0;
        float[] hsv = new float[3];
        for (int py = 0; py < 18; py++) {
            for (int px = 0; px < 32; px++) {
                int c = bmp.getPixel(px, py);
                float a = Color.alpha(c) / 255f;
                if (a < 0.5f) continue;
                Color.colorToHSV(c, hsv);
                double w = hsv[1] * hsv[2] * hsv[2] * a; // favour vivid, bright pixels
                double rad = Math.toRadians(hsv[0]);
                sx += Math.cos(rad) * w;
                sy += Math.sin(rad) * w;
                ss += hsv[1] * w;
                wsum += w;
            }
        }
        bmp.recycle();
        if (wsum < 8) return 0xFF8E8E9E; // monochrome banner: soft neutral glow
        float hue = (float) ((Math.toDegrees(Math.atan2(sy, sx)) + 360) % 360);
        float sat = (float) Math.max(0.5, Math.min(0.9, ss / wsum));
        return Color.HSVToColor(new float[] {hue, sat, 0.95f});
    }

    private AppLoader() {}
}
