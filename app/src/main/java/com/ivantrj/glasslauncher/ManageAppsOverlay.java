package com.ivantrj.glasslauncher;

import android.content.Context;
import android.os.Handler;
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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Centered glass dialog for showing/hiding apps and pinning/unpinning them to the top Dock.
 */
final class ManageAppsOverlay {

    interface Host {
        void onAppsConfigurationChanged();
        void onManageAppsClosed();
    }

    private final Context context;
    private final View container;
    private final RecyclerView list;
    private final TextView subtitleView;
    private final ExecutorService io;
    private final Handler main;
    private final Host host;
    private final Adapter adapter;

    private boolean open;
    private boolean dirty;

    ManageAppsOverlay(
            Context context,
            View container,
            RecyclerView list,
            TextView titleView,
            TextView subtitleView,
            ExecutorService io,
            Handler main,
            Host host
    ) {
        this.context = context;
        this.container = container;
        this.list = list;
        this.subtitleView = subtitleView;
        this.io = io;
        this.main = main;
        this.host = host;

        titleView.setTypeface(Fonts.outfit(context, 400));
        subtitleView.setTypeface(Fonts.outfit(context, 300));

        this.adapter = new Adapter();
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setItemAnimator(null);
        list.setAdapter(adapter);
    }

    boolean isOpen() {
        return open;
    }

    void open() {
        dirty = false;
        updateSubtitle(LauncherPrefs.getSavedDockOrder(context).size());
        container.setVisibility(View.VISIBLE);
        container.setAlpha(0f);
        container.setScaleX(0.97f);
        container.setScaleY(0.97f);
        container.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start();
        open = true;

        io.execute(() -> {
            List<AppLoader.ManageEntry> entries = AppLoader.loadAllForManage(context);
            main.post(() -> {
                if (!open) return;
                adapter.setEntries(entries);
                updateSubtitle(countDocked(entries));
            });
        });
    }

    void close() {
        if (!open) return;
        open = false;
        container.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(140)
                .withEndAction(() -> container.setVisibility(View.GONE)).start();
        if (dirty) host.onAppsConfigurationChanged();
        host.onManageAppsClosed();
    }

    boolean onKeyDown(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (adapter.selectedRow > 0) {
                    adapter.moveRow(adapter.selectedRow - 1);
                    list.smoothScrollToPosition(adapter.selectedRow);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (adapter.selectedRow < adapter.getItemCount() - 1) {
                    adapter.moveRow(adapter.selectedRow + 1);
                    list.smoothScrollToPosition(adapter.selectedRow);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                adapter.setCol(0);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                adapter.setCol(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                toggleFocusedAction();
                return true;
            case KeyEvent.KEYCODE_BACK:
                close();
                return true;
            default:
                return true;
        }
    }

    private void toggleFocusedAction() {
        AppLoader.ManageEntry entry = adapter.current();
        if (entry == null) return;
        if (adapter.selectedCol == 0) {
            boolean newHidden = !entry.hidden;
            LauncherPrefs.setAppHidden(context, entry.packageName, newHidden);
            entry.hidden = newHidden;
            if (newHidden) entry.docked = false;
            dirty = true;
            adapter.notifyItemChanged(adapter.selectedRow);
            updateSubtitle(countDocked(adapter.entries));
        } else {
            Boolean res = LauncherPrefs.toggleDockPin(context, entry.packageName);
            if (res == null) {
                Toast.makeText(context, "Dock is full (max " + LauncherPrefs.getDockCount(context) + " apps)", Toast.LENGTH_SHORT).show();
                return;
            }
            entry.docked = res;
            if (res) entry.hidden = false;
            dirty = true;
            adapter.notifyItemChanged(adapter.selectedRow);
            updateSubtitle(countDocked(adapter.entries));
        }
        host.onAppsConfigurationChanged();
    }

    private int countDocked(List<AppLoader.ManageEntry> entries) {
        int c = 0;
        for (AppLoader.ManageEntry e : entries) if (e.docked) c++;
        return c;
    }

    private void updateSubtitle(int dockCount) {
        subtitleView.setText("Dock: " + dockCount + " / " + LauncherPrefs.getDockCount(context)
                + " pinned  •  Left/Right to choose, OK to toggle, Back to close");
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        List<AppLoader.ManageEntry> entries = new ArrayList<>();
        int selectedRow = 0;
        int selectedCol = 0; // 0 = visibility, 1 = dock pin

        void setEntries(List<AppLoader.ManageEntry> list) {
            entries = list;
            selectedRow = 0;
            notifyDataSetChanged();
        }

        void moveRow(int newRow) {
            int old = selectedRow;
            selectedRow = newRow;
            if (old >= 0 && old < entries.size()) notifyItemChanged(old);
            if (newRow >= 0 && newRow < entries.size()) notifyItemChanged(newRow);
        }

        void setCol(int col) {
            if (selectedCol == col) return;
            selectedCol = col;
            if (selectedRow >= 0 && selectedRow < entries.size()) notifyItemChanged(selectedRow);
        }

        AppLoader.ManageEntry current() {
            return selectedRow >= 0 && selectedRow < entries.size() ? entries.get(selectedRow) : null;
        }

        @NonNull @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_manage_app, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            AppLoader.ManageEntry e = entries.get(position);
            boolean rowFocused = position == selectedRow;
            h.itemView.setBackgroundResource(rowFocused ? R.drawable.menu_row_selected : 0);
            h.icon.setImageDrawable(e.icon);
            h.icon.setAlpha(e.hidden ? 0.4f : 1f);
            h.label.setText(e.label);
            h.label.setTextColor(e.hidden ? 0x77FFFFFF : 0xF2FFFFFF);
            h.pkg.setText((e.isTvApp ? "TV" : "Android") + "  •  " + e.packageName);

            h.btnVisibility.setText(e.hidden ? "Hidden" : "Visible");
            h.btnVisibility.setTextColor(e.hidden ? 0xFFFF9B9B : 0xFFA6F4C5);
            h.btnVisibility.setBackgroundResource(rowFocused && selectedCol == 0
                    ? R.drawable.chip_selected_bg : R.drawable.chip_bg);

            h.btnDock.setText(e.docked ? "Pinned ✓" : "Pin to Dock");
            h.btnDock.setTextColor(e.docked ? 0xFF93C5FD : 0xD9FFFFFF);
            h.btnDock.setBackgroundResource(rowFocused && selectedCol == 1
                    ? R.drawable.chip_selected_bg : R.drawable.chip_bg);
        }

        @Override public int getItemCount() { return entries.size(); }

        final class Holder extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView label, pkg, btnVisibility, btnDock;

            Holder(View v) {
                super(v);
                icon = v.findViewById(R.id.appIcon);
                label = v.findViewById(R.id.appLabel);
                pkg = v.findViewById(R.id.appPkg);
                btnVisibility = v.findViewById(R.id.btnVisibility);
                btnDock = v.findViewById(R.id.btnDock);
                label.setTypeface(Fonts.outfit(context, 400));
                pkg.setTypeface(Fonts.outfit(context, 300));
                btnVisibility.setTypeface(Fonts.outfit(context, 400));
                btnDock.setTypeface(Fonts.outfit(context, 400));
            }
        }
    }
}
