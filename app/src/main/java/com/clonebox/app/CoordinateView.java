package com.clonebox.app;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Read-only values for the currently selected map point. */
final class CoordinateView extends LinearLayout {
    private final Axis latitude, longitude;
    private final int gap;

    CoordinateView(Ui ui) {
        super(ui.context);
        setBaselineAligned(false);
        setPadding(0, ui.dp(8), 0, ui.dp(12));
        gap = ui.dp(8);
        latitude = new Axis(ui, "纬度", 0xffedf4ff, 0xff285ab1);
        longitude = new Axis(ui, "经度", 0xffe6f7f4, 0xff096c65);
        addView(latitude, new LayoutParams(0, WRAP_CONTENT, 1));
        addView(new View(ui.context), gap, gap);
        addView(longitude, new LayoutParams(0, WRAP_CONTENT, 1));
    }

    void show(Coordinates point) {
        setVisibility(point == null ? GONE : VISIBLE);
        if (point == null) return;
        latitude.show(point.latitude);
        longitude.show(point.longitude);
    }

    String summary() {
        return latitude.value.getText() + ",  " + longitude.value.getText();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // Size for the longest signed value so crossing a meridian never moves the map.
        int width = MeasureSpec.getSize(widthSpec);
        int half = (width - gap) / 2;
        int digits = longitude.getPaddingLeft() + longitude.getPaddingRight()
                + (int) Math.ceil(longitude.value.getPaint().measureText("-180.000"));
        boolean stack = half < digits;
        if (stack != (getOrientation() == VERTICAL)) {
            setOrientation(stack ? VERTICAL : HORIZONTAL);
            latitude.setLayoutParams(new LayoutParams(stack ? MATCH_PARENT : 0, WRAP_CONTENT, stack ? 0 : 1));
            longitude.setLayoutParams(new LayoutParams(stack ? MATCH_PARENT : 0, WRAP_CONTENT, stack ? 0 : 1));
        }
        int room = (stack ? width : half) - digits;
        int orientation = room < Math.max(latitude.labelWidth, longitude.labelWidth) ? VERTICAL : HORIZONTAL;
        latitude.setOrientation(orientation);
        longitude.setOrientation(orientation);
        super.onMeasure(widthSpec, heightSpec);
    }

    private static final class Axis extends LinearLayout {
        final TextView value;
        final String name;
        final int labelWidth;

        Axis(Ui ui, String name, int background, int color) {
            super(ui.context);
            this.name = name;
            setGravity(Gravity.CENTER);
            setBaselineAligned(false);
            setBackground(ui.bg(background, 12));
            ui.pad(this, 9, 8);
            TextView label = ui.label(name, 12, color, false);
            label.setIncludeFontPadding(false);
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            labelWidth = (int) Math.ceil(label.getPaint().measureText(name)) + ui.dp(6);
            addView(label, WRAP_CONTENT, WRAP_CONTENT);
            addView(new View(ui.context), ui.dp(6), ui.dp(2));
            value = ui.label("", 15, color, true);
            value.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            value.setTextDirection(TEXT_DIRECTION_LTR);
            value.setIncludeFontPadding(false);
            addView(value, WRAP_CONTENT, WRAP_CONTENT);
        }

        void show(double number) {
            String text = String.format(Locale.US, "%.3f", number);
            value.setText(text);
            value.setContentDescription(name + " " + text);
        }
    }
}
