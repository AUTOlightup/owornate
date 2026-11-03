package dev.codex.wearqq.blue;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import org.json.JSONObject;

/** A native indicator child: inherits the platform row's animation and layout. */
public final class BluePointView {
    private static final int ID_APP_ICON = 0x7f0900cf;
    private static final int ID_TOP_ROW = 0x7f0900d6;
    private static final String DESCRIPTION = "QQ后台运行，双击停止QQ";
    private final Runnable onPause;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout attachedRoot;
    private ImageView hit;
    private GestureDetector detector;
    private boolean visible;
    private boolean nativeStyle;

    public BluePointView(Context context, Runnable onPause) { this.onPause = onPause; }

    public void attach(ViewGroup root) {
        if (!(root instanceof LinearLayout) || root.getId() != ID_TOP_ROW) {
            throw new IllegalArgumentException("Expected native hint_status_top LinearLayout");
        }
        if (attachedRoot == root && hit != null && hit.getParent() == root) {
            render(visible); return;
        }
        detach(null);
        attachedRoot = (LinearLayout) root;
        build(root.getContext());
        View original = root.findViewById(ID_APP_ICON);
        LinearLayout.LayoutParams lp;
        if (original != null && original.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            lp = new LinearLayout.LayoutParams((LinearLayout.LayoutParams) original.getLayoutParams());
        } else {
            lp = new LinearLayout.LayoutParams(dimension(root, "hint_status_width"), dimension(root, "hint_status_height"));
            int margin = dimension(root, "hint_margin");
            lp.setMarginStart(margin); lp.setMarginEnd(margin);
        }
        // Keep application indicators together and leave the platform mode item in place.
        int index = original == null ? 0 : root.indexOfChild(original) + 1;
        root.addView(hit, index, lp);
        render(visible);
    }

    private static int dimension(View view, String name) {
        int id = view.getResources().getIdentifier(name, "dimen", "com.heytap.wearable.launcher");
        if (id == 0) throw new IllegalStateException("Missing native dimension " + name);
        return view.getResources().getDimensionPixelSize(id);
    }

    private void build(Context viewContext) {
        try {
            Class<?> type = Class.forName("com.heytap.wearable.launcher.views.CircleImageView2", true, viewContext.getClassLoader());
            hit = (ImageView) type.getConstructor(Context.class).newInstance(viewContext);
            nativeStyle = true;
        } catch (Exception e) {
            attachedRoot = null;
            throw new IllegalStateException("Native indicator class unavailable", e);
        }
        hit.setImageDrawable(new QQIndicatorDrawable());
        hit.setScaleType(ImageView.ScaleType.FIT_XY);
        hit.setFocusable(false);
        hit.setContentDescription(DESCRIPTION);
        hit.setVisibility(View.GONE);
        // Alpha-zero icons must not pause QQ or retain an invisible clickable target.
        hit.setClickable(false);
        detector = new GestureDetector(viewContext, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return interactable(); }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (!interactable()) return false;
                visible = false; hit.setVisibility(View.GONE);
                if (onPause != null) onPause.run();
                return true;
            }
        }, handler);
        hit.setOnTouchListener((v, event) -> interactable() && detector.onTouchEvent(event));
    }

    private boolean interactable() { return visible && hit != null && hit.isShown() && effectiveAlpha() > 0.1f; }

    private float effectiveAlpha() {
        float alpha = 1f;
        View current = hit;
        while (current != null) {
            if (current.getVisibility() != View.VISIBLE) return 0f;
            alpha *= current.getAlpha();
            current = current.getParent() instanceof View ? (View) current.getParent() : null;
        }
        return alpha;
    }

    public void render(boolean show) {
        visible = show;
        if (hit != null) {
            int visibility = show ? View.VISIBLE : View.GONE;
            if (hit.getVisibility() != visibility) hit.setVisibility(visibility);
            if (show && attachedRoot != null) {
                // The stock circular outline can be cached while the initial GONE view has size 0.
                // attach() also runs after global layout, so refresh it again at the measured size.
                hit.invalidateOutline();
                hit.invalidate();
                attachedRoot.invalidate();
            }
        }
    }

    public void detach(ViewGroup root) {
        if (root != null && root != attachedRoot) return;
        if (hit != null) {
            if (hit.getParent() instanceof ViewGroup) ((ViewGroup) hit.getParent()).removeView(hit);
            hit.setOnTouchListener(null);
        }
        handler.removeCallbacksAndMessages(null);
        attachedRoot = null; hit = null; detector = null;
    }

    public void cleanup() { detach(null); visible = false; }

    public JSONObject status() {
        JSONObject out = new JSONObject();
        try {
            out.put("viewVersion", 2);
            out.put("attached", attachedRoot != null && hit != null && hit.getParent() == attachedRoot);
            out.put("nativeStyle", nativeStyle);
            out.put("parentId", attachedRoot == null ? JSONObject.NULL : attachedRoot.getId());
            out.put("parentClass", attachedRoot == null ? JSONObject.NULL : attachedRoot.getClass().getName());
            out.put("visible", hit != null && hit.getVisibility() == View.VISIBLE);
            out.put("shown", hit != null && hit.isShown());
            out.put("interactable", interactable());
            out.put("effectiveAlpha", effectiveAlpha());
            if (hit != null && attachedRoot != null) {
                int[] pos = new int[2]; hit.getLocationOnScreen(pos);
                out.put("x", hit.getX()).put("y", hit.getY());
                out.put("screenX", pos[0]).put("screenY", pos[1]);
                out.put("width", hit.getWidth()).put("height", hit.getHeight());
                out.put("iconClass", hit.getClass().getName());
                out.put("rowAlpha", attachedRoot.getAlpha());
                out.put("rowTranslationY", attachedRoot.getTranslationY());
                out.put("rowWidth", attachedRoot.getWidth());
                out.put("translationX", hit.getTranslationX());
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Bounded synthetic input used by host verification. */
    public void testTaps(int gap, final Runnable done) {
        if (hit == null) { if (done != null) done.run(); return; }
        final ImageView target = hit;
        final float x = target.getWidth() / 2f, y = target.getHeight() / 2f;
        tap(target, x, y);
        handler.postDelayed(() -> {
            if (hit != target) return;
            tap(target, x, y);
            if (done != null) handler.postDelayed(done, 50L);
        }, Math.max(0, gap));
    }

    private static void tap(View target, float x, float y) {
        long at = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(at, at + 20L, MotionEvent.ACTION_UP, x, y, 0);
        try { target.dispatchTouchEvent(down); target.dispatchTouchEvent(up); }
        finally { down.recycle(); up.recycle(); }
    }
}
