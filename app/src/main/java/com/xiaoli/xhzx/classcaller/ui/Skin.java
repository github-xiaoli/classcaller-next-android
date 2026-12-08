package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.R;

/**
 * 外观：**白底 + 系统主题色**。
 *
 * <ul>
 *   <li>主界面背景固定白色（按需求），不铺壁纸；</li>
 *   <li>主色取**系统主题色**：Android 12（API 31）起系统会从壁纸提一套调色板
 *       （`system_accent1_*`），这里直接用它给按钮、状态栏、强调文字上色，
 *       于是 App 的颜色会跟着系统主题走（Material You）；</li>
 *   <li>Android 5.0~11 没有这套调色板，退回品牌蓝。</li>
 * </ul>
 *
 * <p>{@link #wallpaper(Context)} 保留着：将来若想在主界面上铺壁纸（当桌面用），
 * 拿它当根背景即可。
 */
public final class Skin {

    private Skin() {
    }

    /** 主色 = 系统主题色（取不到就用品牌蓝）。 */
    public static int accent(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                return ctx.getResources().getColor(android.R.color.system_accent1_500);
            } catch (Throwable ignored) {
                // 个别 ROM 没定义这个资源
            }
        }
        return ctx.getResources().getColor(R.color.brand);
    }

    /** 稍深一档的主色（状态栏底色）。 */
    public static int accentDark(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                return ctx.getResources().getColor(android.R.color.system_accent1_700);
            } catch (Throwable ignored) {
            }
        }
        return ctx.getResources().getColor(R.color.brand_dark);
    }

    /** 系统壁纸（想铺壁纸时用；现在主界面是白底，默认不调用）。 */
    public static Drawable wallpaper(Context ctx) {
        try {
            return WallpaperManager.getInstance(ctx).getDrawable();
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 给 Activity 上外观：状态栏 + 指定按钮染成系统主题色。
     *
     * @param pillIds       需要染成主色的圆角按钮（可传 null）
     * @param accentTextIds 需要染成主色的文字（可传 null）
     */
    public static void apply(Activity a, int[] pillIds, int[] accentTextIds) {
        if (a == null) {
            return;
        }
        try {
            int accent = accent(a);
            if (pillIds != null) {
                for (int id : pillIds) {
                    if (id == 0) {
                        continue;
                    }
                    View v = a.findViewById(id);
                    if (v != null && v.getBackground() != null) {
                        v.getBackground().mutate().setTint(accent);
                    }
                }
            }
            if (accentTextIds != null) {
                for (int id : accentTextIds) {
                    if (id == 0) {
                        continue;
                    }
                    View v = a.findViewById(id);
                    if (v instanceof TextView) {
                        ((TextView) v).setTextColor(accent);
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 21) {
                try {
                    a.getWindow().setStatusBarColor(accentDark(a));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把这些 View 的背景直接刷成主题色（顶栏、启动页这种纯色背景）。 */
    public static void tintBackgrounds(Activity a, int... ids) {
        if (a == null || ids == null) {
            return;
        }
        try {
            int accent = accent(a);
            for (int id : ids) {
                View v = a.findViewById(id);
                if (v != null) {
                    v.setBackgroundColor(accent);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把一个页面里的按钮染成主题色：
     * 主色按钮（背景是 bg_btn_primary 那个形状）刷成主题色填充，
     * 幽灵按钮（白底描边）只把文字染成主题色。
     */
    public static void tintButtons(Context ctx, View root) {
        if (root == null) {
            return;
        }
        int accent = accent(ctx);
        android.graphics.drawable.Drawable primary = null;
        android.graphics.drawable.Drawable.ConstantState primaryCs = null;
        try {
            primary = ctx.getResources().getDrawable(R.drawable.bg_btn_primary);
            primaryCs = primary == null ? null : primary.getConstantState();
        } catch (Throwable ignored) {
        }
        walk(ctx, root, accent, primaryCs);
    }

    /** 这个背景是不是「实心主题色按钮」（bg_btn_primary）——是的话文字必须保持白色。 */
    private static boolean filledButton(Context ctx, android.graphics.drawable.Drawable.ConstantState cs) {
        if (ctx == null || cs == null) {
            return false;
        }
        try {
            android.graphics.drawable.Drawable ref =
                    ctx.getResources().getDrawable(R.drawable.bg_btn_primary);
            return ref != null && ref.getConstantState() != null
                    && ref.getConstantState().equals(cs);
        } catch (Throwable e) {
            return false;
        }
    }

    private static void walk(Context ctx, View v, int accent,
                             android.graphics.drawable.Drawable.ConstantState primaryCs) {
        try {
            if (v instanceof TextView) {
                android.graphics.drawable.Drawable bg = v.getBackground();
                android.graphics.drawable.Drawable.ConstantState cs =
                        bg == null ? null : bg.getConstantState();
                if (primaryCs != null && cs != null && cs.equals(primaryCs)) {
                    bg.mutate().setTint(accent);
                } else if (v instanceof android.widget.Button) {
                    // 只给「描边/透明底」的按钮刷主题色文字。
                    // 蓝底实心按钮（BtnPrimary）刷了就是「蓝字+蓝底」→ 字彻底看不见。
                    // 判断依据用「当前文字是不是白色」：白色就是实心按钮，不动它。
                    // （不能靠背景 drawable 比对：Material 会给按钮再包一层 RippleDrawable）
                    int cur = ((TextView) v).getCurrentTextColor();
                    boolean whiteText = (cur == 0xFFFFFFFF) || (cur == -1);
                    if (!whiteText && !filledButton(ctx, cs)) {
                        ((TextView) v).setTextColor(accent);
                    }
                }
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    walk(ctx, g.getChildAt(i), accent, primaryCs);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
