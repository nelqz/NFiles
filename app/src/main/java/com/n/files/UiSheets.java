package com.n.files;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small shared dark bottom-sheet / confirm helpers for secondary activities. */
public class UiSheets {

    public interface Listener { void onPick(int index); }

    private static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static GradientDrawable topRounded(Activity a, int fill, int stroke, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(a, 1), stroke);
        g.setCornerRadii(new float[]{0, 0, 0, 0, 0, 0, 0, 0}); // sharp edges theme
        return g;
    }

    private static GradientDrawable roundRect(Activity a, int fill, int stroke, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(a, 1), stroke);
        g.setCornerRadius(0); // sharp edges theme
        return g;
    }

    public static void showActions(final Activity act, String title, String subtitle,
                                   final String[] labels, final int dangerIndex,
                                   final Listener listener) {
        final Dialog d = new Dialog(act, R.style.SheetDialog);
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(act, 20), dp(act, 14), dp(act, 20), dp(act, 16));
        card.setBackground(topRounded(act, 0xFF171717, 0xFF2B2B2B, 20));

        View handle = new View(act);
        handle.setBackground(roundRect(act, 0xFF39424E, 0xFF39424E, 3));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(dp(act, 36), dp(act, 4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.bottomMargin = dp(act, 14);
        handle.setLayoutParams(hp);
        card.addView(handle);

        if (title != null) {
            TextView t = new TextView(act);
            t.setText(title);
            t.setTextSize(16);
            t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
            t.setTextColor(Color.parseColor("#E8ECF1"));
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            card.addView(t);
        }
        if (subtitle != null) {
            TextView s = new TextView(act);
            s.setText(subtitle);
            s.setTextSize(12);
            s.setTextColor(Color.parseColor("#8B96A5"));
            s.setSingleLine(true);
            s.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            s.setPadding(0, dp(act, 2), 0, dp(act, 4));
            card.addView(s);
        }
        LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        TextView pinned = null; // last danger row stays visible below the scroll area
        final java.util.ArrayList<View> animRows = new java.util.ArrayList<View>();
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView row = new TextView(act);
            row.setAlpha(0f);
            row.setTranslationY(dp(act, 10));
            animRows.add(row);
            row.setText(labels[i]);
            row.setTextSize(15);
            row.setTextColor(Color.parseColor(i == dangerIndex ? "#FF6B5E" : "#E8ECF1"));
            row.setPadding(dp(act, 6), dp(act, 10), dp(act, 6), dp(act, 10));
            row.setBackgroundResource(R.drawable.ripple_row);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    d.dismiss();
                    if (listener != null) listener.onPick(idx);
                }
            });
            if (i == dangerIndex && i == labels.length - 1) pinned = row;
            else listBox.addView(row);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(act);
        sv.addView(listBox);
        int scrollCount = pinned != null ? labels.length - 1 : labels.length;
        int desired = scrollCount * dp(act, 41);
        int cap = (int) (act.getResources().getDisplayMetrics().heightPixels * 0.52f);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.min(desired, cap));
        sv.setLayoutParams(svLp);
        card.addView(sv);
        if (pinned != null) {
            View divider = new View(act);
            divider.setBackgroundColor(Color.parseColor("#2B2B2B"));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 1));
            dlp.topMargin = dp(act, 6);
            divider.setLayoutParams(dlp);
            card.addView(divider);
            card.addView(pinned);
        }
        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            if (w.getDecorView() != null) w.getDecorView().setBackgroundColor(Color.TRANSPARENT);
            w.setGravity(Gravity.CENTER);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = act.getResources().getDisplayMetrics().widthPixels - dp(act, 32);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.dimAmount = 0.55f;
            w.setAttributes(lp);
        }
        d.show();
        for (int i = 0; i < animRows.size(); i++) {
            View r = animRows.get(i);
            r.animate().alpha(1f).translationY(0f).setStartDelay(i * 28L).setDuration(180).start();
        }
    }

    public static void showConfirm(Activity act, String title, String message, String positive,
                                   boolean danger, final Runnable action) {
        final Dialog d = new Dialog(act, R.style.CardDialog);
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(act, 20), dp(act, 18), dp(act, 20), dp(act, 16));
        card.setBackground(roundRect(act, 0xFF171717, 0xFF2B2B2B, 18));

        TextView t = new TextView(act);
        t.setText(title);
        t.setTextSize(16);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setTextColor(Color.parseColor("#E8ECF1"));
        card.addView(t);

        TextView msg = new TextView(act);
        msg.setText(message);
        msg.setTextSize(14);
        msg.setTextColor(Color.parseColor("#AEB9C6"));
        msg.setPadding(0, dp(act, 8), 0, 0);
        card.addView(msg);

        LinearLayout foot = new LinearLayout(act);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setPadding(0, dp(act, 16), 0, 0);
        TextView cancel = btn(act, "Cancel", false, danger);
        TextView ok = btn(act, positive, true, danger);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(act, 10);
        ok.setLayoutParams(lp);
        foot.addView(cancel);
        foot.addView(ok);
        card.addView(foot);

        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                d.dismiss();
                if (action != null) action.run();
            }
        });
        d.setContentView(card);
        d.setCancelable(true);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams p = w.getAttributes();
            p.width = (int) (act.getResources().getDisplayMetrics().widthPixels - dp(act, 48));
            p.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            w.setAttributes(p);
        }
        d.show();
    }

    private static TextView btn(Activity act, String text, boolean primary, boolean danger) {
        TextView b = new TextView(act);
        b.setText(text);
        b.setTextSize(14);
        b.setTypeface(b.getTypeface(), android.graphics.Typeface.BOLD);
        b.setPadding(dp(act, 18), dp(act, 10), dp(act, 18), dp(act, 10));
        if (primary) {
            if (danger) {
                b.setBackground(roundRect(act, 0xFFFF6B5E, 0xFFFF6B5E, 11));
                b.setTextColor(Color.WHITE);
            } else {
                b.setBackground(roundRect(act, 0xFFE8ECF1, 0xFFE8ECF1, 11));
                b.setTextColor(Color.parseColor("#0A0A0A"));
            }
        } else {
            b.setTextColor(Color.parseColor("#8B96A5"));
        }
        return b;
    }
}
