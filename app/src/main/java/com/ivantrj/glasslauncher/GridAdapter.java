package com.ivantrj.glasslauncher;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class GridAdapter extends RecyclerView.Adapter<GridAdapter.Holder> {

    static final class Holder extends RecyclerView.ViewHolder {
        Holder(View v) { super(v); }
    }

    private final RecyclerView recycler;
    private List<AppInfo> apps = new ArrayList<>();
    private int focused = RecyclerView.NO_POSITION;
    private boolean arrangeMode;
    private boolean alwaysShowNames;
    private Tiles.Metrics metrics;

    GridAdapter(RecyclerView recycler) {
        this.recycler = recycler;
        setHasStableIds(true);
    }

    void setTileMetrics(Tiles.Metrics metrics) {
        this.metrics = metrics;
        notifyDataSetChanged();
    }

    void setApps(List<AppInfo> apps) {
        this.apps = apps;
        notifyDataSetChanged();
    }

    void setArrangeMode(boolean arrange) {
        if (this.arrangeMode == arrange) return;
        this.arrangeMode = arrange;
        apply(focused, focused != RecyclerView.NO_POSITION);
    }

    void setAlwaysShowNames(boolean always) {
        if (this.alwaysShowNames == always) return;
        this.alwaysShowNames = always;
        notifyDataSetChanged();
    }

    void swapItems(int a, int b) {
        if (a < 0 || b < 0 || a >= apps.size() || b >= apps.size() || a == b) return;
        Collections.swap(apps, a, b);
        notifyItemChanged(a);
        notifyItemChanged(b);
    }

    void replaceItem(int index, AppInfo item) {
        if (index < 0 || index >= apps.size()) return;
        apps.set(index, item);
        notifyItemChanged(index);
    }

    AppInfo get(int position) { return apps.get(position); }

    /** Pass NO_POSITION to clear focus. */
    void setFocused(int position) {
        if (position == focused) return;
        int old = focused;
        focused = position;
        apply(old, false);
        apply(position, true);
    }

    private void apply(int position, boolean on) {
        if (position == RecyclerView.NO_POSITION) return;
        RecyclerView.ViewHolder vh = recycler.findViewHolderForAdapterPosition(position);
        if (vh != null) Tiles.setFocused(vh.itemView, on, true, arrangeMode, alwaysShowNames);
    }

    @NonNull @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_tile, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Tiles.applyMetrics(holder.itemView, metrics);
        Tiles.bind(holder.itemView, apps.get(position));
        Tiles.setFocused(holder.itemView, position == focused, false, arrangeMode, alwaysShowNames);
    }

    @Override public int getItemCount() { return apps.size(); }

    @Override public long getItemId(int position) { return apps.get(position).packageName.hashCode(); }
}
