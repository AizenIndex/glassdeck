package com.ivantrj.glasslauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.util.LruCache;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Right-docked glass overlay for switching wallpapers with real-time live preview
 * and an integrated D-pad storage browser.
 */
final class WallpaperOverlay {

    interface Host {
        void requestStoragePermission();
        void onWallpaperOverlayClosed();
    }

    private final Context context;
    private final View container;
    private final RecyclerView list;
    private final TextView titleView;
    private final TextView subtitleView;
    private final ImageView targetWallpaper;
    private final ExecutorService io;
    private final Handler main;
    private final Host host;
    private final Adapter adapter;
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(24);

    private boolean open;
    private boolean browserMode;
    private boolean pendingOpenBrowser;
    private boolean busyCopying;
    private File currentDir;
    private final List<File> dirHistory = new ArrayList<>();
    private String prevType;
    private String prevValue;

    WallpaperOverlay(
            Context context,
            View container,
            RecyclerView list,
            TextView title,
            TextView subtitle,
            ImageView targetWallpaper,
            ExecutorService io,
            Handler main,
            Host host
    ) {
        this.context = context;
        this.container = container;
        this.list = list;
        this.titleView = title;
        this.subtitleView = subtitle;
        this.targetWallpaper = targetWallpaper;
        this.io = io;
        this.main = main;
        this.host = host;

        title.setTypeface(Fonts.outfit(context, 400));
        subtitle.setTypeface(Fonts.outfit(context, 300));

        this.adapter = new Adapter();
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setItemAnimator(null);
        list.setAdapter(adapter);
    }

    boolean isOpen() {
        return open;
    }

    void open() {
        prevType = LauncherPrefs.getWallpaperType(context);
        prevValue = LauncherPrefs.getWallpaperValue(context);
        browserMode = false;
        pendingOpenBrowser = false;
        busyCopying = false;
        dirHistory.clear();
        currentDir = null;
        reloadItems();
        container.setVisibility(View.VISIBLE);
        container.setAlpha(0f);
        container.setTranslationX(24f);
        container.animate().alpha(1f).translationX(0f).setDuration(180).start();
        open = true;
    }

    void reloadItems() {
        if (pendingOpenBrowser && Wallpapers.hasStoragePermission(context)) {
            pendingOpenBrowser = false;
            openBrowserRoot();
            return;
        }
        browserMode = false;
        titleView.setText("Change Wallpaper");
        subtitleView.setText("Up/Down to preview live • OK to apply • Back to cancel");
        List<Wallpapers.Item> items = Wallpapers.loadAll(context);
        int selected = 0;
        for (int i = 0; i < items.size(); i++) {
            Wallpapers.Item item = items.get(i);
            if (item.type.equals(prevType) && item.value.equals(prevValue)) {
                selected = i;
                break;
            }
        }
        adapter.setItems(items, prevType, prevValue, selected);
        list.scrollToPosition(selected);
        previewCurrent();
    }

    void close(boolean revert) {
        if (!open) return;
        open = false;
        browserMode = false;
        pendingOpenBrowser = false;
        busyCopying = false;
        if (revert) {
            Wallpapers.apply(context, prevType, prevValue, targetWallpaper, io, main);
        }
        container.animate().alpha(0f).translationX(24f).setDuration(140)
                .withEndAction(() -> container.setVisibility(View.GONE)).start();
        host.onWallpaperOverlayClosed();
    }

