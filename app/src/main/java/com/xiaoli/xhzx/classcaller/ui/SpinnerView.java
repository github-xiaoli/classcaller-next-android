package com.xiaoli.xhzx.classcaller.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 自绘的「转圈」加载动画。
 *
 * <p>为什么不用系统 {@code ProgressBar}：系统的 indeterminate 动画在部分 ROM /
 * 老版本上会因为 tint、硬件加速或主题差异变成**静止的一圈**（实测联想平板上就不转）。
 * 自己用 {@link #postInvalidateOnAnimation()} 每帧重画，任何版本都一定转。
 *
 * <p>样式：一段 100° 的圆弧匀速旋转，尾部用 round cap，看起来像材料设计的加载圈。
 */
public class SpinnerView extends View {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    /** 每秒转多少度。 */
    private float degPerSecond = 330f;
    private long baseNanos;
    private boolean running;
    private float strokeDp = 4f;

    public SpinnerView(Context context) {
        this(context, null);
    }

    public SpinnerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeCap(Paint.Cap.ROUND);
        track.setColor(0x33FFFFFF);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setColor(Color.WHITE);
    }

    /** 转圈的颜色（外层淡圈跟着变透明一点）。 */
    public void setColor(int color) {
        arc.setColor(color);
        track.setColor((color & 0x00FFFFFF) | 0x33000000);
        invalidate();
    }

    public void setStrokeDp(float dp) {
        strokeDp = dp;
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        baseNanos = System.nanoTime();
        running = true;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        running = visibility == View.VISIBLE;
        if (running) {
            baseNanos = System.nanoTime();
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float stroke = getResources().getDisplayMetrics().density * strokeDp;
        float pad = stroke / 2f + 1f;
        float size = Math.min(w, h) - pad * 2f;
        float left = (w - size) / 2f;
        float top = (h - size) / 2f;
        oval.set(left, top, left + size, top + size);

        arc.setStrokeWidth(stroke);
        track.setStrokeWidth(stroke);
        canvas.drawArc(oval, 0f, 360f, false, track);

        // 用时间算角度，跟着屏幕刷新率走，不会「卡住」
        float ms = (System.nanoTime() - baseNanos) / 1000000f;
        float angle = (ms / 1000f) * degPerSecond % 360f;
        // 圆弧长度在 70°~130° 之间轻微起伏，看着更「活」
        float sweep = 100f + 30f * (float) Math.sin(ms / 420.0);
        canvas.drawArc(oval, angle, sweep, false, arc);

        if (running) {
            postInvalidateOnAnimation();
        }
    }
}
