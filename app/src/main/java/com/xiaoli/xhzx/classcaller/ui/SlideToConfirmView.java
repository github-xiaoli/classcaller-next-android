package com.xiaoli.xhzx.classcaller.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * 「按住滑块往右滑」才确认的控件。
 *
 * <p>为什么不用普通按钮：教室平板常挂在墙上/放在讲台，误触很常见。
 * 重启（尤其重启设备）代价大，所以要**二次确认 + 滑动确认**，
 * 单点一下绝不会执行。
 *
 * <p>用法：
 * <pre>
 * SlideToConfirmView v = new SlideToConfirmView(ctx);
 * v.setHint("按住圆点，向右滑到底");
 * v.setOnConfirmed(() -&gt; { ... });
 * </pre>
 * 不依赖 AndroidX，最低 API 21 可用。
 */
public class SlideToConfirmView extends View {

    /** 滑动超过这个比例就算确认。 */
    private static final float THRESHOLD = 0.92f;

    public interface OnConfirmed {
        void onConfirmed();
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float progress = 0f;          // 0..1
    private boolean dragging = false;
    private float downX = 0f;
    private float startProgress = 0f;

    private int trackColor = 0xFFE8EAF0;
    private int fillColor = 0xFFE5231B;   // 危险动作用红色
    private int knobColor = 0xFFFFFFFF;
    private int textColor = 0xFF6B7280;
    private String hint = "按住圆点，向右滑到底";

    private OnConfirmed confirmed;

    public SlideToConfirmView(Context ctx) {
        super(ctx);
        init();
    }

    private void init() {
        trackPaint.setStyle(Paint.Style.FILL);
        fillPaint.setStyle(Paint.Style.FILL);
        knobPaint.setStyle(Paint.Style.FILL);
        arrowPaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStrokeWidth(dp(2.2f));
        arrowPaint.setStrokeCap(Paint.Cap.ROUND);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        setClickable(true);
    }

    public void setOnConfirmed(OnConfirmed c) {
        this.confirmed = c;
    }

    public void setHint(String h) {
        if (h != null) {
            hint = h;
            invalidate();
        }
    }

    /** 设置主色（按钮/填充），留着跟系统主题色走。 */
    public void setFillColor(int color) {
        fillColor = color;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = (int) dp(56);
        int hs = MeasureSpec.getMode(heightSpec);
        if (hs == MeasureSpec.EXACTLY) {
            h = MeasureSpec.getSize(heightSpec);
        }
        setMeasuredDimension(w, h);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float h = getHeight();
        float w = getWidth();
        float pad = dp(4);
        float r = (h - pad * 2) / 2f;               // 圆角半径 = 高度一半
        float knobR = r - dp(4);

        // 底槽
        trackPaint.setColor(trackColor);
        rect.set(pad, pad, w - pad, h - pad);
        c.drawRoundRect(rect, r, r, trackPaint);

        // 已滑过的部分
        float fillW = (w - pad * 2) * Math.max(0.001f, progress);
        if (progress > 0.005f) {
            fillPaint.setColor(fillColor);
            fillPaint.setAlpha(70);
            rect.set(pad, pad, pad + Math.max(fillW, h - pad * 2), h - pad);
            c.drawRoundRect(rect, r, r, fillPaint);
            fillPaint.setAlpha(255);
        }

        // 提示文字（滑到一半以上就淡一点，避免和滑块重叠）
        textPaint.setColor(textColor);
        textPaint.setTextSize(Math.min(dp(14), h * 0.30f));
        textPaint.setAlpha(progress > 0.35f ? 90 : 255);
        c.drawText(hint, w / 2f, h / 2f + textPaint.getTextSize() * 0.36f, textPaint);

        // 滑块
        float knobX = pad + knobR + (w - pad * 2 - knobR * 2) * progress;
        knobPaint.setColor(knobColor);
        knobPaint.setShadowLayer(dp(3), 0, dp(1), 0x33000000);
        c.drawCircle(knobX, h / 2f, knobR, knobPaint);
        knobPaint.clearShadowLayer();

        // 滑块里的箭头
        arrowPaint.setColor(fillColor);
        float a = knobR * 0.42f;
        float cy = h / 2f;
        c.drawLine(knobX - a, cy, knobX + a, cy, arrowPaint);
        c.drawLine(knobX + a * 0.15f, cy - a * 0.62f, knobX + a, cy, arrowPaint);
        c.drawLine(knobX + a * 0.15f, cy + a * 0.62f, knobX + a, cy, arrowPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float w = getWidth();
        float pad = dp(4);
        float r = (getHeight() - pad * 2) / 2f;
        float knobR = r - dp(4);

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float knobX = pad + knobR + (w - pad * 2 - knobR * 2) * progress;
                // 只有按在滑块附近才开始拖，避免随便一划就触发
                if (Math.abs(e.getX() - knobX) <= knobR * 2.0f) {
                    dragging = true;
                    downX = e.getX();
                    startProgress = progress;
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) {
                    return false;
                }
                float span = Math.max(1f, w - pad * 2 - knobR * 2);
                float p = startProgress + (e.getX() - downX) / span;
                progress = Math.max(0f, Math.min(1f, p));
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!dragging) {
                    return false;
                }
                dragging = false;
                if (progress >= THRESHOLD) {
                    progress = 1f;
                    invalidate();
                    if (confirmed != null) {
                        confirmed.onConfirmed();
                    }
                } else {
                    progress = 0f;
                    invalidate();
                }
                return true;
            }
            default:
                return super.onTouchEvent(e);
        }
    }
}
