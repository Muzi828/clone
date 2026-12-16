package com.clonebox.app;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import static android.view.ViewGroup.LayoutParams.*;

final class Ui {
    static final int INK = 0xff151a24, MUTED = 0xff647188, BLUE = 0xff316dcf, YELLOW = 0xffffe76c;
    final Activity context;
    Ui(Activity a) { context = a; }

    static void privateWindow(Activity a) {
        if ((a.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0)
            a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        a.getWindow().setNavigationBarColor(0xffffffff);
        int appearance=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        WindowInsetsController bars=a.getWindow().getInsetsController();
        if (bars!=null) bars.setSystemBarsAppearance(appearance,appearance);
    }
    int dp(int n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }
    LinearLayout stack(boolean vertical) {
        LinearLayout v = new LinearLayout(context);
        v.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER);
        return v;
    }
    GradientDrawable bg(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(dp(radius));
        return bg;
    }
    void press(View view, int color, int radius, Runnable action) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1d223356), bg(color, radius), bg(-1,radius)));
        view.setOnClickListener(v -> action.run());
        view.setFocusable(true);
    }
    TextView label(String text, int size, int color, boolean bold) {
        TextView t = new TextView(context);
        t.setText(text); t.setTextSize(size); t.setTextColor(color); t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }
    ImageView icon(int res, int color, String description) {
        ImageView v = new ImageView(context);
        v.setImageResource(res); v.setColorFilter(color); v.setContentDescription(description);
        return v;
    }
    LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, MATCH_PARENT, 1); }
    LinearLayout.LayoutParams fill() { return new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1); }
    void pad(View view, int x, int y) { view.setPadding(dp(x),dp(y),dp(x),dp(y)); }
}
