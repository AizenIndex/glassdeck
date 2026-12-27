package com.ivantrj.glasslauncher;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Full D-pad Internal Storage Cleaner overlay matching GlassDeck's dark glass design.
 *
 * Displays live Used / Total / Free internal storage bar (StatFs), category breakdown
 * across safe Fire TV user folders, largest files sorted by size, and centered
 * confirmation dialogs for Delete Selected File, Delete All Downloaded APKs, and
 * Clear GlassDeck Cache, plus a shortcut to Fire OS Manage Installed Applications.
 */
final class StorageCleanerOverlay {

    interface Host {
        void requestStoragePermission();
        void onStorageCleanerClosed();
    }

    private static final int FOCUS_FILES = 0;
    private static final int FOCUS_ACTIONS = 1;

    private static final int ACT_DELETE_SELECTED = 0;
    private static final int ACT_DELETE_APKS = 1;
    private static final int ACT_CLEAR_CACHE = 2;
    private static final int ACT_MANAGE_APPS = 3;
    private static final int ACTION_COUNT = 4;

    private final Context context;
    private final ViewGroup root;
    private final ExecutorService io;
    private final Handler main;
    private final Host host;
    private final float d;

    private final FrameLayout backdrop;
    private final TextView storageSummaryText;
    private final View storageBarFill;
    private final FrameLayout storageBarTrack;
    private final TextView categoryRow;
    private final TextView scanStatusText;
    private final ScrollView listScroll;
    private final LinearLayout listContainer;
    private final TextView[] actionButtons = new TextView[ACTION_COUNT];

    private boolean open;
    private boolean scanning;
    private int focusArea = FOCUS_FILES;
    private int fileSel = 0;
    private int actionSel = 0;
    private SystemToolsManager.StorageScanResult lastScan;
    private final List<SystemToolsManager.CleanableFile> files = new ArrayList<>();
    private final List<View> rowViews = new ArrayList<>();

    StorageCleanerOverlay(Context context, ViewGroup root, ExecutorService io, Handler main, Host host) {
        this.context = context;
        this.root = root;
        this.io = io;
        this.main = main;
        this.host = host;
        this.d = context.getResources().getDisplayMetrics().density;

        backdrop = new FrameLayout(context);
        backdrop.setBackgroundColor(0xB8000000);
        backdrop.setVisibility(View.GONE);
        backdrop.setClickable(true);

        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.overlay_bg);
        panel.setPadding(px(22), px(20), px(22), px(18));

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText("Internal Storage Cleaner");
        title.setTypeface(Fonts.outfit(context, 400));
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(22f);
        titleCol.addView(title);

        TextView subtitle = new TextView(context);
        subtitle.setText("D-pad to browse files \u2022 Right for actions \u2022 Back to close");
        subtitle.setTypeface(Fonts.outfit(context, 300));
        subtitle.setTextColor(0x99FFFFFF);
        subtitle.setTextSize(12f);
        titleCol.addView(subtitle);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        storageSummaryText = new TextView(context);
        storageSummaryText.setTypeface(Fonts.outfit(context, 400));
        storageSummaryText.setTextColor(0xFF93C5FD);
        storageSummaryText.setTextSize(13f);
        header.addView(storageSummaryText);
        panel.addView(header);

