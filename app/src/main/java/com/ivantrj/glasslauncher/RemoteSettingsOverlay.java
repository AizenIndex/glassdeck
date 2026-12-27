package com.ivantrj.glasslauncher;

import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * D-pad-friendly overlay for:
 *  - Live Accessibility Service status badge + 1-click enable shortcut
 *  - Mouse Cursor settings (enable, trigger, speed, Test Cursor Now)
 *  - Simplified Bottom Remote Buttons remapper (master toggle + 4 direct 1-click rows)
 *  - Hide Fire TV Home Flash toggle for Fire OS 7 Home delay cover
 */
final class RemoteSettingsOverlay {

    interface Host {
        void onRemoteSettingsClosed();
    }

    private static final int MODE_MAIN = 0;
    private static final int MODE_PICK_ACTION = 1;

    private static final int SPEED_SLOW = 12;
    private static final int SPEED_NORMAL = 18;
    private static final int SPEED_FAST = 28;

    private static final String ACTION_DEFAULT = "__DEFAULT__";

    private static final String[][] BOTTOM_BUTTONS = new String[][] {
            {LauncherPrefs.PKG_PRIME_PRIMARY, "Prime Video Button"},
            {LauncherPrefs.PKG_NETFLIX, "Netflix Button"},
            {LauncherPrefs.PKG_AMAZON_MUSIC, "Amazon Music Button"},
            {LauncherPrefs.PKG_APPSTORE, "Apps Button"}
    };

    private static final class RowItem {
        final String id;
        final String title;
        final String subtitle;
        final String badge;
        final int badgeColor;
        final boolean isHeader;
        final String sourcePkg;
        final String sourceLabel;

        RowItem(String id, String title, String subtitle, String badge, int badgeColor,
                boolean isHeader, String sourcePkg, String sourceLabel) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
            this.badge = badge;
            this.badgeColor = badgeColor;
            this.isHeader = isHeader;
            this.sourcePkg = sourcePkg;
            this.sourceLabel = sourceLabel;
        }

