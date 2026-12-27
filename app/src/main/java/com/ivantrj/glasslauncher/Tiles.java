package com.ivantrj.glasslauncher;

import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Shared binding and focus visuals for dock and grid tiles (both use item_tile.xml). */
final class Tiles {
    static final float FOCUS_SCALE = 1.08f;
    static final float ARRANGE_SCALE = 1.13f;
    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(1.6f);

    static final class Metrics {
        final int columns;
        final int cellW;
        final int cellH;
        final int gutter;
        final int tileW;
        final int tileH;
        final int tileTop;
        final int iconSize;
        final int labelTop;
        final float labelSp;
        final int bandPadV;
        final int bandPadH;
        final boolean isDock;

        private Metrics(int columns, int cellW, int cellH, int gutter, int tileW, int tileH,
                        int tileTop, int iconSize, int labelTop, float labelSp,
                        int bandPadV, int bandPadH, boolean isDock) {
            this.columns = columns;
            this.cellW = cellW;
            this.cellH = cellH;
            this.gutter = gutter;
            this.tileW = tileW;
            this.tileH = tileH;
            this.tileTop = tileTop;
            this.iconSize = iconSize;
            this.labelTop = labelTop;
            this.labelSp = labelSp;
            this.bandPadV = bandPadV;
            this.bandPadH = bandPadH;
            this.isDock = isDock;
        }

        static Metrics forDock(float density, int count) {
            int safeCount = Math.max(1, count);
            int containerW = Math.round(816f * density);
            int cellW = Math.max(1, containerW / safeCount);
            int gutterDp = safeCount <= 4 ? 12 : safeCount == 5 ? 10 : safeCount == 6 ? 8 : safeCount == 7 ? 7 : 6;
            int gutter = Math.round(gutterDp * density);
            int tileW = Math.max(1, cellW - 2 * gutter);
            int tileH = Math.max(1, Math.round(tileW * 9f / 16f));
            float tileHdp = tileH / density;
            // Tightly hug the dock tiles with proportional vertical & horizontal padding (12-16dp)
            int padVdp = Math.max(12, Math.min(16, Math.round(tileHdp * 0.16f)));
            int padHdp = Math.max(12, Math.min(16, Math.round(tileHdp * 0.18f)));
            int bandPadV = Math.round(padVdp * density);
            int bandPadH = Math.round(padHdp * density);
            int cellH = tileH;
            int tileTop = 0;
            int iconSize = Math.max(Math.round(24f * density), Math.round(tileH * 0.54f));
            int labelTop = tileH + Math.round(8f * density);
            float labelSp = safeCount <= 5 ? 13f : safeCount == 6 ? 12f : 11f;
            return new Metrics(safeCount, cellW, cellH, gutter, tileW, tileH, tileTop, iconSize, labelTop, labelSp,
                    bandPadV, bandPadH, true);
        }

        static Metrics forGrid(float density, int columns) {
            int safeCols = Math.max(1, columns);
            int containerW = Math.round(816f * density);
            int cellW = Math.max(1, containerW / safeCols);
            int gutterDp = safeCols <= 4 ? 12 : safeCols == 5 ? 10 : safeCols == 6 ? 8 : 7;
            int gutter = Math.round(gutterDp * density);
            int tileW = Math.max(1, cellW - 2 * gutter);
            int tileH = Math.max(1, Math.round(tileW * 9f / 16f));
            int tileTop = Math.round(10f * density);
            int cellH = tileTop + tileH + Math.round(33f * density);
            int iconSize = Math.max(Math.round(24f * density), Math.round(tileH * 0.54f));
            int labelTop = tileTop + tileH + Math.round(10f * density);
            float labelSp = safeCols <= 5 ? 13f : safeCols == 6 ? 12f : 11f;
            return new Metrics(safeCols, cellW, cellH, gutter, tileW, tileH, tileTop, iconSize, labelTop, labelSp,
                    0, 0, false);
        }
    }

    static void applyMetrics(View cell, Metrics m) {
        if (m == null) return;
        ViewGroup.LayoutParams cellLp = cell.getLayoutParams();
        if (cellLp != null) {
            cellLp.width = m.cellW;
            cellLp.height = m.cellH;
            cell.setLayoutParams(cellLp);
        }
        View tile = cell.findViewById(R.id.tile);
        FrameLayout.LayoutParams tileLp = (FrameLayout.LayoutParams) tile.getLayoutParams();
        tileLp.width = m.tileW;
        tileLp.height = m.tileH;
        tileLp.setMarginStart(m.gutter);
        tileLp.topMargin = m.tileTop;
        tile.setLayoutParams(tileLp);

        ImageView icon = cell.findViewById(R.id.icon);
        FrameLayout.LayoutParams iconLp = (FrameLayout.LayoutParams) icon.getLayoutParams();
        iconLp.width = m.iconSize;
        iconLp.height = m.iconSize;
        icon.setLayoutParams(iconLp);

        TextView label = cell.findViewById(R.id.label);
        if (m.isDock) {
            label.setVisibility(View.GONE);
        } else {
            label.setVisibility(View.VISIBLE);
            FrameLayout.LayoutParams labelLp = (FrameLayout.LayoutParams) label.getLayoutParams();
            labelLp.topMargin = m.labelTop;
            label.setLayoutParams(labelLp);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, m.labelSp);
        }
    }

    static void bind(View cell, AppInfo app) {
        View tile = cell.findViewById(R.id.tile);
        ImageView banner = cell.findViewById(R.id.banner);
        ImageView icon = cell.findViewById(R.id.icon);
        TextView label = cell.findViewById(R.id.label);
        tile.setClipToOutline(true);
        label.setText(app.label);
        label.setTypeface(Fonts.outfit(cell.getContext(), 400));
        if (app.banner != null) {
            banner.setImageDrawable(app.banner);
            banner.setVisibility(View.VISIBLE);
            icon.setVisibility(View.GONE);
        } else {
            banner.setImageDrawable(null);
            banner.setVisibility(View.GONE);
            icon.setImageDrawable(app.icon);
            icon.setVisibility(View.VISIBLE);
        }
    }

    static void setFocused(View cell, boolean focused, boolean animate) {
        setFocused(cell, focused, animate, false, false);
    }

    static void setFocused(View cell, boolean focused, boolean animate, boolean arrangeMode) {
        setFocused(cell, focused, animate, arrangeMode, false);
    }

    static void setFocused(View cell, boolean focused, boolean animate, boolean arrangeMode, boolean alwaysShowNames) {
        View tile = cell.findViewById(R.id.tile);
        View label = cell.findViewById(R.id.label);
        float scale = focused ? (arrangeMode ? ARRANGE_SCALE : FOCUS_SCALE) : 1f;
        float alpha = focused ? 1f : (alwaysShowNames ? 0.65f : 0f);
        tile.animate().cancel();
        label.animate().cancel();
        if (animate) {
            tile.animate().scaleX(scale).scaleY(scale).setDuration(200).setInterpolator(EASE).start();
            label.animate().alpha(alpha).setDuration(focused ? 220 : 120).start();
        } else {
            tile.setScaleX(scale);
            tile.setScaleY(scale);
            label.setAlpha(alpha);
        }
    }

    private Tiles() {}
}
