package com.ivantrj.glasslauncher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * Built-in 60fps mouse cursor overlay rendered via TYPE_ACCESSIBILITY_OVERLAY
 * (works on Fire OS 7 / API 28 without SYSTEM_ALERT_WINDOW).
 *
 * Uses a Choreographer vsync loop with real delta time and moves a small
 * hardware-layered pointer View via translationX/Y (zero full-screen redraws).
 *  - D-pad moves smoothly with ease-in acceleration and 8-way diagonals
 *  - OK / Enter dispatches a tap gesture at exact arrow tip screen coords (long-press ~450ms tries node ACTION_CLICK first, else 600ms touch hold)
 *  - Media Rewind / Fast Forward route native scrollable nodes via ACTION_SCROLL_* and WebViews/touch apps via 42% screen-height swipe gestures
 *  - Back passes straight through to the underlying app; exit only via double-press trigger or broadcast
 */
final class MouseCursorController {

    private static final float BASE_PRECISION_PX_PER_SEC = 220f;
    private static final float BASE_GLIDE_PX_PER_SEC = 980f;
    private static final float PRECISION_HOLD_SEC = 0.120f;
    private static final float RAMP_DURATION_SEC = 0.450f;
    private static final float MAX_DT_SEC = 0.05f;
    private static final float INV_SQRT2 = 0.70710678f;

    private static final long HINT_SHOW_DURATION_MS = 3200L;
    private static final long RIPPLE_DURATION_MS = 300L;
    private static final long LONG_PRESS_RIPPLE_DURATION_MS = 420L;
    private static final long TAP_GESTURE_DURATION_MS = 80L;
    private static final long LONG_PRESS_TRIGGER_MS = 450L;
    private static final long LONG_PRESS_GESTURE_DURATION_MS = 600L;
    private static final long SCROLL_GESTURE_DURATION_MS = 300L;
    private static final long SCROLL_REPEAT_GUARD_MS = 380L;
    private static final float SCROLL_DISTANCE_FRACTION = 0.42f;
    private static final int RIPPLE_CLICK = 0;
    private static final int RIPPLE_SCROLL = 1;
    private static final int RIPPLE_LONG_PRESS = 2;
    private static final int MAX_NODE_DEPTH = 32;
    private static final int MAX_NODE_VISITS = 500;

    private final AccessibilityService service;
    private final WindowManager windowManager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float density;

    private Choreographer choreographer;
    private boolean frameScheduled;
    private long lastFrameNanos;
    private float holdElapsedSec;

    private FrameLayout overlayRoot;
    private PointerView pointerView;
    private View rippleView;
    private GradientDrawable rippleDrawable;
    private TextView hintView;
    private int tipOffsetPx;
    private int rippleSizePx;

    private boolean active;
    private int screenW = 1920;
    private int screenH = 1080;
    private float cursorX = 960f;
    private float cursorY = 540f;

    private boolean upHeld, downHeld, leftHeld, rightHeld;
    private boolean okDown;
    private boolean okLongPressTriggered;
    private boolean scrollGestureInFlight;
    private long lastScrollStartedAtMs;
    private final float[] tipCoordsBuf = new float[2];
    private final int[] viewLocBuf = new int[2];

    private final Runnable okLongPressRunnable = () -> {
        if (!active || !okDown || okLongPressTriggered) return;
        okLongPressTriggered = true;
        performLongPress();
    };

    private final Runnable hideHintRunnable = () -> {
        if (hintView != null) {
            hintView.animate().alpha(0f).setDuration(260L)
                    .withEndAction(() -> {
                        if (hintView != null) hintView.setVisibility(View.GONE);
                    }).start();
        }
    };

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            frameScheduled = false;
            if (!active) return;

            float dx = (rightHeld ? 1f : 0f) - (leftHeld ? 1f : 0f);
            float dy = (downHeld ? 1f : 0f) - (upHeld ? 1f : 0f);
            if (dx == 0f && dy == 0f) {
                lastFrameNanos = 0L;
                holdElapsedSec = 0f;
                return;
            }