        static RowItem header(String label) {
            return new RowItem("hdr_" + label, label, "", "", 0, true, null, null);
        }
    }

    private static final class PickerItem {
        final String label;
        final String subtitle;
        final String badge;
        final String value;

        PickerItem(String label, String subtitle, String badge, String value) {
            this.label = label;
            this.subtitle = subtitle;
            this.badge = badge;
            this.value = value;
        }
    }

    private final Context context;
    private final ViewGroup root;
    private final ExecutorService io;
    private final Handler main;
    private final Host host;
    private final float density;

    private final FrameLayout backdrop;
    private final TextView serviceBadge;
    private final ScrollView listScroll;
    private final LinearLayout listContainer;
    private final TextView detailTitle;
    private final TextView detailMeta;
    private final TextView detailBody;
    private final TextView detailHint;
    private final TextView actionBtn;

    // Modal picker sub-overlay
    private final FrameLayout subOverlay;
    private final TextView subTitle;
    private final TextView subSubtitle;
    private final ScrollView pickerScroll;
    private final LinearLayout pickerContainer;
    private final TextView subFooterHint;

    private final List<RowItem> rows = new ArrayList<>();
    private final List<View> rowViews = new ArrayList<>();
    private final List<PickerItem> pickerItems = new ArrayList<>();
    private final List<View> pickerViews = new ArrayList<>();

    private boolean open;
    private int mode = MODE_MAIN;
    private int selectedIdx = 0;
    private int pickerIdx = 0;

    private String pendingSourcePkg;
    private String pendingSourceLabel;

    RemoteSettingsOverlay(Context context, ViewGroup root, ExecutorService io, Handler main, Host host) {
        this.context = context;
        this.root = root;
        this.io = io;
        this.main = main;
        this.host = host;
        this.density = context.getResources().getDisplayMetrics().density;

        backdrop = new FrameLayout(context);
        backdrop.setBackgroundColor(0x99000000);
        backdrop.setVisibility(View.GONE);
        backdrop.setClickable(true);

        // Main panel (matches StoreOverlay 860x476dp canvas)
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.overlay_bg);
        int pad = dp(20);
        panel.setPadding(pad, pad, pad, pad);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(dp(860), dp(476), Gravity.CENTER);
        backdrop.addView(panel, panelLp);

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText("Remote & Cursor Settings");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(22f);
        title.setTypeface(Fonts.outfit(context, 400));
        TextView subtitle = new TextView(context);
        subtitle.setText("D-pad Up/Down navigate • Left/Right/OK change • Back close");
        subtitle.setTextColor(0x99FFFFFF);
        subtitle.setTextSize(12f);
        subtitle.setTypeface(Fonts.outfit(context, 300));
        titleCol.addView(title);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        titleCol.addView(subtitle, subLp);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        serviceBadge = new TextView(context);
        serviceBadge.setTextSize(12f);
        serviceBadge.setTypeface(Fonts.outfit(context, 500));
        serviceBadge.setPadding(dp(14), dp(7), dp(14), dp(7));
        serviceBadge.setGravity(Gravity.CENTER);
        serviceBadge.setOnClickListener(v -> openAccessibilitySettings());
        header.addView(serviceBadge);
        panel.addView(header);

        // Body split
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = dp(14);
        panel.addView(body, bodyLp);

        // Left scrollable list
        listScroll = new ScrollView(context);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setFocusable(false);
        listContainer = new LinearLayout(context);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(0, dp(2), 0, dp(10));
        listScroll.addView(listContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(listScroll, new LinearLayout.LayoutParams(dp(430), ViewGroup.LayoutParams.MATCH_PARENT));

        View divider = new View(context);
        divider.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT);
        divLp.setMarginStart(dp(16));
        divLp.setMarginEnd(dp(18));
        body.addView(divider, divLp);

        // Right detail pane
        LinearLayout detailPane = new LinearLayout(context);
        detailPane.setOrientation(LinearLayout.VERTICAL);
        detailPane.setPadding(0, dp(6), 0, dp(4));

        detailTitle = new TextView(context);
        detailTitle.setTextColor(0xFFFFFFFF);
        detailTitle.setTextSize(20f);
        detailTitle.setTypeface(Fonts.outfit(context, 400));
        detailPane.addView(detailTitle);

        detailMeta = new TextView(context);
        detailMeta.setTextColor(0xFF93C5FD);
        detailMeta.setTextSize(12.5f);
        detailMeta.setTypeface(Fonts.outfit(context, 400));
        LinearLayout.LayoutParams dmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dmLp.topMargin = dp(4);
        detailPane.addView(detailMeta, dmLp);

        detailBody = new TextView(context);
        detailBody.setTextColor(0xD9FFFFFF);
        detailBody.setTextSize(13.5f);
        detailBody.setLineSpacing(dp(3), 1.18f);
        detailBody.setTypeface(Fonts.outfit(context, 300));
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        dbLp.topMargin = dp(14);
        detailPane.addView(detailBody, dbLp);

        detailHint = new TextView(context);
        detailHint.setTextColor(0x99FFFFFF);
        detailHint.setTextSize(11.5f);
        detailHint.setTypeface(Fonts.outfit(context, 300));
        LinearLayout.LayoutParams dhLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dhLp.bottomMargin = dp(12);
        detailPane.addView(detailHint, dhLp);

        actionBtn = new TextView(context);
        actionBtn.setBackgroundResource(R.drawable.chip_selected_bg);
        actionBtn.setTextColor(0xFFFFFFFF);
        actionBtn.setTextSize(13f);
        actionBtn.setTypeface(Fonts.outfit(context, 400));
        actionBtn.setGravity(Gravity.CENTER);
        actionBtn.setPadding(dp(20), 0, dp(20), 0);
        actionBtn.setMinWidth(dp(180));
        actionBtn.setOnClickListener(v -> activateSelectedRow());
        detailPane.addView(actionBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));

        body.addView(detailPane, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Sub-overlay for Action / App Picker
        subOverlay = new FrameLayout(context);
        subOverlay.setBackgroundColor(0xBB000000);
        subOverlay.setVisibility(View.GONE);

        LinearLayout subCard = new LinearLayout(context);
        subCard.setOrientation(LinearLayout.VERTICAL);
        subCard.setBackgroundResource(R.drawable.overlay_bg);
        subCard.setPadding(dp(22), dp(20), dp(22), dp(18));
        FrameLayout.LayoutParams subCardLp = new FrameLayout.LayoutParams(dp(560), dp(410), Gravity.CENTER);
        subOverlay.addView(subCard, subCardLp);

        subTitle = new TextView(context);
        subTitle.setTextColor(0xFFFFFFFF);
        subTitle.setTextSize(20f);
        subTitle.setTypeface(Fonts.outfit(context, 400));
        subCard.addView(subTitle);

        subSubtitle = new TextView(context);
        subSubtitle.setTextColor(0xB3FFFFFF);
        subSubtitle.setTextSize(12.5f);
        subSubtitle.setTypeface(Fonts.outfit(context, 300));
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ssLp.topMargin = dp(3);
        ssLp.bottomMargin = dp(12);
        subCard.addView(subSubtitle, ssLp);

        pickerScroll = new ScrollView(context);
        pickerScroll.setVerticalScrollBarEnabled(false);
        pickerScroll.setFocusable(false);
        pickerContainer = new LinearLayout(context);
        pickerContainer.setOrientation(LinearLayout.VERTICAL);
        pickerScroll.addView(pickerContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        subCard.addView(pickerScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        subFooterHint = new TextView(context);
        subFooterHint.setTextColor(0x88FFFFFF);
        subFooterHint.setTextSize(11.5f);
        subFooterHint.setTypeface(Fonts.outfit(context, 300));
        subFooterHint.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams sfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sfLp.topMargin = dp(10);
        subCard.addView(subFooterHint, sfLp);

        backdrop.addView(subOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isOpen() {
        return open;
    }

    void open() {
        if (open) {
            refreshStatus();
            return;
        }
        open = true;
        mode = MODE_MAIN;
        subOverlay.setVisibility(View.GONE);
        rebuildList(null);
        selectedIdx = firstSelectableIndex();
        updateSelectionVisuals();

        backdrop.setVisibility(View.VISIBLE);
        backdrop.setAlpha(0f);
        backdrop.animate().alpha(1f).setDuration(170).start();
    }

    void close() {
        if (!open) return;
        open = false;
        mode = MODE_MAIN;
        subOverlay.setVisibility(View.GONE);
        backdrop.animate().alpha(0f).setDuration(130)
                .withEndAction(() -> backdrop.setVisibility(View.GONE)).start();
        host.onRemoteSettingsClosed();
    }

    void refreshStatus() {
        if (!open || mode != MODE_MAIN) return;
        String keepId = currentRowId();
        rebuildList(keepId);
        updateSelectionVisuals();
    }

    boolean onKeyDown(int keyCode) {
        if (!open) return false;

        if (mode == MODE_PICK_ACTION) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_BACK:
                    mode = MODE_MAIN;
                    subOverlay.setVisibility(View.GONE);
                    refreshStatus();
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (pickerIdx > 0) {
                        pickerIdx--;
                        updatePickerVisuals();
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (pickerIdx < pickerItems.size() - 1) {
                        pickerIdx++;
                        updatePickerVisuals();
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                case KeyEvent.KEYCODE_BUTTON_A:
                    if (pickerIdx >= 0 && pickerIdx < pickerItems.size()) {
                        onPickerSelected(pickerItems.get(pickerIdx));
                    }
                    return true;
                default:
                    return true;
            }
        }

        // MODE_MAIN
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                close();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                moveSelection(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                moveSelection(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                adjustSelectedRow(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                adjustSelectedRow(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                activateSelectedRow();
                return true;
            default:
                return true;
        }
    }

    // ---------------------------------------------------------------- main list

    private void rebuildList(String preserveId) {
        boolean svcRunning = HomeButtonService.isRunning();
        boolean svcEnabled = HomeButtonService.isServiceEnabledInSettings(context);

        if (svcRunning) {
            serviceBadge.setText("●  Service Active");
            serviceBadge.setTextColor(0xFFA6F4C5);
            serviceBadge.setBackground(pillDrawable(0x2822C55E, 0x664ADE80));
        } else if (svcEnabled) {
            serviceBadge.setText("●  Service Starting");
            serviceBadge.setTextColor(0xFFFDE68A);
            serviceBadge.setBackground(pillDrawable(0x28F59E0B, 0x66FBBF24));
        } else {
            serviceBadge.setText("●  Needs Enable");
            serviceBadge.setTextColor(0xFFFFB4B4);
            serviceBadge.setBackground(pillDrawable(0x28EF4444, 0x66F87171));
        }

        rows.clear();
        rows.add(new RowItem(
                "service_status",
                "Accessibility Service",
                svcRunning ? "Connected & filtering keys/gestures" : "Tap to open Accessibility Settings",
                svcRunning ? "Active" : "Needs Enable",
                svcRunning ? 0xFFA6F4C5 : 0xFFFFB4B4,
                false, null, null));

        rows.add(RowItem.header("MOUSE CURSOR"));
        boolean mouseEnabled = LauncherPrefs.isMouseEnabled(context);
        rows.add(new RowItem(
                "mouse_enabled",
                "Mouse Cursor",
                "Toggle virtual pointer with remote",
                mouseEnabled ? "On" : "Off",
                mouseEnabled ? 0xFFA6F4C5 : 0xB3FFFFFF,
                false, null, null));

        String trigger = LauncherPrefs.getMouseTrigger(context);
        boolean isHomeTrigger = LauncherPrefs.MOUSE_TRIGGER_DOUBLE_HOME.equals(trigger);
        rows.add(new RowItem(
                "mouse_trigger",
                "Cursor Trigger",
                "Double-press within 450ms",
                isHomeTrigger ? "2× Home" : "2× Play/Pause",
                0xFF7DD3FC,
                false, null, null));

        int speed = LauncherPrefs.getMouseSpeed(context);
        rows.add(new RowItem(
                "mouse_speed",
                "Cursor Speed",
                "Pointer speed & hold acceleration",
                speedLabel(speed),
                0xFF7DD3FC,
                false, null, null));

        rows.add(new RowItem(
                "test_cursor",
                "Test Cursor Now",
                "Show or hide the mouse cursor immediately",
                "Launch",
                0xFFFDE68A,
                false, null, null));

        rows.add(RowItem.header("BOTTOM REMOTE BUTTONS"));
        boolean hideHomeFlash = LauncherPrefs.isHideHomeFlashEnabled(context);
        rows.add(new RowItem(
                "hide_home_flash",
                "Hide Fire TV Home Flash",
                "Cover Amazon Home until GlassDeck regains focus",
                hideHomeFlash ? "On" : "Off",
                hideHomeFlash ? 0xFFA6F4C5 : 0xB3FFFFFF,
                false, null, null));

        boolean longPressMenuHome = LauncherPrefs.isLongPressMenuHomeEnabled(context);
        rows.add(new RowItem(
                "long_press_menu_home",
                "Long-Press Menu (≡) for Instant Home",
                "Hold Menu (~450ms) inside any app to jump straight Home with zero flash",
                longPressMenuHome ? "On" : "Off",
                longPressMenuHome ? 0xFFA6F4C5 : 0xB3FFFFFF,
                false, null, null));

        boolean remapperEnabled = LauncherPrefs.isRemapperEnabled(context);
        rows.add(new RowItem(
                "remapper_enabled",
                "Button Remapper",
                "Master switch for the 4 buttons below",
                remapperEnabled ? "On" : "Off",
                remapperEnabled ? 0xFFA6F4C5 : 0xB3FFFFFF,
                false, null, null));

        Map<String, String> appMap = LauncherPrefs.getAppButtonRedirects(context);
        for (String[] btn : BOTTOM_BUTTONS) {
            String pkg = btn[0];
            String label = btn[1];
            String mapped = appMap.get(pkg);
            boolean hasRemap = mapped != null && !mapped.isEmpty();
            String badge = hasRemap ? formatShortAction(mapped) : "Default";
            int badgeColor = hasRemap ? 0xFF7DD3FC : 0xB3FFFFFF;
            rows.add(new RowItem(
                    "btn_" + pkg,
                    label,
                    hasRemap ? "Remapped to " + badge : "Opens its default app",
                    badge,
                    badgeColor,
                    false, pkg, label));
        }

        // Render rows
        listContainer.removeAllViews();
        rowViews.clear();
        for (int i = 0; i < rows.size(); i++) {
            final int pos = i;
            RowItem item = rows.get(i);
            if (item.isHeader) {
                TextView hdr = new TextView(context);
                hdr.setText(item.title);
                hdr.setTextColor(0x80FFFFFF);
                hdr.setTextSize(10.5f);
                hdr.setLetterSpacing(0.10f);
                hdr.setTypeface(Fonts.outfit(context, 600));
                hdr.setPadding(dp(12), dp(12), dp(12), dp(4));
                listContainer.addView(hdr);
                rowViews.add(hdr);
            } else {
                LinearLayout row = buildRowView(item.title, item.subtitle, item.badge, item.badgeColor);
                row.setOnClickListener(v -> {
                    selectedIdx = pos;
                    updateSelectionVisuals();
                    activateSelectedRow();
                });
                listContainer.addView(row);
                rowViews.add(row);
            }
        }

        if (preserveId != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (!rows.get(i).isHeader && preserveId.equals(rows.get(i).id)) {
                    selectedIdx = i;
                    return;
                }
            }
        }
        if (selectedIdx < 0 || selectedIdx >= rows.size() || rows.get(selectedIdx).isHeader) {
            selectedIdx = firstSelectableIndex();
        }
    }

    private LinearLayout buildRowView(String titleText, String subtitleText, String badgeText, int badgeColor) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        row.setMinimumHeight(dp(50));

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(context);
        t.setText(titleText);
        t.setTextColor(0xF2FFFFFF);
        t.setTextSize(14f);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setTypeface(Fonts.outfit(context, 400));
        textCol.addView(t);

        if (subtitleText != null && !subtitleText.isEmpty()) {
            TextView s = new TextView(context);
            s.setText(subtitleText);
            s.setTextColor(0x88FFFFFF);
            s.setTextSize(11f);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setTypeface(Fonts.outfit(context, 300));
            textCol.addView(s);
        }

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.setMarginEnd(dp(8));
        row.addView(textCol, colLp);

        if (badgeText != null && !badgeText.isEmpty()) {
            TextView b = new TextView(context);
            b.setText(badgeText);
            b.setTextColor(badgeColor);
            b.setTextSize(11f);
            b.setTypeface(Fonts.outfit(context, 400));
            b.setBackgroundResource(R.drawable.badge_bg);
            b.setPadding(dp(9), dp(4), dp(9), dp(4));
            b.setSingleLine(true);
            b.setMaxWidth(dp(150));
            b.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(b);
        }

        return row;
    }

    private void updateSelectionVisuals() {
        for (int i = 0; i < rowViews.size(); i++) {
            if (rows.get(i).isHeader) continue;
            rowViews.get(i).setBackgroundResource(i == selectedIdx ? R.drawable.menu_row_selected : 0);
        }
        if (selectedIdx >= 0 && selectedIdx < rowViews.size()) {
            View v = rowViews.get(selectedIdx);
            listScroll.post(() -> {
                int top = v.getTop();
                int bottom = v.getBottom();
                int scrollY = listScroll.getScrollY();
                int height = listScroll.getHeight();
                if (top < scrollY) {
                    listScroll.smoothScrollTo(0, Math.max(0, top - dp(12)));
                } else if (bottom > scrollY + height) {
                    listScroll.smoothScrollTo(0, Math.max(0, bottom - height + dp(12)));
                }
            });
            bindDetailPane(rows.get(selectedIdx));
        }
    }

    private void bindDetailPane(RowItem item) {
        if (item == null) return;
        detailTitle.setText(item.title);
        detailMeta.setText(item.badge.isEmpty() ? "" : ("Current: " + item.badge));
        actionBtn.setVisibility(View.VISIBLE);
        actionBtn.setTextColor(0xFFFFFFFF);

        if (item.id.equals("service_status")) {
            boolean active = HomeButtonService.isRunning();
            detailBody.setText(active
                    ? "GlassDeck Home & Remote Service is active and ready.\n\n• Home button redirects to GlassDeck\n• Built-in Mouse Cursor overlay & clicks enabled\n• Bottom remote button remaps active"
                    : "The Accessibility Service must be enabled once in Fire TV Settings for:\n\n• Built-in Mouse Cursor overlay & clicks\n• Bottom remote button remaps\n• Home button redirect");
            detailHint.setText("Press OK to open Accessibility Settings.");
            actionBtn.setText(active ? "Open Accessibility Settings" : "Enable Accessibility Service");
        } else if (item.id.equals("mouse_enabled")) {
            detailBody.setText("Enables or disables the double-press trigger for the built-in mouse cursor.\n\nWhen Cursor Mode is active:\n• D-pad moves smoothly with hold acceleration\n• OK / Enter taps at the cursor tip\n• Rewind / Fast Forward scrolls vertically\n• Back ALWAYS exits Cursor Mode immediately");
            detailHint.setText("Press Left, Right, or OK to toggle.");
            actionBtn.setText(LauncherPrefs.isMouseEnabled(context) ? "Turn Off Cursor Toggle" : "Turn On Cursor Toggle");
        } else if (item.id.equals("mouse_trigger")) {
            detailBody.setText("Choose how to toggle the mouse cursor from anywhere in Fire TV:\n\n• Double-Press Play/Pause (Recommended): Most reliable on Fire OS 7. Single-press still plays/pauses normally.\n• Double-Press Home: Double-press Home within 450ms. Single-press still returns to GlassDeck.");
            detailHint.setText("Press Left, Right, or OK to switch trigger.");
            actionBtn.setText("Switch Trigger");
        } else if (item.id.equals("mouse_speed")) {
            detailBody.setText("Controls base movement speed and acceleration ramp while holding D-pad directions.\n\n• Slow (12): Fine precision for small web controls\n• Normal (18): Balanced for TV apps & browsers\n• Fast (28): Quick traversal across 1080p screens");
            detailHint.setText("Press Left, Right, or OK to cycle speed.");
            actionBtn.setText("Cycle Speed");
        } else if (item.id.equals("test_cursor")) {
            detailBody.setText("Immediately toggles the mouse cursor overlay using TYPE_ACCESSIBILITY_OVERLAY (no \"Draw over other apps\" permission required on Fire OS 7).\n\nMove with D-pad, click with OK, scroll with RW/FF, and press Back to exit.");
            detailHint.setText("Requires Accessibility Service to be active.");
            actionBtn.setText("Test Cursor Now");
        } else if (item.id.equals("hide_home_flash")) {
            detailBody.setText("On Fire OS 7, pressing the Home button enforces a delay while Amazon's Home screen tries to show.\n\nWhen enabled, a solid black cover hides Amazon's Home screen until GlassDeck genuinely regains focus (with a 2-second safety auto-dismiss).\n\nTip: Long-Press Menu (≡) or the remapped Apps button jumps straight Home with zero flash.");
            detailHint.setText("Press Left, Right, or OK to toggle.");
            actionBtn.setText(LauncherPrefs.isHideHomeFlashEnabled(context) ? "Turn Off Home Flash Cover" : "Turn On Home Flash Cover");
        } else if (item.id.equals("long_press_menu_home")) {
            detailBody.setText("Hold the Menu (≡) button for ~450ms inside any app to jump straight back to GlassDeck with zero flash.\n\nNormal short taps of Menu keep working inside every app with zero delay.");
            detailHint.setText("Press Left, Right, or OK to toggle.");
            actionBtn.setText(LauncherPrefs.isLongPressMenuHomeEnabled(context) ? "Turn Off Long-Press Menu Home" : "Turn On Long-Press Menu Home");
        } else if (item.id.equals("remapper_enabled")) {
            detailBody.setText("Turns remapping On or Off for all 4 bottom remote buttons below.\n\nClicking any of those apps directly from GlassDeck tiles still opens the real app normally (bypassed for 4 seconds).");
            detailHint.setText("Press Left, Right, or OK to toggle.");
            actionBtn.setText(LauncherPrefs.isRemapperEnabled(context) ? "Turn Off Remapper" : "Turn On Remapper");
        } else if (item.sourcePkg != null) {
            detailBody.setText("Choose what happens when you press " + item.title + " on the Fire TV remote.\n\nCurrent assignment: " + item.badge
                    + "\n\nYou can set it to Default (no remap), Toggle Mouse Cursor, Go to Home Screen, or any installed app.");
            detailHint.setText("Press OK to choose what this button opens.");
            actionBtn.setText("Change Assignment");
        }
    }

    private void moveSelection(int dir) {
        int i = selectedIdx + dir;
        while (i >= 0 && i < rows.size()) {
            if (!rows.get(i).isHeader) {
                selectedIdx = i;
                updateSelectionVisuals();
                return;
            }
            i += dir;
        }
    }

    private int firstSelectableIndex() {
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).isHeader) return i;
        }
        return 0;
    }

    private String currentRowId() {
        if (selectedIdx >= 0 && selectedIdx < rows.size()) {
            return rows.get(selectedIdx).id;
        }
        return null;
    }

    private void adjustSelectedRow(int dir) {
        if (selectedIdx < 0 || selectedIdx >= rows.size()) return;
        RowItem item = rows.get(selectedIdx);
        switch (item.id) {
            case "mouse_enabled":
                LauncherPrefs.setMouseEnabled(context, !LauncherPrefs.isMouseEnabled(context));
                refreshStatus();
                break;
            case "mouse_trigger": {
                String cur = LauncherPrefs.getMouseTrigger(context);
                String next = LauncherPrefs.MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE.equals(cur)
                        ? LauncherPrefs.MOUSE_TRIGGER_DOUBLE_HOME
                        : LauncherPrefs.MOUSE_TRIGGER_DOUBLE_PLAY_PAUSE;
                LauncherPrefs.setMouseTrigger(context, next);
                refreshStatus();
                break;
            }
            case "mouse_speed": {
                int[] speeds = new int[] {SPEED_SLOW, SPEED_NORMAL, SPEED_FAST};
                int cur = LauncherPrefs.getMouseSpeed(context);
                int idx = cur <= 14 ? 0 : (cur <= 22 ? 1 : 2);
                int nextIdx = (idx + dir + speeds.length) % speeds.length;
                LauncherPrefs.setMouseSpeed(context, speeds[nextIdx]);
                refreshStatus();
                break;
            }
            case "hide_home_flash":
                LauncherPrefs.setHideHomeFlashEnabled(context, !LauncherPrefs.isHideHomeFlashEnabled(context));
                refreshStatus();
                break;
            case "long_press_menu_home":
                LauncherPrefs.setLongPressMenuHomeEnabled(context, !LauncherPrefs.isLongPressMenuHomeEnabled(context));
                refreshStatus();
                break;
            case "remapper_enabled":
                LauncherPrefs.setRemapperEnabled(context, !LauncherPrefs.isRemapperEnabled(context));
                refreshStatus();
                break;
        }
    }

    private void activateSelectedRow() {
        if (selectedIdx < 0 || selectedIdx >= rows.size()) return;
        RowItem item = rows.get(selectedIdx);
        switch (item.id) {
            case "service_status":
                openAccessibilitySettings();
                break;
            case "mouse_enabled":
            case "mouse_trigger":
            case "mouse_speed":
            case "hide_home_flash":
            case "long_press_menu_home":
            case "remapper_enabled":
                adjustSelectedRow(1);
                break;
            case "test_cursor":
                if (!HomeButtonService.isRunning()) {
                    Toast.makeText(context, "Enable Accessibility Service first", Toast.LENGTH_SHORT).show();
                    openAccessibilitySettings();
                    return;
                }
                Toast.makeText(context, "Toggling mouse cursor (Back exits)", Toast.LENGTH_SHORT).show();
                HomeButtonService.toggleCursorNow(context);
                break;
            default:
                if (item.sourcePkg != null) {
                    openButtonPicker(item.sourcePkg, item.sourceLabel);
                }
                break;
        }
    }

    private void openAccessibilitySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Exception e) {
            try {
                context.startActivity(new Intent(Settings.ACTION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
                Toast.makeText(context, "Could not open Accessibility Settings", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ---------------------------------------------------------------- single picker

    private void openButtonPicker(String sourcePkg, String sourceLabel) {
        mode = MODE_PICK_ACTION;
        pendingSourcePkg = sourcePkg;
        pendingSourceLabel = sourceLabel;
        pickerIdx = 0;

        subTitle.setText(sourceLabel);
        subSubtitle.setText("Choose what pressing this remote button should open");
        pickerScroll.setVisibility(View.VISIBLE);
        subFooterHint.setText("D-pad Up/Down to browse  •  OK to save  •  Back to cancel");
        subOverlay.setVisibility(View.VISIBLE);

        String currentMapped = LauncherPrefs.getAppButtonRedirects(context).get(sourcePkg);

        pickerItems.clear();
        pickerItems.add(new PickerItem(
                "Default (No Remap)",
                "Clear custom remap for this button",
                (currentMapped == null || currentMapped.isEmpty()) ? "Current" : "Reset",
                ACTION_DEFAULT));
        pickerItems.add(new PickerItem(
                "Toggle Mouse Cursor",
                "Show or hide the built-in pointer overlay",
                LauncherPrefs.ACTION_TOGGLE_MOUSE.equals(currentMapped) ? "Current" : "Action",
                LauncherPrefs.ACTION_TOGGLE_MOUSE));
        pickerItems.add(new PickerItem(
                "Go to Home Screen",
                "Return immediately to GlassDeck",
                LauncherPrefs.ACTION_HOME.equals(currentMapped) ? "Current" : "Action",
                LauncherPrefs.ACTION_HOME));
        renderPickerItems();

        io.execute(() -> {
            List<AppLoader.ManageEntry> all = new ArrayList<>(AppLoader.loadAllForManage(context));
            Collections.sort(all, (a, b) -> {
                String la = a.label != null ? a.label : "";
                String lb = b.label != null ? b.label : "";
                return la.compareToIgnoreCase(lb);
            });
            main.post(() -> {
                if (!open || mode != MODE_PICK_ACTION || !sourcePkg.equals(pendingSourcePkg)) return;
                String nowMapped = LauncherPrefs.getAppButtonRedirects(context).get(sourcePkg);
                for (AppLoader.ManageEntry entry : all) {
                    if (entry.packageName.equals(sourcePkg)) continue;
                    String action = LauncherPrefs.ACTION_APP_PREFIX + entry.packageName;
                    boolean isCurrent = action.equals(nowMapped);
                    pickerItems.add(new PickerItem(
                            entry.label,
                            "",
                            isCurrent ? "Current" : "App",
                            action));
                }
                renderPickerItems();
            });
        });
    }

    private void renderPickerItems() {
        pickerContainer.removeAllViews();
        pickerViews.clear();
        for (int i = 0; i < pickerItems.size(); i++) {
            final int pos = i;
            PickerItem p = pickerItems.get(i);
            int badgeColor = "Current".equals(p.badge) ? 0xFFA6F4C5 : 0xFF7DD3FC;
            LinearLayout row = buildRowView(p.label, p.subtitle, p.badge, badgeColor);
            row.setOnClickListener(v -> {
                pickerIdx = pos;
                updatePickerVisuals();
                onPickerSelected(p);
            });
            pickerContainer.addView(row);
            pickerViews.add(row);
        }
        pickerIdx = Math.max(0, Math.min(pickerIdx, Math.max(0, pickerItems.size() - 1)));
        updatePickerVisuals();
    }

    private void updatePickerVisuals() {
        for (int i = 0; i < pickerViews.size(); i++) {
            pickerViews.get(i).setBackgroundResource(i == pickerIdx ? R.drawable.menu_row_selected : 0);
        }
        if (pickerIdx >= 0 && pickerIdx < pickerViews.size()) {
            View v = pickerViews.get(pickerIdx);
            pickerScroll.post(() -> {
                int top = v.getTop();
                int bottom = v.getBottom();
                int scrollY = pickerScroll.getScrollY();
                int height = pickerScroll.getHeight();
                if (top < scrollY) {
                    pickerScroll.smoothScrollTo(0, Math.max(0, top - dp(8)));
                } else if (bottom > scrollY + height) {
                    pickerScroll.smoothScrollTo(0, Math.max(0, bottom - height + dp(8)));
                }
            });
        }
    }

    private void onPickerSelected(PickerItem item) {
        if (pendingSourcePkg == null) return;
        if (ACTION_DEFAULT.equals(item.value)) {
            LauncherPrefs.removeAppButtonRedirect(context, pendingSourcePkg);
            Toast.makeText(context, pendingSourceLabel + " → Default", Toast.LENGTH_SHORT).show();
        } else {
            LauncherPrefs.setAppButtonRedirect(context, pendingSourcePkg, item.value);
            Toast.makeText(context, pendingSourceLabel + " → " + item.label, Toast.LENGTH_SHORT).show();
        }
        mode = MODE_MAIN;
        subOverlay.setVisibility(View.GONE);
        refreshStatus();
    }

    // ---------------------------------------------------------------- helpers

    private String formatShortAction(String action) {
        if (LauncherPrefs.ACTION_HOME.equals(action)) return "Go to Home Screen";
        if (LauncherPrefs.ACTION_TOGGLE_MOUSE.equals(action)) return "Toggle Mouse Cursor";
        return LauncherPrefs.formatActionLabel(context, action);
    }

    private static String speedLabel(int speed) {
        if (speed <= 14) return "Slow (" + speed + ")";
        if (speed <= 22) return "Normal (" + speed + ")";
        return "Fast (" + speed + ")";
    }

    private GradientDrawable pillDrawable(int fillColor, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(16));
        gd.setColor(fillColor);
        gd.setStroke(dp(1), strokeColor);
        return gd;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
