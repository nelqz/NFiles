package com.n.files;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ProgressBar;

/**
 * Minimal pull-to-refresh container (framework-only, no AndroidX).
 * Wraps scrollable content; when the content is scrolled to the top and the
 * user pulls down past the threshold, {@link OnRefreshListener} fires and the
 * accent spinner stays until {@link #setRefreshing(boolean)} is called with false.
 */
public class PullRefreshLayout extends FrameLayout {

    public interface OnRefreshListener { void onRefresh(); }

    private OnRefreshListener listener;
    private View indicator;
    private float downX, downY;
    private float pullDist;
    private boolean pulling;
    private boolean refreshing;
    private final int touchSlop;
    private final int threshold;
    private final int maxPull;
    private final int hideOffset;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = new Runnable() {
        @Override public void run() { setRefreshing(false); }
    };

    public PullRefreshLayout(Context ctx) { this(ctx, null); }

    public PullRefreshLayout(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        float d = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        threshold = (int) (64 * d);
        maxPull = (int) (150 * d);
        hideOffset = (int) (54 * d);

        indicator = buildIndicator(ctx);
        LayoutParams lp = new LayoutParams((int) (42 * d), (int) (42 * d));
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        indicator.setLayoutParams(lp);
        indicator.setTranslationY(-hideOffset);
        indicator.setVisibility(View.GONE);
        addView(indicator);
    }

    private View buildIndicator(Context ctx) {
        FrameLayout wrap = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#1E242D"));
        bg.setStroke((int) (1 * getResources().getDisplayMetrics().density), Color.parseColor("#E8ECF1"));
        wrap.setBackgroundDrawable(bg);
        ProgressBar pb = new ProgressBar(ctx);
        try {
            pb.setIndeterminateTintList(ColorStateList.valueOf(Color.parseColor("#E8ECF1")));
        } catch (Exception ignored) {}
        FrameLayout.LayoutParams lp = new LayoutParams(
                (int) (24 * getResources().getDisplayMetrics().density),
                (int) (24 * getResources().getDisplayMetrics().density));
        lp.gravity = Gravity.CENTER;
        pb.setLayoutParams(lp);
        wrap.addView(pb);
        return wrap;
    }

    @Override protected void onFinishInflate() {
        super.onFinishInflate();
        if (indicator != null) indicator.bringToFront();
    }

    public void setOnRefreshListener(OnRefreshListener l) { listener = l; }

    public boolean isRefreshing() { return refreshing; }

    public void setRefreshing(boolean r) {
        handler.removeCallbacks(timeout);
        if (r) {
            refreshing = true;
            pullDist = 0;
            indicator.setVisibility(View.VISIBLE);
            resetChildrenTranslation(true);
            indicator.animate().cancel();
            indicator.animate().translationY(dp(12)).setDuration(180).start();
            handler.postDelayed(timeout, 6000);
        } else {
            if (!refreshing && indicator.getVisibility() == View.GONE) return;
            refreshing = false;
            pullDist = 0;
            resetChildrenTranslation(true);
            indicator.animate().cancel();
            indicator.animate().translationY(-hideOffset).setDuration(180).withEndAction(new Runnable() {
                @Override public void run() {
                    if (!refreshing) indicator.setVisibility(View.GONE);
                }
            }).start();
        }
    }

    private void resetChildrenTranslation(boolean animate) {
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (c == indicator) continue;
            c.animate().cancel();
            if (animate) c.animate().translationY(0).setDuration(180).start();
            else c.setTranslationY(0);
        }
        if (!animate) pullDist = 0;
    }

    private boolean contentCanScrollUp() {
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (c == indicator) continue;
            if (c.getVisibility() != View.VISIBLE) continue;
            // NOTE: AbsListView.canScrollVertically(-1) returns true even when
            // scrolled to the very top (it reports mFirstRowHeight > 0), which
            // would prevent pull-to-refresh from ever engaging. Use the same
            // first-visible-position check as SwipeRefreshLayout instead.
            if (c instanceof android.widget.AbsListView) {
                android.widget.AbsListView abs = (android.widget.AbsListView) c;
                if (abs.getCount() > 0 && (abs.getFirstVisiblePosition() > 0
                        || (abs.getChildCount() > 0
                            && abs.getChildAt(0).getTop() < abs.getPaddingTop()))) {
                    return true;
                }
            } else if (c.canScrollVertically(-1)) {
                return true;
            }
        }
        return false;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (refreshing) return false;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                pulling = false;
                return false;
            case MotionEvent.ACTION_MOVE:
                if (pulling) return true;
                float dy = ev.getY() - downY;
                float dx = Math.abs(ev.getX() - downX);
                if (dy > touchSlop && dy > dx * 1.2f && !contentCanScrollUp()) {
                    pulling = true;
                    return true;
                }
                return false;
            default:
                return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        if (refreshing) return true;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                float dy = ev.getY() - downY - touchSlop;
                if (dy < 0) dy = 0;
                pullDist = Math.min(dy * 0.55f, maxPull);
                applyPull(pullDist);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean triggered = pulling && pullDist >= threshold
                        && ev.getActionMasked() == MotionEvent.ACTION_UP;
                pulling = false;
                if (triggered) {
                    OnRefreshListener l = listener;
                    setRefreshing(true);
                    if (l != null) l.onRefresh();
                } else {
                    pullDist = 0;
                    resetChildrenTranslation(true);
                    indicator.animate().cancel();
                    indicator.animate().translationY(-hideOffset).setDuration(180).withEndAction(new Runnable() {
                        @Override public void run() {
                            if (!refreshing) indicator.setVisibility(View.GONE);
                        }
                    }).start();
                }
                return true;
            }
            default:
                return pulling;
        }
    }

    private void applyPull(float p) {
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (c == indicator) continue;
            c.animate().cancel();
            c.setTranslationY(p);
        }
        indicator.setVisibility(View.VISIBLE);
        indicator.animate().cancel();
        indicator.setTranslationY(-hideOffset + p);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