            float dt;
            if (lastFrameNanos > 0L) {
                dt = (frameTimeNanos - lastFrameNanos) / 1_000_000_000f;
                if (dt < 0f) dt = 0f;
                else if (dt > MAX_DT_SEC) dt = MAX_DT_SEC;
            } else {
                dt = 1f / 60f;
            }
            lastFrameNanos = frameTimeNanos;
            holdElapsedSec += dt;

            if (dx != 0f && dy != 0f) {
                dx *= INV_SQRT2;
                dy *= INV_SQRT2;
            }

            float speedScale = LauncherPrefs.getMouseSpeed(service) / (float) LauncherPrefs.DEFAULT_MOUSE_SPEED;
            float resScale = clamp(screenH / 1080f, 0.5f, 2.5f);
            float minSpeed = BASE_PRECISION_PX_PER_SEC * speedScale * resScale;
            float maxSpeed = BASE_GLIDE_PX_PER_SEC * speedScale * resScale;

            float speed;
            if (holdElapsedSec <= PRECISION_HOLD_SEC) {
                speed = minSpeed;
            } else {
                float t = clamp((holdElapsedSec - PRECISION_HOLD_SEC) / RAMP_DURATION_SEC, 0f, 1f);
                float easeIn = t * t;
                speed = minSpeed + (maxSpeed - minSpeed) * easeIn;
            }

            cursorX = clamp(cursorX + dx * speed * dt, 1f, Math.max(1f, screenW - 2f));
            cursorY = clamp(cursorY + dy * speed * dt, 1f, Math.max(1f, screenH - 2f));
            applyPointerTranslation();

