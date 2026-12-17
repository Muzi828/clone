package com.clonebox.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Rect;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;
import java.util.function.Consumer;
import static android.view.ViewGroup.LayoutParams.*;

/** Search and results share the map window, so typing never resizes the map for each new hit. */
final class PlaceSearchView extends LinearLayout {
    private final Ui ui;
    private final Places places;
    private final Consumer<Places.Result> picked;
    private final Runnable onSearch;
    private final EditText input;
    private final ImageView clear, magnifier;
    private final ProgressBar spinner;
    private final LinearLayout rows;
    private final ScrollView results;
    private final Runnable delayed = () -> request(false);
    private boolean settingText, active;
    private FrameLayout root;
    private final Rect anchor = new Rect();

    PlaceSearchView(Activity activity, String key, Runnable onSearch, Consumer<Places.Result> picked) {
        super(activity);
        ui = new Ui(activity);
        places = new Places(activity, key);
        this.picked = picked;
        this.onSearch = onSearch;
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(16), dp(4), dp(16), dp(12));
        LinearLayout field = ui.stack(false);
        field.setBackground(ui.bg(0xfff3f6fa, 16));
        field.setPadding(dp(12), 0, dp(5), 0);
        addView(field, MATCH_PARENT, dp(52));
        FrameLayout leading = new FrameLayout(activity);
        magnifier = ui.icon(R.drawable.ui_search, Ui.MUTED, null);
        spinner = new ProgressBar(activity);
        spinner.setVisibility(GONE);
        leading.addView(magnifier, MATCH_PARENT, MATCH_PARENT);
        leading.addView(spinner, MATCH_PARENT, MATCH_PARENT);
        field.addView(leading, dp(20), dp(20));
        input = new EditText(activity);
        input.setSingleLine();
        input.setBackground(null);
        input.setHint("搜索地点或地址");
        input.setTextSize(16);
        input.setTextColor(Ui.INK);
        input.setHintTextColor(0xff7a8598);
        input.setPadding(dp(9), 0, dp(4), 0);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS);
        input.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH &&
                    (event == null || event.getKeyCode() != KeyEvent.KEYCODE_ENTER)) return false;
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) request(true);
            return true;
        });
        field.addView(input, ui.weight());
        clear = ui.icon(R.drawable.ui_search_close, Ui.MUTED, "清空搜索");
        ui.pad(clear, 12, 12);
        ui.press(clear, 0, 21, () -> {
            input.setText("");
            input.requestFocus();
            keyboard().showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        });
        clear.setVisibility(GONE);
        field.addView(clear, dp(42), dp(42));
        TextView search = ui.label("搜索", 15, Color.WHITE, true);
        ui.press(search, Ui.BLUE, 13, () -> request(true));
        field.addView(search, dp(66), dp(42));

        results = new ScrollView(activity);
        results.setVisibility(GONE);
        results.setBackground(ui.bg(Color.WHITE, 18));
        results.setClipToOutline(true);
        results.setElevation(dp(6));
        results.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        rows = ui.stack(true);
        ui.pad(rows, 6, 5);
        results.addView(rows, MATCH_PARENT, WRAP_CONTENT);
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable value) {
                clear.setVisibility(value.length() > 0 ? VISIBLE : GONE);
                if (!settingText) schedule();
            }
        });
        input.setOnClickListener(v -> {
            if (!active && !text().trim().isEmpty()) schedule();
        });
    }

    private int dp(int n) { return ui.dp(n); }
    private InputMethodManager keyboard() { return getContext().getSystemService(InputMethodManager.class); }
    String text() { return input.getText().toString(); }
    void restore(String text) {
        settingText = true;
        try { input.setText(text); input.setSelection(input.length()); }
        finally { settingText = false; }
    }

    void attachResults(FrameLayout container) {
        root = container;
        root.addView(results, new FrameLayout.LayoutParams(1, 1));
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> positionResults());
    }

    private void positionResults() {
        if (results.getVisibility() != VISIBLE || getWidth() == 0) return;
        getDrawingRect(anchor);
        root.offsetDescendantRectToMyCoords(this, anchor);
        int left = anchor.left + getPaddingLeft();
        int top = anchor.bottom - dp(5);
        int width = getWidth() - getPaddingLeft() - getPaddingRight();
        int room = Math.min(dp(360), root.getHeight() - top - dp(10));
        if (room < dp(44) || width < 1) return;
        rows.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int height = Math.min(room, rows.getMeasuredHeight());
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) results.getLayoutParams();
        if (p.topMargin == top && p.leftMargin == left && p.width == width && p.height == height) return;
        p.topMargin = top;
        p.leftMargin = left;
        p.width = width;
        p.height = height;
        results.setLayoutParams(p);
    }

    private void schedule() {
        reset();
        if (text().trim().isEmpty()) return;
        onSearch.run();
        active = true;
        postDelayed(delayed, 320);
    }

    private void request(boolean full) {
        String term = text().trim();
        reset();
        if (term.isEmpty()) {
            input.requestFocus();
            keyboard().showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            return;
        }
        if (full) {
            onSearch.run();
            keyboard().hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
        active = true;
        busy(true);
        Consumer<List<Places.Result>> reply = hits -> {
            if (hits.isEmpty()) { notice(full ? "未找到地点，请换个关键词" : "暂无匹配地点"); return; }
            for (Places.Result hit : hits) addHit(hit, term);
            present();
        };
        if (full) places.find(term, reply, this::notice);
        else places.suggest(term, reply, this::notice);
    }

    private void addHit(Places.Result hit, String term) {
        LinearLayout row = ui.stack(false);
        row.setMinimumHeight(dp(62));
        ui.pad(row, 10, 9);
        boolean concrete = hit.point != null;
        ImageView marker = ui.icon(concrete ? R.drawable.ui_pin : R.drawable.ui_search, Ui.BLUE, null);
        marker.setBackground(ui.bg(Ui.BLUE_TINT, 17));
        ui.pad(marker, 7, 7);
        row.addView(marker, dp(34), dp(34));
        LinearLayout labels = ui.stack(true);
        ui.pad(labels, 12, 0);
        TextView name = label(hit.title, 15, Ui.INK, true);
        int match = hit.title.indexOf(term);
        if (match >= 0) {
            SpannableString marked = new SpannableString(hit.title);
            marked.setSpan(new ForegroundColorSpan(Ui.BLUE), match, match + term.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            name.setText(marked);
        }
        labels.addView(name, MATCH_PARENT, WRAP_CONTENT);
        if (!hit.subtitle.isEmpty()) {
            TextView subtitle = label(hit.subtitle, 13, Ui.MUTED, false);
            subtitle.setPadding(0, dp(3), 0, 0);
            labels.addView(subtitle, MATCH_PARENT, WRAP_CONTENT);
        }
        row.addView(labels, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        ImageView arrow = ui.icon(R.drawable.ui_back, 0xff9ca6b7, null);
        arrow.setRotation(180);
        row.addView(arrow, dp(16), dp(16));
        ui.press(row, Color.WHITE, 12, () -> {
            restore(hit.title);
            if (!concrete) { request(true); return; }
            dismiss();
            picked.accept(hit);
        });
        rows.addView(row, MATCH_PARENT, WRAP_CONTENT);
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView label = ui.label(text, size, color, bold);
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return label;
    }

    private void notice(String message) {
        TextView info = ui.label(message, 14, Ui.MUTED, false);
        ui.pad(info, 10, 14);
        rows.addView(info, MATCH_PARENT, WRAP_CONTENT);
        present();
    }

    private void present() {
        busy(false);
        results.setVisibility(VISIBLE);
        positionResults();
        results.scrollTo(0, 0);
    }

    private void busy(boolean busy) {
        spinner.setVisibility(busy ? VISIBLE : GONE);
        magnifier.setVisibility(busy ? GONE : VISIBLE);
    }

    private void reset() {
        active = false;
        removeCallbacks(delayed);
        places.cancel();
        busy(false);
        results.setVisibility(GONE);
        rows.removeAllViews();
    }

    void dismissOutside(MotionEvent event) {
        if (!active && !input.hasFocus()) return;
        int x = (int)event.getRawX(), y = (int)event.getRawY();
        Rect rect = new Rect();
        if (getGlobalVisibleRect(rect) && rect.contains(x,y)) return;
        if (results.getGlobalVisibleRect(rect) && rect.contains(x,y)) return;
        dismiss();
    }

    boolean dismiss() {
        if (!active && !input.hasFocus()) return false;
        reset();
        keyboard().hideSoftInputFromWindow(input.getWindowToken(), 0);
        input.clearFocus();
        return true;
    }

    void close() { reset(); places.close(); }
}
