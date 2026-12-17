package com.clonebox.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowInsets;

/** A loading screen for a single launch. All frame work stays on the UI thread. */
final class LaunchTransitionView extends View {
    static final int SURFACE = Color.WHITE;
    private static final int BLUE = 0xff4c66dc;
    private static final String BRAND = "分身空间";
    private static final String PREPARING = "正在准备运行环境";
    private static final long PERIOD = 2600L;
    private final float dp;
    private final Drawable icon;
    private final String title, initial;
    private String status = PREPARING, titleLine = "", statusLine = "";
    private final TextPaint heading = type(0xff1c1e2a, "sans-serif", Typeface.BOLD);
    private final TextPaint caption = type(0xff676c80, "sans-serif", Typeface.NORMAL);
    private final TextPaint brand = type(0xa55c69b3, "sans-serif-medium", Typeface.NORMAL);
    private final TextPaint fallback = type(Color.WHITE, "sans-serif", Typeface.BOLD);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Insets safe = Insets.NONE;
    private float unit, centerX, centerY, textX, textWidth, titleY, statusY, trackY, brandY;
    private float target, shown;
    private long start, last;
    private boolean animating;

    LaunchTransitionView(Context context, String label, Drawable icon) {
        super(context);
        setBackgroundColor(SURFACE);
        dp = getResources().getDisplayMetrics().density;
        String name = clean(label);
        title = name.isEmpty() ? "正在加载应用…" : "正在加载 " + name + "…";
        initial = name.isEmpty() ? "分" : name.substring(0, name.offsetByCodePoints(0, 1));
        Drawable.ConstantState state = icon == null ? null : icon.getConstantState();
        this.icon = state == null ? icon : state.newDrawable(getResources(), context.getTheme()).mutate();
        if (this.icon != null) {
            int size = Math.max(1, Math.round(dp * (this.icon instanceof AdaptiveIconDrawable ? 104 : 82)));
            this.icon.setBounds(0, 0, size, size);
            this.icon.setFilterBitmap(true);
        }
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        fallback.setTextSize(36);
        brand.setLetterSpacing(.16f);
        halo.setShader(new RadialGradient(0, 0, 130,
                new int[]{0x375b74e4, 0x105b74e4, 0x005b74e4},
                new float[]{0, .58f, 1}, Shader.TileMode.CLAMP));
        badge.setShader(new LinearGradient(24, 24, 56, 56,
                0xff425bcd, 0xff7b9cff, Shader.TileMode.CLAMP));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        setContentDescription(title + " " + status);
    }