            scheduleNextFrame();
        }
    };

    MouseCursorController(AccessibilityService service) {
        this.service = service;
        this.windowManager = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
        this.density = service.getResources().getDisplayMetrics().density;
        updateScreenSize();
    }

    boolean isActive() {
        return active;
    }

    void toggle() {
        main.post(() -> {
            if (active) hide();
            else show();
        });
    }

    void show() {
        if (active || windowManager == null) return;
        updateScreenSize();
        cursorX = screenW / 2f;
        cursorY = screenH / 2f;
        stopMovement();

        if (choreographer == null) {
            choreographer = Choreographer.getInstance();
        }
        if (overlayRoot == null) {
            buildOverlayViews();
        }

        applyPointerTranslation();
        if (rippleView != null) {
            rippleView.animate().cancel();
            rippleView.setVisibility(View.GONE);
        }
        if (hintView != null) {
            String trigger = LauncherPrefs.getMouseTrigger(service);
            String exitHint = LauncherPrefs.MOUSE_TRIGGER_DOUBLE_HOME.equals(trigger)
                    ? "2× Home exit"
                    : "2× Play/Pause exit";
            hintView.setText("D-pad move • OK click/hold • RW/FF scroll • " + exitHint);
            main.removeCallbacks(hideHintRunnable);
            hintView.animate().cancel();
            hintView.setVisibility(View.VISIBLE);
            hintView.setAlpha(0f);
            hintView.animate().alpha(1f).setDuration(160L).start();
            main.postDelayed(hideHintRunnable, HINT_SHOW_DURATION_MS);
        }

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        lp.setTitle("GlassDeckMouseCursor");

        try {
            windowManager.addView(overlayRoot, lp);
            active = true;
        } catch (Exception ignored) {
            active = false;
        }
    }

    void hide() {
        stopMovement();
        cancelOkPressState();
        scrollGestureInFlight = false;
        lastScrollStartedAtMs = 0L;
        main.removeCallbacks(hideHintRunnable);
        active = false;
        if (hintView != null) hintView.animate().cancel();
        if (rippleView != null) rippleView.animate().cancel();
        if (overlayRoot != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(overlayRoot);
            } catch (Exception ignored) {
            }
        }
    }

    void destroy() {
        hide();
        overlayRoot = null;
        pointerView = null;
        rippleView = null;
        rippleDrawable = null;
        hintView = null;
        choreographer = null;
    }

    /**
     * Handles key events while Cursor Mode is active.
     * Returns true when consumed.
     */
    boolean handleKeyEvent(KeyEvent event) {
        if (!active) return false;
        int key = event.getKeyCode();
        int action = event.getAction();

        switch (key) {
            case KeyEvent.KEYCODE_BACK:
                // Never exit cursor mode on Back; pass straight through to underlying app.
                return false;

            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                handleDirectionKey(key, event);
                return true;

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                handleOkKey(event);
                return true;

            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (action == KeyEvent.ACTION_DOWN) {
                    performScroll(false, event.getRepeatCount() > 0);
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (action == KeyEvent.ACTION_DOWN) {
                    performScroll(true, event.getRepeatCount() > 0);
                }
                return true;

            default:
                return false;
        }
    }

    private void handleDirectionKey(int key, KeyEvent event) {
        int action = event.getAction();
        boolean isDown = (action == KeyEvent.ACTION_DOWN) && !event.isCanceled();

        if (isDown && event.getRepeatCount() > 0) {
            // Consume key repeats without discrete stepping; Choreographer drives 60fps motion.
            return;
        }

        boolean wasMoving = upHeld || downHeld || leftHeld || rightHeld;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: leftHeld = isDown; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: rightHeld = isDown; break;
            case KeyEvent.KEYCODE_DPAD_UP: upHeld = isDown; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: downHeld = isDown; break;
        }
        boolean nowMoving = upHeld || downHeld || leftHeld || rightHeld;

        if (nowMoving && !wasMoving) {
            lastFrameNanos = 0L;
            holdElapsedSec = 0f;
            scheduleNextFrame();
        } else if (!nowMoving) {
            stopMovement();
        }
    }

    private void scheduleNextFrame() {
        if (frameScheduled || !active) return;
        if (choreographer == null) {
            choreographer = Choreographer.getInstance();
        }
        frameScheduled = true;
        choreographer.postFrameCallback(frameCallback);
    }

    private void stopMovement() {
        upHeld = false;
        downHeld = false;
        leftHeld = false;
        rightHeld = false;
        lastFrameNanos = 0L;
        holdElapsedSec = 0f;
        if (frameScheduled && choreographer != null) {
            choreographer.removeFrameCallback(frameCallback);
        }
        frameScheduled = false;
    }

    private void applyPointerTranslation() {
        if (pointerView != null) {
            pointerView.setTranslationX(cursorX - tipOffsetPx);
            pointerView.setTranslationY(cursorY - tipOffsetPx);
        }
    }

    private void handleOkKey(KeyEvent event) {
        int action = event.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (event.isCanceled()) {
                cancelOkPressState();
                return;
            }
            if (event.getRepeatCount() == 0) {
                main.removeCallbacks(okLongPressRunnable);
                okDown = true;
                okLongPressTriggered = false;
                main.postDelayed(okLongPressRunnable, LONG_PRESS_TRIGGER_MS);
            }
            return;
        }
        if (action == KeyEvent.ACTION_UP) {
            main.removeCallbacks(okLongPressRunnable);
            boolean shouldShortTap = okDown && !okLongPressTriggered && !event.isCanceled();
            okDown = false;
            okLongPressTriggered = false;
            if (shouldShortTap) {
                performTap();
            }
        }
    }

    private void cancelOkPressState() {
        main.removeCallbacks(okLongPressRunnable);
        okDown = false;
        okLongPressTriggered = false;
    }

    private void getTipScreenCoords(float[] out) {
        updateScreenSize();
        float rawX = cursorX;
        float rawY = cursorY;
        if (pointerView != null && pointerView.isAttachedToWindow()) {
            pointerView.getLocationOnScreen(viewLocBuf);
            rawX = viewLocBuf[0] + pointerView.getTipOffsetX();
            rawY = viewLocBuf[1] + pointerView.getTipOffsetY();
        }
        out[0] = clamp(rawX, 1f, Math.max(1f, screenW - 2f));
        out[1] = clamp(rawY, 1f, Math.max(1f, screenH - 2f));
    }

    private void performTap() {
        getTipScreenCoords(tipCoordsBuf);
        final float tipX = tipCoordsBuf[0];
        final float tipY = tipCoordsBuf[1];
        triggerRipple(tipX, tipY, RIPPLE_CLICK);

        try {
            Path p = new Path();
            p.moveTo(tipX, tipY);
            p.lineTo(tipX + 0.5f, tipY + 0.5f);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(p, 0L, TAP_GESTURE_DURATION_MS);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(stroke)
                    .build();
            // Do NOT fall back to node click inside onCancelled: rapid clicks can cancel
            // an in-flight gesture and firing a node click there causes double-clicks.
            boolean dispatched = service.dispatchGesture(gesture, null, main);
            if (!dispatched) {
                performNodeClickAt(tipX, tipY);
            }
        } catch (Exception ignored) {
            performNodeClickAt(tipX, tipY);
        }
    }

    private void performLongPress() {
        getTipScreenCoords(tipCoordsBuf);
        final float tipX = tipCoordsBuf[0];
        final float tipY = tipCoordsBuf[1];
        triggerRipple(tipX, tipY, RIPPLE_LONG_PRESS);

        // First try Accessibility node ACTION_CLICK (helps stubborn D-pad/TV-only controls).
        if (performNodeClickAt(tipX, tipY)) {
            return;
        }

        // No clickable node handled it: dispatch a 600ms touch long-press gesture.
        try {
            Path p = new Path();
            p.moveTo(tipX, tipY);
            p.lineTo(tipX + 0.5f, tipY + 0.5f);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(p, 0L, LONG_PRESS_GESTURE_DURATION_MS);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(stroke)
                    .build();
            service.dispatchGesture(gesture, null, main);
        } catch (Exception ignored) {
        }
    }

    private void performScroll(boolean scrollDown, boolean isRepeat) {
        long now = SystemClock.uptimeMillis();
        if (isRepeat && (now - lastScrollStartedAtMs) < SCROLL_REPEAT_GUARD_MS) {
            return;
        }
        getTipScreenCoords(tipCoordsBuf);
        final float tipX = tipCoordsBuf[0];
        final float tipY = tipCoordsBuf[1];

        // 1. Smart native-list path: if smallest scrollable node under cursor is NOT a WebView,
        //    use ACTION_SCROLL_FORWARD / ACTION_SCROLL_BACKWARD directly and stop on success.
        if (tryPerformNodeScroll(tipX, tipY, scrollDown)) {
            lastScrollStartedAtMs = now;
            triggerRipple(tipX, tipY, RIPPLE_SCROLL);
            return;
        }

        // 2. Touch swipe path: WebViews, browsers, mobile touch apps, or when node scroll fails.
        triggerRipple(tipX, tipY, RIPPLE_SCROLL);
        try {
            float x = clamp(tipX, screenW * 0.15f, screenW * 0.85f);
            float dist = screenH * SCROLL_DISTANCE_FRACTION;
            float minY = screenH * 0.12f;
            float maxY = screenH * 0.88f;
            if (maxY - minY < dist) {
                dist = Math.max(20f, maxY - minY);
            }
            float lowY = clamp(tipY - dist * 0.5f, minY, maxY - dist);
            float highY = lowY + dist;
            // FAST_FORWARD (scrollDown): swipe UP (highY -> lowY)
            // REWIND (scrollUp): swipe DOWN (lowY -> highY)
            float startY = scrollDown ? highY : lowY;
            float endY = scrollDown ? lowY : highY;

            Path p = new Path();
            p.moveTo(x, startY);
            p.lineTo(x, endY);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(p, 0L, SCROLL_GESTURE_DURATION_MS);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(stroke)
                    .build();

            scrollGestureInFlight = true;
            lastScrollStartedAtMs = now;
            boolean dispatched = service.dispatchGesture(
                    gesture,
                    new AccessibilityService.GestureResultCallback() {
                        @Override
                        public void onCompleted(GestureDescription gestureDescription) {
                            scrollGestureInFlight = false;
                        }

                        @Override
                        public void onCancelled(GestureDescription gestureDescription) {
                            scrollGestureInFlight = false;
                        }
                    },
                    main);
            if (!dispatched) {
                scrollGestureInFlight = false;
            }
        } catch (Exception ignored) {
            scrollGestureInFlight = false;
        }
    }

    private boolean performNodeClickAt(float x, float y) {
        final int px = Math.round(x);
        final int py = Math.round(y);
        AccessibilityNodeInfo best = null;
        long[] bestArea = new long[] {Long.MAX_VALUE};
        int[] visits = new int[] {0};
        Rect bounds = new Rect();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                List<AccessibilityWindowInfo> windows = service.getWindows();
                if (windows != null && !windows.isEmpty()) {
                    for (AccessibilityWindowInfo win : windows) {
                        if (win == null) continue;
                        if (win.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                            continue;
                        }
                        AccessibilityNodeInfo root = null;
                        try {
                            root = win.getRoot();
                            if (root != null) {
                                AccessibilityNodeInfo candidate = findSmallestClickableNode(
                                        root, px, py, 0, visits, bounds, bestArea);
                                if (candidate != null) {
                                    recycleQuietly(best);
                                    best = candidate;
                                }
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            recycleQuietly(root);
                        }
                    }
                }
            }
            if (best == null) {
                AccessibilityNodeInfo root = null;
                try {
                    root = service.getRootInActiveWindow();
                    if (root != null) {
                        best = findSmallestClickableNode(root, px, py, 0, visits, bounds, bestArea);
                    }
                } catch (Throwable ignored) {
                } finally {
                    recycleQuietly(root);
                }
            }
            if (best != null) {
                return best.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        } catch (Throwable ignored) {
        } finally {
            recycleQuietly(best);
        }
        return false;
    }

    private AccessibilityNodeInfo findSmallestClickableNode(
            AccessibilityNodeInfo node,
            int px,
            int py,
            int depth,
            int[] visits,
            Rect bounds,
            long[] bestArea
    ) {
        if (node == null || depth > MAX_NODE_DEPTH || visits[0] >= MAX_NODE_VISITS) return null;
        visits[0]++;
        if (!node.isVisibleToUser()) return null;

        node.getBoundsInScreen(bounds);
        if (!bounds.contains(px, py)) return null;

        AccessibilityNodeInfo best = null;
        if (node.isClickable() && node.isEnabled()) {
            long area = Math.max(1L, (long) bounds.width() * (long) bounds.height());
            if (area <= bestArea[0]) {
                bestArea[0] = area;
                best = AccessibilityNodeInfo.obtain(node);
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && visits[0] < MAX_NODE_VISITS; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                if (child == null) continue;
                AccessibilityNodeInfo candidate = findSmallestClickableNode(
                        child, px, py, depth + 1, visits, bounds, bestArea);
                if (candidate != null) {
                    recycleQuietly(best);
                    best = candidate;
                }
            } catch (Throwable ignored) {
            } finally {
                recycleQuietly(child);
            }
        }
        return best;
    }

    private boolean tryPerformNodeScroll(float x, float y, boolean scrollDown) {
        final int px = Math.round(x);
        final int py = Math.round(y);
        final int scrollAction = scrollDown
                ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        AccessibilityNodeInfo best = null;
        long[] bestArea = new long[] {Long.MAX_VALUE};
        int[] visits = new int[] {0};
        Rect bounds = new Rect();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                List<AccessibilityWindowInfo> windows = service.getWindows();
                if (windows != null && !windows.isEmpty()) {
                    for (AccessibilityWindowInfo win : windows) {
                        if (win == null) continue;
                        if (win.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                            continue;
                        }
                        AccessibilityNodeInfo root = null;
                        try {
                            root = win.getRoot();
                            if (root != null) {
                                AccessibilityNodeInfo candidate = findSmallestScrollableNode(
                                        root, px, py, true, 0, visits, bounds, bestArea);
                                if (candidate != null) {
                                    recycleQuietly(best);
                                    best = candidate;
                                }
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            recycleQuietly(root);
                        }
                    }
                }
            }
            if (best == null) {
                AccessibilityNodeInfo root = null;
                try {
                    root = service.getRootInActiveWindow();
                    if (root != null) {
                        best = findSmallestScrollableNode(
                                root, px, py, true, 0, visits, bounds, bestArea);
                    }
                } catch (Throwable ignored) {
                } finally {
                    recycleQuietly(root);
                }
            }
            if (best != null && !isWebViewNode(best)) {
                return best.performAction(scrollAction);
            }
        } catch (Throwable ignored) {
        } finally {
            recycleQuietly(best);
        }
        return false;
    }

    private static boolean isWebViewNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        CharSequence cls = node.getClassName();
        if (cls == null) return false;
        return cls.toString().toLowerCase(Locale.ROOT).contains("webview");
    }

    private AccessibilityNodeInfo findSmallestScrollableNode(
            AccessibilityNodeInfo node,
            int px,
            int py,
            boolean requirePointInside,
            int depth,
            int[] visits,
            Rect bounds,
            long[] bestArea
    ) {
        if (node == null || depth > MAX_NODE_DEPTH || visits[0] >= MAX_NODE_VISITS) return null;
        visits[0]++;
        if (!node.isVisibleToUser()) return null;

        node.getBoundsInScreen(bounds);
        if (requirePointInside && !bounds.contains(px, py)) return null;

        AccessibilityNodeInfo best = null;
        if (node.isScrollable()) {
            long area = Math.max(1L, (long) bounds.width() * (long) bounds.height());
            boolean better = requirePointInside ? (area <= bestArea[0]) : (area >= bestArea[0]);
            if (better) {
                bestArea[0] = area;
                best = AccessibilityNodeInfo.obtain(node);
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && visits[0] < MAX_NODE_VISITS; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                if (child == null) continue;
                AccessibilityNodeInfo candidate = findSmallestScrollableNode(
                        child, px, py, requirePointInside, depth + 1, visits, bounds, bestArea);
                if (candidate != null) {
                    recycleQuietly(best);
                    best = candidate;
                }
            } catch (Throwable ignored) {
            } finally {
                recycleQuietly(child);
            }
        }
        return best;
    }

    private static void recycleQuietly(AccessibilityNodeInfo node) {
        if (node != null) {
            try {
                node.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    private void triggerRipple(float screenX, float screenY, int rippleType) {
        if (rippleView == null || rippleDrawable == null) return;
        float localX = screenX;
        float localY = screenY;
        if (overlayRoot != null && overlayRoot.isAttachedToWindow()) {
            overlayRoot.getLocationOnScreen(viewLocBuf);
            localX = screenX - viewLocBuf[0];
            localY = screenY - viewLocBuf[1];
        }
        int strokeColor;
        int strokePx;
        float targetScale;
        long durationMs;
        if (rippleType == RIPPLE_LONG_PRESS) {
            strokeColor = 0xF2FBBF24; // warm amber ring for long-press OK
            strokePx = Math.max(3, Math.round(3.2f * density));
            targetScale = 1.35f;
            durationMs = LONG_PRESS_RIPPLE_DURATION_MS;
        } else if (rippleType == RIPPLE_SCROLL) {
            strokeColor = 0xE67DD3FC; // sky blue ring for scroll
            strokePx = Math.max(2, Math.round(2f * density));
            targetScale = 1.15f;
            durationMs = RIPPLE_DURATION_MS;
        } else {
            strokeColor = 0xE6FFFFFF; // white ring for short click
            strokePx = Math.max(2, Math.round(2f * density));
            targetScale = 0.9f;
            durationMs = RIPPLE_DURATION_MS;
        }
        rippleDrawable.setStroke(strokePx, strokeColor);
        rippleView.animate().cancel();
        rippleView.setTranslationX(localX - rippleSizePx / 2f);
        rippleView.setTranslationY(localY - rippleSizePx / 2f);
        rippleView.setScaleX(rippleType == RIPPLE_LONG_PRESS ? 0.35f : 0.25f);
        rippleView.setScaleY(rippleType == RIPPLE_LONG_PRESS ? 0.35f : 0.25f);
        rippleView.setAlpha(0.95f);
        rippleView.setVisibility(View.VISIBLE);
        rippleView.animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .alpha(0f)
                .setDuration(durationMs)
                .withEndAction(() -> {
                    if (rippleView != null) rippleView.setVisibility(View.GONE);
                })
                .start();
    }

    private void buildOverlayViews() {
        overlayRoot = new FrameLayout(service);
        overlayRoot.setClipChildren(false);
        overlayRoot.setClipToPadding(false);

        // Lightweight click/scroll ripple ring (hardware-layered static shape, animated via scale/alpha)
        rippleSizePx = Math.max(48, Math.round(52f * density));
        rippleDrawable = new GradientDrawable();
        rippleDrawable.setShape(GradientDrawable.OVAL);
        rippleDrawable.setColor(Color.TRANSPARENT);
        rippleDrawable.setStroke(Math.max(2, Math.round(2f * density)), 0xE6FFFFFF);

        rippleView = new View(service);
        rippleView.setBackground(rippleDrawable);
        rippleView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        rippleView.setVisibility(View.GONE);
        overlayRoot.addView(rippleView, new FrameLayout.LayoutParams(
                rippleSizePx, rippleSizePx, Gravity.TOP | Gravity.START));

        // Brief hint pill
        hintView = new TextView(service);
        hintView.setText("D-pad move • OK click • RW/FF scroll • 2× Play/Pause exit");
        hintView.setTextColor(0xF2FFFFFF);
        hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hintView.setPadding(Math.round(16f * density), Math.round(7f * density),
                Math.round(16f * density), Math.round(7f * density));
        try {
            Typeface tf = Fonts.outfit(service, 400);
            if (tf != null) hintView.setTypeface(tf);
        } catch (Exception ignored) {
        }
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setCornerRadius(16f * density);
        hintBg.setColor(0xCC121218);
        hintBg.setStroke(Math.max(1, Math.round(0.8f * density)), 0x44FFFFFF);
        hintView.setBackground(hintBg);
        hintView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hintLp.bottomMargin = Math.round(22f * density);
        overlayRoot.addView(hintView, hintLp);

        // Small hardware-layered arrow pointer view moved strictly via setTranslationX/Y
        float s = Math.max(1f, density / 2f);
        tipOffsetPx = Math.max(3, Math.round(3f * s));
        int ptrW = Math.max(28, (int) Math.ceil(26f * s + tipOffsetPx * 2f));
        int ptrH = Math.max(36, (int) Math.ceil(36f * s + tipOffsetPx * 2f));
        pointerView = new PointerView(service, s, tipOffsetPx);
        pointerView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        overlayRoot.addView(pointerView, new FrameLayout.LayoutParams(
                ptrW, ptrH, Gravity.TOP | Gravity.START));
    }

    @SuppressWarnings("deprecation")
    private void updateScreenSize() {
        if (windowManager == null) return;
        try {
            DisplayMetrics dm = new DisplayMetrics();
            windowManager.getDefaultDisplay().getRealMetrics(dm);
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                screenW = dm.widthPixels;
                screenH = dm.heightPixels;
            }
        } catch (Exception ignored) {
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static final class PointerView extends View {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pointerPath = new Path();
        private final float tipOffsetX;
        private final float tipOffsetY;

        PointerView(Context context, float s, float offset) {
            super(context);
            this.tipOffsetX = offset;
            this.tipOffsetY = offset;
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(Color.WHITE);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(0xE6000000);
            strokePaint.setStrokeWidth(Math.max(2f, 3.2f * s));
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);

            pointerPath.moveTo(offset, offset);
            pointerPath.lineTo(offset, offset + 28f * s);
            pointerPath.lineTo(offset + 7.5f * s, offset + 21.5f * s);
            pointerPath.lineTo(offset + 13.5f * s, offset + 32.5f * s);
            pointerPath.lineTo(offset + 18f * s, offset + 30f * s);
            pointerPath.lineTo(offset + 12f * s, offset + 19.2f * s);
            pointerPath.lineTo(offset + 21.5f * s, offset + 19.2f * s);
            pointerPath.close();

            setWillNotDraw(false);
        }

        float getTipOffsetX() {
            return tipOffsetX;
        }

        float getTipOffsetY() {
            return tipOffsetY;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawPath(pointerPath, strokePaint);
            canvas.drawPath(pointerPath, fillPaint);
        }
    }
}
