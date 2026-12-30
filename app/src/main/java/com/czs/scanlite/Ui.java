package com.czs.scanlite;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.ColorInt;

/** 统一交互动效与水波纹反馈（轻量、无额外依赖，低端机也可流畅运行）。 */
public final class Ui {
    private Ui() { }

    /** 轻微按压回弹 + 水波纹；适合按钮、卡片、工具格。 */
    public static void press(View v) {
        if (v == null) return;
        v.setHapticFeedbackEnabled(true);
        try {
            android.util.TypedValue tv = new android.util.TypedValue();
            v.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            v.setForeground(v.getContext().getDrawable(tv.resourceId));
        } catch (Throwable ignored) { }
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().cancel();
                    view.animate().scaleX(0.968f).scaleY(0.968f)
                            .setDuration(110).setInterpolator(new DecelerateInterpolator()).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(220).setInterpolator(new OvershootInterpolator(1.4f)).start();
                    break;
            }
            return false; // 不拦截 OnClickListener
        });
    }

    /** v3.3 底部三 Tab 专用按压：无过冲、无 ripple 前景，避免圆角高亮边框在页面切换时抖动。 */
    public static void tabPress(View v) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().cancel();
                    view.animate().scaleX(0.985f).scaleY(0.985f)
                            .setDuration(90).setInterpolator(new DecelerateInterpolator()).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(120).setInterpolator(new DecelerateInterpolator()).start();
                    break;
            }
            return false;
        });
    }

    /** 只加回弹，不加 ripple（用于已有复杂前景的视图）。 */
    public static void bounce(View v) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(100).start();
            } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).setDuration(200)
                        .setInterpolator(new OvershootInterpolator(1.3f)).start();
            }
            return false;
        });
    }

    /** 首页元素按序渐入（60ms 错峰，位移 12dp→0）。 */
    public static void stagger(ViewGroup container) {
        if (container == null) return;
        float d = container.getResources().getDisplayMetrics().density;
        int n = container.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = container.getChildAt(i);
            if (c == null) continue;
            c.setAlpha(0f);
            c.setTranslationY(12 * d);
            c.animate().alpha(1f).translationY(0f)
                    .setStartDelay(40L * i)
                    .setDuration(300)
                    .setInterpolator(new DecelerateInterpolator(1.6f))
                    .start();
        }
    }

    /** 状态文字淡变切换，避免相机提示逐帧跳动。 */
    public static void fadeText(TextView tv, String text) {
        if (tv == null || text == null) return;
        String cur = tv.getText() == null ? "" : tv.getText().toString();
        if (cur.equals(text)) return;
        tv.animate().cancel();
        tv.animate().alpha(0f).setDuration(90).withEndAction(() -> {
            tv.setText(text);
            tv.animate().alpha(1f).setDuration(150).start();
        }).start();
    }

    /** 计数变化时的轻弹反馈。 */
    public static void pulse(View v) {
        if (v == null) return;
        v.animate().cancel();
        v.animate().scaleX(1.09f).scaleY(1.09f).setDuration(120)
                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(240).setInterpolator(new OvershootInterpolator(1.5f)).start())
                .start();
    }

    /** 给线性白色 vector 图标着色。 */
    public static void tint(ImageView iv, @ColorInt int color) {
        if (iv != null) iv.setImageTintList(ColorStateList.valueOf(color));
    }

    /** 给 TextView 的 vector compound drawable 着色。 */
    public static void tintCompound(TextView tv, @ColorInt int color) {
        if (tv == null) return;
        ColorStateList csl = ColorStateList.valueOf(color);
        try {
            tv.setCompoundDrawableTintList(csl);
        } catch (Throwable ignored) {
            for (android.graphics.drawable.Drawable d : tv.getCompoundDrawables()) {
                if (d != null) d.setTint(color);
            }
        }
    }

    /** 带颜色与圆角的硬编码色值快捷方法。 */
    @ColorInt
    public static int color(String hex) {
        return Color.parseColor(hex);
    }

    /** 让一个视图淡入显示。 */
    public static void appear(View v) {
        if (v == null) return;
        v.animate().cancel();
        if (v.getVisibility() == View.VISIBLE && v.getAlpha() >= 0.99f) return;
        v.setAlpha(0f);
        v.setVisibility(View.VISIBLE);
        v.animate().alpha(1f).setDuration(200).start();
    }

    /** 让一个视图淡出隐藏。 */
    public static void disappear(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        v.animate().cancel();
        v.animate().alpha(0f).setDuration(160)
                .withEndAction(() -> {
                    v.setVisibility(View.GONE);
                    v.setAlpha(1f);
                }).start();
    }
}