    boolean onKeyDown(int keyCode) {
        if (busyCopying) return true;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (adapter.selected > 0) {
                    adapter.setSelected(adapter.selected - 1);
                    list.smoothScrollToPosition(adapter.selected);
                    previewCurrent();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (adapter.selected < adapter.getItemCount() - 1) {
                    adapter.setSelected(adapter.selected + 1);
                    list.smoothScrollToPosition(adapter.selected);
                    previewCurrent();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                activateCurrent();
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (browserMode) {
                    navigateBackInBrowser();
                } else {
                    close(true);
                }
                return true;
            default:
                return true;
        }
    }

    private void previewCurrent() {
        Wallpapers.Item item = adapter.current();
        if (item == null || item.isAction()) return;
        Wallpapers.apply(context, item.type, item.value, targetWallpaper, io, main);
    }

    private void activateCurrent() {
        Wallpapers.Item item = adapter.current();
        if (item == null) return;

        if (Wallpapers.ACTION_BROWSE_STORAGE.equals(item.value)) {
            if (!Wallpapers.hasStoragePermission(context)) {
                pendingOpenBrowser = true;
                host.requestStoragePermission();
            } else {
                openBrowserRoot();
            }
            return;
        }

        if (Wallpapers.ACTION_EMPTY_CUSTOM.equals(item.value)) {
            Toast.makeText(context, "Place .jpg/.png/.webp files in /sdcard/Pictures/GlassWallpapers/", Toast.LENGTH_LONG).show();
            return;
        }

        if (Wallpapers.ACTION_BROWSER_BACK.equals(item.value)) {
            reloadItems();
            return;
        }

        if (Wallpapers.ACTION_BROWSER_UP.equals(item.value)) {
            goUpParentFolder();
            return;
        }

        if (Wallpapers.TYPE_FOLDER.equals(item.type)) {
            File target = new File(item.value);
            if (!target.exists()) {
                try { target.mkdirs(); } catch (Exception ignored) {}
            }
            if (!target.isDirectory()) {
                Toast.makeText(context, "Folder not available", Toast.LENGTH_SHORT).show();
                return;
            }
            dirHistory.add(currentDir);
            openDirectory(target);
            return;
        }

        if (browserMode && LauncherPrefs.WP_TYPE_CUSTOM.equals(item.type)) {
            busyCopying = true;
            File src = new File(item.value);
            io.execute(() -> {
                String savedPath = Wallpapers.copyToCustomStorage(context, src);
                main.post(() -> {
                    busyCopying = false;
                    if (!open) return;
                    if (savedPath == null) {
                        Toast.makeText(context, "Couldn't read image file", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    LauncherPrefs.saveWallpaper(context, LauncherPrefs.WP_TYPE_CUSTOM, savedPath);
                    prevType = LauncherPrefs.WP_TYPE_CUSTOM;
                    prevValue = savedPath;
                    Toast.makeText(context, "Wallpaper: " + item.title, Toast.LENGTH_SHORT).show();
                    close(false);
                });
            });
            return;
        }

        LauncherPrefs.saveWallpaper(context, item.type, item.value);
        prevType = item.type;
        prevValue = item.value;
        Toast.makeText(context, "Wallpaper: " + item.title, Toast.LENGTH_SHORT).show();
        close(false);
    }

    private void openBrowserRoot() {
        browserMode = true;
        currentDir = null;
        dirHistory.clear();
        titleView.setText("Browse Storage");
        subtitleView.setText("Select a folder • Back to return");
        List<Wallpapers.Item> items = Wallpapers.loadQuickJumpFolders(context);
        adapter.setItems(items, prevType, prevValue, 0);
        list.scrollToPosition(0);
    }

    private void openDirectory(File dir) {
        browserMode = true;
        currentDir = dir;
        String name = dir.getName();
        titleView.setText(name.isEmpty() ? "Storage" : name);
        subtitleView.setText(dir.getAbsolutePath());
        List<Wallpapers.Item> items = Wallpapers.loadDirectory(dir);
        int initialSel = items.size() > 1 ? 1 : 0;
        adapter.setItems(items, prevType, prevValue, initialSel);
        list.scrollToPosition(0);
        previewCurrent();
    }

    private void goUpParentFolder() {
        if (currentDir == null) {
            reloadItems();
            return;
        }
        File root = Wallpapers.sdcardRoot();
        File parent = currentDir.getParentFile();
        if (parent == null || currentDir.equals(root) || !parent.canRead()) {
            openBrowserRoot();
        } else {
            openDirectory(parent);
        }
    }

    private void navigateBackInBrowser() {
        if (currentDir == null) {
            reloadItems();
            return;
        }
        if (!dirHistory.isEmpty()) {
            File prev = dirHistory.remove(dirHistory.size() - 1);
            if (prev == null) openBrowserRoot();
            else openDirectory(prev);
        } else {
            openBrowserRoot();
        }
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        private List<Wallpapers.Item> items = new ArrayList<>();
        private String activeType = "";
        private String activeValue = "";
        int selected = 0;

        void setItems(List<Wallpapers.Item> items, String activeType, String activeValue, int selected) {
            this.items = items;
            this.activeType = activeType;
            this.activeValue = activeValue;
            this.selected = Math.max(0, Math.min(selected, Math.max(0, items.size() - 1)));
            notifyDataSetChanged();
        }

        void setSelected(int pos) {
            int old = selected;
            selected = pos;
            if (old >= 0 && old < items.size()) notifyItemChanged(old);
            if (pos >= 0 && pos < items.size()) notifyItemChanged(pos);
        }

        Wallpapers.Item current() {
            return selected >= 0 && selected < items.size() ? items.get(selected) : null;
        }

        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_wallpaper, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Wallpapers.Item item = items.get(position);
            h.itemView.setBackgroundResource(position == selected ? R.drawable.menu_row_selected : 0);
            h.title.setText(item.title);
            h.subtitle.setText(item.subtitle);
            boolean isActive = !item.isAction() && item.type.equals(activeType) && item.value.equals(activeValue);
            h.badge.setVisibility(isActive ? View.VISIBLE : View.GONE);

            String cacheKey = item.type + ":" + item.value;
            h.swatch.setTag(cacheKey);

            if (LauncherPrefs.WP_TYPE_PRESET.equals(item.type) || item.isAction()) {
                GradientDrawable gd = new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {item.topColor, item.bottomColor}
                );
                gd.setCornerRadius(12f);
                h.swatch.setImageDrawable(gd);
            } else {
                Bitmap cached = thumbCache.get(cacheKey);
                if (cached != null) {
                    h.swatch.setImageBitmap(cached);
                } else {
                    h.swatch.setImageDrawable(null);
                    io.execute(() -> {
                        Bitmap bmp = LauncherPrefs.WP_TYPE_BUNDLED.equals(item.type)
                                ? Wallpapers.decodeThumbAsset(context, item.value, 160)
                                : Wallpapers.decodeThumbFile(item.value, 160);
                        if (bmp != null) {
                            thumbCache.put(cacheKey, bmp);
                            main.post(() -> {
                                if (cacheKey.equals(h.swatch.getTag())) {
                                    h.swatch.setImageBitmap(bmp);
                                }
                            });
                        }
                    });
                }
            }
        }

        @Override public int getItemCount() { return items.size(); }

        final class Holder extends RecyclerView.ViewHolder {
            final ImageView swatch;
            final TextView title, subtitle, badge;

            Holder(View v) {
                super(v);
                swatch = v.findViewById(R.id.wpSwatch);
                title = v.findViewById(R.id.wpTitle);
                subtitle = v.findViewById(R.id.wpSubtitle);
                badge = v.findViewById(R.id.wpActiveBadge);
                title.setTypeface(Fonts.outfit(context, 400));
                subtitle.setTypeface(Fonts.outfit(context, 300));
                badge.setTypeface(Fonts.outfit(context, 400));
            }
        }
    }
}
