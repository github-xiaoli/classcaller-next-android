package com.xiaoli.xhzx.classcaller.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/**
 * 七段数码管显示（像教室的 LED 叫号屏）。
 *
 * <p>为什么不直接找个数码管字体文件？
 * <ul>
 *   <li>字体文件要跟着 APK 走、还要处理授权；</li>
 *   <li>自绘的线段可以**随屏幕无限放大**，不会有字体 hinting 糊掉的问题；</li>
 *   <li>低版本安卓上没有字体加载的坑。</li>
 * </ul>
 * 关掉的段用很淡的颜色画出来（和真实数码管一样），点亮的段用主题色。
 */
public class SevenSegView extends View {

    /** 每个数字用哪几段：a 上 / b 右上 / c 右下 / d 下 / e 左下 / f 左上 / g 中。 */
    private static final boolean[][] DIGITS = {
            // a     b     c     d     e     f     g
            {true, true, true, true, true, true, false},    // 0
            {false, true, true, false, false, false, false}, // 1
            {true, true, false, true, true, false, true},   // 2
            {true, true, true, true, false, false, true},   // 3
            {false, true, true, false, false, true, true},  // 4
            {true, false, true, true, false, true, true},   // 5
            {true, false, true, true, true, true, true},    // 6
            {true, true, true, false, false, false, false}, // 7
            {true, true, true, true, true, true, true},     // 8
            {true, true, true, true, false, true, true},    // 9
    };

    private static final float CELL_W = 0.50f;   // 每位宽 / 高
    private static final float GAP = 0.10f;      // 位间距 / 高
    private static final float STROKE = 0.13f;   // 段粗 / 高

    private final Paint onPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint offPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private String text = "";
    private final RectF tmp = new RectF();

    public SevenSegView(Context context) {
        this(context, null);
    }

    public SevenSegView(Context context, AttributeSet attrs) {
        super(context, attrs);
        int red = 0xFFE5231B;                   // 学号统一用红色（像真实 LED 显示屏）
        onPaint.setStyle(Paint.Style.STROKE);
        onPaint.setStrokeCap(Paint.Cap.ROUND);
        onPaint.setColor(red);
        offPaint.setStyle(Paint.Style.STROKE);
        offPaint.setStrokeCap(Paint.Cap.ROUND);
        offPaint.setColor(0x1AE5231B);          // 关掉的段：很淡的红
        textPaint.setColor(red);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
    }

    /** 点亮色（默认红色；一般不用改）。 */
    public void setSegmentColor(int color) {
        onPaint.setColor(color);
        textPaint.setColor(color);
        invalidate();
    }

    /** 冒号是否点亮（显示时间时用来做 0.5 秒一亮的闪烁）。 */
    private boolean colonOn = true;

    /** 设置冒号亮/灭。只有文本里含 ':' 时才有视觉效果。 */
    public void setColonOn(boolean on) {
        if (colonOn != on) {
            colonOn = on;
            invalidate();
        }
    }

    public void setText(String s) {
        String t = s == null ? "" : s.trim();
        if (!t.equals(text)) {
            text = t;
            invalidate();
        }
    }

    public String getText() {
        return text;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) {
            return;
        }
        // 没有内容时什么都不画（白底）
        if (text.length() == 0) {
            return;
        }

        int n = text.length();
        // 右上角浮着「重启 / 设置」按钮，右边要留出 padding，否则最后一位会被挡住
        int pr = getPaddingRight();
        float availW = Math.max(1f, vw - pr) * 0.94f;
        float availH = vh * 0.94f;      // 留一点余量，别顶到边、也别压到上面的组织名/设置按钮
        // 高度受限 / 宽度受限，取小的那个
        float hByHeight = availH;
        float hByWidth = availW / (n * CELL_W + (n - 1) * GAP);
        float h = Math.min(hByHeight, hByWidth);
        float cellW = h * CELL_W;
        float gap = h * GAP;
        float totalW = n * cellW + (n - 1) * gap;
        float x0 = (vw - pr - totalW) / 2f;
        float y0 = (vh - h) / 2f;

        onPaint.setStrokeWidth(h * STROKE);
        offPaint.setStrokeWidth(h * STROKE);

        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            float dx = x0 + i * (cellW + gap);
            if (c >= '0' && c <= '9') {
                drawDigit(canvas, DIGITS[c - '0'], dx, y0, cellW, h);
            } else if (c == ':') {
                // 冒号：上下两个圆点。受 colonOn 控制，用来做「0.5 秒亮 / 0.5 秒灭」的闪烁。
                if (colonOn) {
                    float r = h * 0.075f;
                    float cx = dx + cellW / 2f;
                    canvas.drawCircle(cx, y0 + h * 0.33f, r, textPaint);
                    canvas.drawCircle(cx, y0 + h * 0.67f, r, textPaint);
                }
            } else if (c == '-') {
                // 减号：只点亮中间那一段
                drawSegment(canvas, 6, onPaint, dx, y0, cellW, h);
            } else {
                // 非数字（比如「—」占位）就画个文字，别留空
                textPaint.setTextSize(h * 0.8f);
                canvas.drawText(String.valueOf(c), dx + cellW / 2f, y0 + h * 0.86f, textPaint);
            }
        }
    }

    private void drawDigit(Canvas canvas, boolean[] seg, float x, float y, float w, float h) {
        for (int s = 0; s < 7; s++) {
            if (seg[s]) {
                drawSegment(canvas, s, onPaint, x, y, w, h);   // 不亮的段完全不画（透明）
            }
        }
    }

    /** 画第 s 段（0=a … 6=g）。 */
    private void drawSegment(Canvas canvas, int s, Paint p, float x, float y, float w, float h) {
        float x1;
        float y1;
        float x2;
        float y2;
        switch (s) {
            case 0: // a 上
                x1 = 0.17f;
                y1 = 0.07f;
                x2 = 0.83f;
                y2 = 0.07f;
                break;
            case 1: // b 右上
                x1 = 0.93f;
                y1 = 0.17f;
                x2 = 0.93f;
                y2 = 0.44f;
                break;
            case 2: // c 右下
                x1 = 0.93f;
                y1 = 0.56f;
                x2 = 0.93f;
                y2 = 0.83f;
                break;
            case 3: // d 下
                x1 = 0.17f;
                y1 = 0.93f;
                x2 = 0.83f;
                y2 = 0.93f;
                break;
            case 4: // e 左下
                x1 = 0.07f;
                y1 = 0.56f;
                x2 = 0.07f;
                y2 = 0.83f;
                break;
            case 5: // f 左上
                x1 = 0.07f;
                y1 = 0.17f;
                x2 = 0.07f;
                y2 = 0.44f;
                break;
            default: // g 中
                x1 = 0.17f;
                y1 = 0.50f;
                x2 = 0.83f;
                y2 = 0.50f;
                break;
        }
        canvas.drawLine(x + x1 * w, y + y1 * h, x + x2 * w, y + y2 * h, p);
    }

    /** 供测量用（AutoFit 之类）。 */
    public RectF boundsOfLastDraw() {
        return tmp;
    }
}