    /** Progress is a fraction from 0 to 1. Only changes of stage are announced. */
    void stage(float progress, String message) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post(() -> stage(progress, message));
            return;
        }
        if (Float.isFinite(progress)) target = Math.min(1f, Math.max(0f, progress));
        String next = clean(message);
        if (!next.isEmpty() && !next.equals(status)) {
            status = next;
            if (textWidth > 0) statusLine = fit(status, caption);
            setContentDescription(title + " " + status);
        }
        postInvalidateOnAnimation();
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static TextPaint type(int color, String family, int style) {
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        paint.setColor(color);
        paint.setTypeface(Typeface.create(family, style));
        paint.setTextAlign(Paint.Align.CENTER);
        return paint;
    }

    private float sp(int size) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, getResources().getDisplayMetrics());
    }

    private String fit(String value, TextPaint paint) {
        return TextUtils.ellipsize(value, paint, textWidth, TextUtils.TruncateAt.END).toString();
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        Insets bounds = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        if (!safe.equals(bounds)) {
            safe = bounds;
            requestLayout();
        }
        return insets;
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        float x = Math.max(safe.left, getPaddingLeft());
        float y = Math.max(safe.top, getPaddingTop());
        float w = getWidth() - x - Math.max(safe.right, getPaddingRight());
        float h = getHeight() - y - Math.max(safe.bottom, getPaddingBottom());
        if (w <= 0 || h <= 0) { unit = 0; return; }
        centerX = x + w / 2;
        float margin = Math.min(22 * dp, .07f * w);
        w -= 2 * margin;
        boolean wide = w > 380 * dp && w > h * 1.3f;
        heading.setTextSize(sp(23));
        caption.setTextSize(sp(14));
        brand.setTextSize(sp(11));
        // Respect scaled fonts first. Only constrain them when even the three
        // lines of text would take most of a compact or split-screen window.
        float lines = heading.getFontSpacing() + caption.getFontSpacing() + brand.getFontSpacing();
        float scale = Math.min(1, Math.min(h * .53f / lines, w / (5 * heading.getTextSize())));
        heading.setTextSize(heading.getTextSize() * scale);
        caption.setTextSize(caption.getTextSize() * scale);
        brand.setTextSize(brand.getTextSize() * scale);
        float room = h - lines * scale;
        unit = Math.min(dp, Math.min(w / (wide ? 410 : 174), room / (wide ? 245 : 360)));
        brandY = y + h - 50 * unit - brand.descent();
        float limit = brandY + brand.ascent() - 26 * unit;
        float toStatus = heading.descent() + 12 * unit - caption.ascent();
        float toTrack = toStatus + caption.descent() + 32 * unit;
        if (wide) {
            float group = Math.min(w, 540 * dp);
            float groupLeft = centerX - group / 2;
            centerY = (y + limit) / 2;
            textWidth = group - 215 * unit;
            textX = groupLeft + group - textWidth / 2;
            titleY = centerY - (toTrack + heading.ascent()) / 2;
            iconX = groupLeft + 88 * unit;
        } else {
            iconX = textX = centerX;
            textWidth = w;
            float offset = 123 * unit - heading.ascent();
            centerY = Math.min(y + h * .43f, limit - toTrack - offset);
            titleY = centerY + offset;
        }
        statusY = titleY + toStatus;
        trackY = titleY + toTrack;
        titleLine = fit(title, heading);
        statusLine = fit(status, caption);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        animating = visible && ValueAnimator.areAnimatorsEnabled();
        if (visible) {
            start = last = 0;
            invalidate();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (unit <= 0) return;
        long now = getDrawingTime();
        if (start == 0) { start = now; last = now - 16; }
        long elapsed = Math.max(0, now - last);
        last = now;
        float amount = animating ? 1 - (float) Math.exp(-elapsed / 96f) : 1f;
        shown += (target - shown) * amount;
        if (Math.abs(target - shown) < .001f) shown = target;
        double angle = animating ? (now - start) % PERIOD * (2 * Math.PI / PERIOD) : 0;
        drawIcon(canvas, angle);
        canvas.drawText(titleLine, textX, titleY, heading);
        canvas.drawText(statusLine, textX, statusY, caption);
        float width = Math.min(152 * dp, textWidth * .8f);
        float left = textX - width / 2;
        line.setStrokeWidth(3 * dp);
        line.setColor(0x2a4b5cb4);
        canvas.drawLine(left, trackY, left + width, trackY, line);
        if (shown > 0) {
            float end = left + width * shown;
            line.setColor(BLUE);
            canvas.drawLine(left, trackY, end, trackY, line);
            ink.setColor(BLUE);
            canvas.drawCircle(end, trackY, 3.2f * dp, ink);
        }
        canvas.drawText(BRAND, centerX, brandY, brand);
        if (animating) postInvalidateOnAnimation();
    }

    private float iconX;

    // Draw in a fixed local coordinate system. The layout scales the whole
    // ornament together, without shrinking the platform's font settings.
    private void drawIcon(Canvas canvas, double angle) {
        int save = canvas.save();
        canvas.translate(iconX, centerY);
        canvas.scale(unit, unit);
        float wave = (float) Math.sin(angle);
        float glow = 1 + .045f * wave;
        canvas.save();
        canvas.scale(glow, glow);
        canvas.drawCircle(0, 0, 130, halo);
        canvas.restore();
        line.setStrokeWidth(1.2f);
        line.setColor(0x2d4c66dc);
        canvas.drawCircle(0, 0, 74, line);
        for (int i = 0; i < 3; i++) {
            double phase = angle + i * 2 * Math.PI / 3;
            float orbit = 72 + i * 4;
            ink.setColor(i == 0 ? 0xeb4c66dc : 0x964c66dc);
            canvas.drawCircle((float) Math.cos(phase) * orbit, (float) Math.sin(phase) * orbit,
                    i == 0 ? 4.2f : 2.8f, ink);
        }
        float pulse = 1 + .012f * wave;
        canvas.scale(pulse, pulse);
        ink.setColor(0x1c313e87);
        canvas.drawCircle(0, 3, 67, ink);
        ink.setColor(Color.WHITE);
        canvas.drawCircle(0, 0, 64, ink);
        if (icon != null) {
            float half = icon.getBounds().width() / 2f;
            canvas.save();
            canvas.scale(1 / dp, 1 / dp);
            canvas.translate(-half, -half);
            icon.draw(canvas);
            canvas.restore();
        } else {
            ink.setColor(BLUE);
            canvas.drawCircle(0, 0, 56, ink);
            canvas.drawText(initial, 0, -(fallback.ascent() + fallback.descent()) / 2, fallback);
        }
        ink.setColor(Color.WHITE);
        canvas.drawCircle(40, 40, 18.5f, ink);
        canvas.drawCircle(40, 40, 16, badge);
        // Two overlapping app windows identify the clone without a lettermark.
        line.setColor(Color.WHITE);
        line.setStrokeWidth(1.9f);
        canvas.drawRoundRect(32, 32, 44, 44, 3, 3, line);
        canvas.drawRoundRect(37, 37, 48, 48, 3, 3, badge);
        canvas.drawRoundRect(37, 37, 48, 48, 3, 3, line);
        canvas.restoreToCount(save);
    }
}