        // Live StatFs bar
        storageBarTrack = new FrameLayout(context);
        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(0x26FFFFFF);
        trackBg.setCornerRadius(px(6));
        storageBarTrack.setBackground(trackBg);
        storageBarFill = new View(context);
        GradientDrawable fillBg = new GradientDrawable();
        fillBg.setColor(0xFF38BDF8);
        fillBg.setCornerRadius(px(6));
        storageBarFill.setBackground(fillBg);
        storageBarTrack.addView(storageBarFill, new FrameLayout.LayoutParams(px(24), px(10)));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(10));
        barLp.topMargin = px(12);
        panel.addView(storageBarTrack, barLp);

        // Category breakdown line
        categoryRow = new TextView(context);
        categoryRow.setTypeface(Fonts.outfit(context, 300));
        categoryRow.setTextColor(0xB3FFFFFF);
        categoryRow.setTextSize(11.5f);
        categoryRow.setSingleLine(true);
        categoryRow.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams catLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        catLp.topMargin = px(8);
        panel.addView(categoryRow, catLp);

        // Main split content: left = file list, right = actions
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = px(12);

        // Left pane
        LinearLayout leftPane = new LinearLayout(context);
        leftPane.setOrientation(LinearLayout.VERTICAL);

        scanStatusText = new TextView(context);
        scanStatusText.setTypeface(Fonts.outfit(context, 400));
        scanStatusText.setTextColor(0x99FFFFFF);
        scanStatusText.setTextSize(11.5f);
        scanStatusText.setText("Largest files");
        leftPane.addView(scanStatusText);

        listScroll = new ScrollView(context);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        listContainer = new LinearLayout(context);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = px(6);
        leftPane.addView(listScroll, scrollLp);
        body.addView(leftPane, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Divider
        View divider = new View(context);
        divider.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(px(1), ViewGroup.LayoutParams.MATCH_PARENT);
        divLp.setMarginStart(px(14));
        divLp.setMarginEnd(px(14));
        body.addView(divider, divLp);

        // Right actions column
        LinearLayout rightPane = new LinearLayout(context);
        rightPane.setOrientation(LinearLayout.VERTICAL);
        rightPane.setGravity(Gravity.TOP);

        TextView actHdr = new TextView(context);
        actHdr.setText("Actions");
        actHdr.setTypeface(Fonts.outfit(context, 500));
        actHdr.setTextColor(0xB3FFFFFF);
        actHdr.setTextSize(12f);
        rightPane.addView(actHdr);

        String[] labels = new String[] {
                "Delete Selected File",
                "Delete All Downloaded APKs",
                "Clear GlassDeck Cache",
                "Manage Installed Apps (Fire OS)"
        };
        int[] colors = new int[] {
                0xFFFF9B9B,
                0xFFFF9B9B,
                0xFFFDE68A,
                0xFF93C5FD
        };

        for (int i = 0; i < ACTION_COUNT; i++) {
            final int idx = i;
            TextView btn = new TextView(context);
            btn.setText(labels[i]);
            btn.setTypeface(Fonts.outfit(context, 400));
            btn.setTextSize(12.5f);
            btn.setTextColor(colors[i]);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setIncludeFontPadding(true);
            btn.setPadding(px(14), px(10), px(14), px(10));
            btn.setBackgroundResource(R.drawable.chip_bg);
            btn.setOnClickListener(v -> {
                if (!open) return;
                focusArea = FOCUS_ACTIONS;
                actionSel = idx;
                updateFocusVisuals();
                executeAction(idx);
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = px(10);
            rightPane.addView(btn, bLp);
            actionButtons[i] = btn;
        }

        TextView safeNote = new TextView(context);
        safeNote.setTypeface(Fonts.outfit(context, 300));
        safeNote.setTextColor(0x73FFFFFF);
        safeNote.setTextSize(11f);
        safeNote.setLineSpacing(px(2), 1.15f);
        safeNote.setText("Only scans safe user folders:\nDownload, Pictures, Movies, DCIM,\nStore APKs & GlassDeck cache.");
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        noteLp.topMargin = px(18);
        rightPane.addView(safeNote, noteLp);

        body.addView(rightPane, new LinearLayout.LayoutParams(px(268), ViewGroup.LayoutParams.MATCH_PARENT));
        panel.addView(body, bodyLp);

        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(px(860), px(470), Gravity.CENTER);
        backdrop.addView(panel, panelLp);
        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isOpen() {
        return open;
    }

    void open() {
        if (!SettingsBackupManager.hasStoragePermission(context)) {
            host.requestStoragePermission();
        }
        open = true;
        focusArea = FOCUS_FILES;
        fileSel = 0;
        actionSel = 0;
        backdrop.setVisibility(View.VISIBLE);
        backdrop.setAlpha(0f);
        backdrop.animate().alpha(1f).setDuration(170).start();
        updateStorageBar(SystemToolsManager.readStorageStats());
        updateFocusVisuals();
        rescanAsync();
    }

    void onStoragePermissionGranted() {
        if (open) rescanAsync();
    }

    void close() {
        if (!open) return;
        open = false;
        backdrop.animate().alpha(0f).setDuration(130)
                .withEndAction(() -> backdrop.setVisibility(View.GONE)).start();
        host.onStorageCleanerClosed();
    }

    boolean onKeyDown(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                close();
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusArea == FOCUS_FILES) {
                    if (fileSel > 0) {
                        fileSel--;
                        updateFocusVisuals();
                        scrollSelectedFileIntoView();
                    }
                } else {
                    if (actionSel > 0) {
                        actionSel--;
                        updateFocusVisuals();
                    }
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focusArea == FOCUS_FILES) {
                    if (fileSel < files.size() - 1) {
                        fileSel++;
                        updateFocusVisuals();
                        scrollSelectedFileIntoView();
                    }
                } else {
                    if (actionSel < ACTION_COUNT - 1) {
                        actionSel++;
                        updateFocusVisuals();
                    }
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focusArea == FOCUS_FILES) {
                    focusArea = FOCUS_ACTIONS;
                    updateFocusVisuals();
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focusArea == FOCUS_ACTIONS) {
                    focusArea = FOCUS_FILES;
                    updateFocusVisuals();
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (focusArea == FOCUS_FILES) {
                    if (!files.isEmpty()) {
                        executeAction(ACT_DELETE_SELECTED);
                    } else {
                        focusArea = FOCUS_ACTIONS;
                        actionSel = ACT_CLEAR_CACHE;
                        updateFocusVisuals();
                    }
                } else {
                    executeAction(actionSel);
                }
                return true;

            default:
                return true;
        }
    }

    private void rescanAsync() {
        if (scanning) return;
        scanning = true;
        scanStatusText.setText("Scanning safe folders...");
        io.execute(() -> {
            SystemToolsManager.StorageScanResult res = SystemToolsManager.scanSafeStorage(context.getApplicationContext());
            main.post(() -> {
                scanning = false;
                lastScan = res;
                updateStorageBar(res.stats);
                renderScanResult(res);
            });
        });
    }

    private void updateStorageBar(SystemToolsManager.StorageStats st) {
        storageSummaryText.setText("Used " + SystemToolsManager.formatSize(st.usedBytes)
                + "  \u2022  Total " + SystemToolsManager.formatSize(st.totalBytes)
                + "  \u2022  Free " + SystemToolsManager.formatSize(st.freeBytes)
                + " (" + st.usedPct + "%)");

        int fillColor = st.usedPct >= 90 ? 0xFFEF4444
                : (st.usedPct >= 75 ? 0xFFFBBF24 : 0xFF38BDF8);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(px(6));
        storageBarFill.setBackground(gd);

        storageBarTrack.post(() -> {
            int trackW = storageBarTrack.getWidth();
            if (trackW <= 0) return;
            int targetW = Math.max(px(12), Math.round((trackW * st.usedPct) / 100f));
            ViewGroup.LayoutParams lp = storageBarFill.getLayoutParams();
            lp.width = targetW;
            storageBarFill.setLayoutParams(lp);
        });
    }

    private void renderScanResult(SystemToolsManager.StorageScanResult res) {
        StringBuilder catSb = new StringBuilder();
        for (int i = 0; i < res.categories.size(); i++) {
            SystemToolsManager.CategorySummary c = res.categories.get(i);
            if (i > 0) catSb.append("   \u2022   ");
            catSb.append(c.name).append(": ").append(SystemToolsManager.formatSize(c.totalBytes));
        }
        categoryRow.setText(catSb.toString());

        files.clear();
        files.addAll(res.files);
        rowViews.clear();
        listContainer.removeAllViews();

        if (files.isEmpty()) {
            fileSel = 0;
            scanStatusText.setText("All scanned folders are clean");
            TextView empty = new TextView(context);
            empty.setText("No removable files found in safe folders.\nUse \"Manage Installed Apps (Fire OS)\" to clear third-party app caches.");
            empty.setTypeface(Fonts.outfit(context, 300));
            empty.setTextColor(0x99FFFFFF);
            empty.setTextSize(13f);
            empty.setLineSpacing(px(3), 1.2f);
            empty.setPadding(px(12), px(20), px(12), px(20));
            listContainer.addView(empty);
            focusArea = FOCUS_ACTIONS;
            actionSel = ACT_MANAGE_APPS;
        } else {
            fileSel = Math.max(0, Math.min(fileSel, files.size() - 1));
            scanStatusText.setText("Largest files (" + files.size() + " \u2022 "
                    + SystemToolsManager.formatSize(res.totalCleanableBytes) + " total)");
            for (int i = 0; i < files.size(); i++) {
                final int idx = i;
                SystemToolsManager.CleanableFile cf = files.get(i);
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(px(12), px(8), px(12), px(8));

                LinearLayout info = new LinearLayout(context);
                info.setOrientation(LinearLayout.VERTICAL);

                TextView name = new TextView(context);
                name.setText(cf.name);
                name.setTypeface(Fonts.outfit(context, 400));
                name.setTextColor(0xF2FFFFFF);
                name.setTextSize(13f);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                info.addView(name);

                TextView sub = new TextView(context);
                sub.setText(cf.category + "  \u2022  " + cf.displayPath);
                sub.setTypeface(Fonts.outfit(context, 300));
                sub.setTextColor(0x88FFFFFF);
                sub.setTextSize(10.5f);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.START);
                info.addView(sub);

                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView size = new TextView(context);
                size.setText(SystemToolsManager.formatSize(cf.sizeBytes));
                size.setTypeface(Fonts.outfit(context, 500));
                size.setTextColor(SystemToolsManager.CAT_APKS.equals(cf.category) ? 0xFFFDE68A : 0xFF7DD3FC);
                size.setTextSize(12f);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sLp.setMarginStart(px(10));
                row.addView(size, sLp);

                row.setOnClickListener(v -> {
                    if (!open) return;
                    focusArea = FOCUS_FILES;
                    fileSel = idx;
                    updateFocusVisuals();
                });

                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = px(4);
                listContainer.addView(row, rLp);
                rowViews.add(row);
            }
        }
        updateFocusVisuals();
    }

    private void updateFocusVisuals() {
        for (int i = 0; i < rowViews.size(); i++) {
            boolean sel = i == fileSel;
            rowViews.get(i).setBackgroundResource(sel
                    ? (focusArea == FOCUS_FILES ? R.drawable.menu_row_selected : R.drawable.chip_bg)
                    : 0);
        }
        for (int i = 0; i < ACTION_COUNT; i++) {
            boolean sel = focusArea == FOCUS_ACTIONS && i == actionSel;
            actionButtons[i].setBackgroundResource(sel ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
        }
    }

    private void scrollSelectedFileIntoView() {
        if (fileSel < 0 || fileSel >= rowViews.size()) return;
        final View target = rowViews.get(fileSel);
        listScroll.post(() -> {
            int top = target.getTop();
            int bottom = target.getBottom();
            int scrollY = listScroll.getScrollY();
            int height = listScroll.getHeight();
            if (top < scrollY) {
                listScroll.smoothScrollTo(0, top);
            } else if (bottom > scrollY + height) {
                listScroll.smoothScrollTo(0, bottom - height);
            }
        });
    }

    private void executeAction(int actionIdx) {
        switch (actionIdx) {
            case ACT_DELETE_SELECTED: {
                if (files.isEmpty() || fileSel < 0 || fileSel >= files.size()) {
                    Toast.makeText(context, "No file selected", Toast.LENGTH_SHORT).show();
                    return;
                }
                final SystemToolsManager.CleanableFile cf = files.get(fileSel);
                showConfirmDialog(
                        "Delete Selected File",
                        "Delete \"" + cf.name + "\" (" + SystemToolsManager.formatSize(cf.sizeBytes) + ")?",
                        cf.displayPath,
                        "Delete",
                        0xFFFF9B9B,
                        () -> io.execute(() -> {
                            SystemToolsManager.CleanActionResult r =
                                    SystemToolsManager.deleteSingleFile(context.getApplicationContext(), cf);
                            main.post(() -> {
                                Toast.makeText(context, r.message, Toast.LENGTH_SHORT).show();
                                rescanAsync();
                            });
                        })
                );
                break;
            }
            case ACT_DELETE_APKS: {
                String info = lastScan != null
                        ? (lastScan.apkCount + " files \u2022 " + SystemToolsManager.formatSize(lastScan.apkBytes))
                        : "Download/GlassDeck/apks/";
                showConfirmDialog(
                        "Delete All Downloaded APKs",
                        "Delete all downloaded Store APKs and leftover .part files?",
                        info,
                        "Delete All",
                        0xFFFF9B9B,
                        () -> io.execute(() -> {
                            SystemToolsManager.CleanActionResult r =
                                    SystemToolsManager.deleteAllDownloadedApks(context.getApplicationContext());
                            main.post(() -> {
                                Toast.makeText(context, r.message, Toast.LENGTH_SHORT).show();
                                rescanAsync();
                            });
                        })
                );
                break;
            }
            case ACT_CLEAR_CACHE: {
                String info = lastScan != null
                        ? (lastScan.cacheCount + " cached files \u2022 " + SystemToolsManager.formatSize(lastScan.cacheBytes))
                        : "GlassDeck internal & external cache";
                showConfirmDialog(
                        "Clear GlassDeck Cache",
                        "Clear GlassDeck's temporary preview and download cache?",
                        info,
                        "Clear Cache",
                        0xFFFDE68A,
                        () -> io.execute(() -> {
                            SystemToolsManager.CleanActionResult r =
                                    SystemToolsManager.clearGlassDeckCache(context.getApplicationContext());
                            main.post(() -> {
                                Toast.makeText(context, r.message, Toast.LENGTH_SHORT).show();
                                rescanAsync();
                            });
                        })
                );
                break;
            }
            case ACT_MANAGE_APPS:
                openManageInstalledApps();
                break;
        }
    }

    private void openManageInstalledApps() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            try {
                Intent fallback = new Intent(Settings.ACTION_APPLICATION_SETTINGS);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(fallback);
            } catch (Exception ex) {
                Toast.makeText(context, "Could not open Fire OS App Manager", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void showConfirmDialog(String titleText, String messageText, String metaText,
                                   String confirmLabel, int confirmColor, Runnable onConfirm) {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(24), px(22), px(24), px(20));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEB151822);
        bg.setCornerRadius(px(18));
        bg.setStroke(Math.max(1, px(1)), 0x33FFFFFF);
        panel.setBackground(bg);

        TextView title = new TextView(context);
        title.setTypeface(Fonts.outfit(context, 500));
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(19f);
        title.setText(titleText);
        panel.addView(title);

        TextView msg = new TextView(context);
        msg.setTypeface(Fonts.outfit(context, 300));
        msg.setTextColor(0xE6FFFFFF);
        msg.setTextSize(14f);
        msg.setLineSpacing(px(2), 1.2f);
        msg.setText(messageText);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = px(10);
        panel.addView(msg, msgLp);

        if (metaText != null && !metaText.isEmpty()) {
            TextView meta = new TextView(context);
            meta.setTypeface(Fonts.outfit(context, 300));
            meta.setTextColor(0xFF93C5FD);
            meta.setTextSize(12f);
            meta.setText(metaText);
            LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            metaLp.topMargin = px(8);
            panel.addView(meta, metaLp);
        }

        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = px(18);

        TextView btnCancel = makeConfirmButton("Cancel", 0xD9FFFFFF);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(38));
        cancelLp.setMarginEnd(px(10));
        btnRow.addView(btnCancel, cancelLp);

        TextView btnConfirm = makeConfirmButton(confirmLabel, confirmColor);
        btnRow.addView(btnConfirm, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(38)));
        panel.addView(btnRow, brLp);

        Dialog dialog = new Dialog(context, android.R.style.Theme_Translucent_NoTitleBar);
        dialog.setContentView(panel);
        dialog.setCancelable(true);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.55f);
            w.setGravity(Gravity.CENTER);
        }

        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnConfirm.setOnClickListener(v -> {
            dialog.dismiss();
            onConfirm.run();
        });

        dialog.show();
        if (w != null) {
            int width = Math.min(px(460),
                    context.getResources().getDisplayMetrics().widthPixels - px(64));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        btnCancel.requestFocus();
    }

    private TextView makeConfirmButton(String label, int textColor) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTypeface(Fonts.outfit(context, 400));
        tv.setTextSize(13f);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(true);
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setMinWidth(px(104));
        tv.setPadding(px(18), px(6), px(18), px(6));

        StateListDrawable sld = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0x47FFFFFF);
        focused.setCornerRadius(px(10));
        focused.setStroke(Math.max(1, Math.round(1.5f * d)), 0xCCFFFFFF);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0x1FFFFFFF);
        normal.setCornerRadius(px(10));
        normal.setStroke(Math.max(1, px(1)), 0x2EFFFFFF);
        sld.addState(new int[] {android.R.attr.state_focused}, focused);
        sld.addState(new int[] {android.R.attr.state_pressed}, focused);
        sld.addState(new int[0], normal);
        tv.setBackground(sld);
        return tv;
    }

    private int px(int dp) {
        return Math.round(dp * d);
    }
}
