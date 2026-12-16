package com.lody.virtual.client.stub;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.lody.virtual.client.hook.providers.SelectedPhotoAccess;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Private, unexported chooser. Importing more images is available only from the host UI. */
public final class SelectedPhotoPickerActivity extends Activity {
    private final List<File> chosen = new ArrayList<>();
    private final List<File> visible = new ArrayList<>();
    private final Set<String> loading = new HashSet<>();
    private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private boolean multiple;
    private PhotoAdapter adapter;
    private Button done;

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setResult(RESULT_CANCELED);
        int userId = getIntent().getIntExtra("clone_user", -1);
        if (!VASettings.ENABLE_SELECTED_PHOTOS || userId < 0) { finish(); return; }
        multiple = getIntent().getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int gap = dp(20);
        content.setPadding(gap, gap, gap, gap);
        content.setBackgroundColor(Color.rgb(247, 249, 252));
        TextView title = new TextView(this);
        title.setText("选择已授权图片"); title.setTextSize(24); title.setTextColor(Color.rgb(26, 42, 65));
        content.addView(title);
        TextView note = new TextView(this);
        note.setText("这里只显示此分身已导入的图片。添加图片请返回分身管理器。\n");
        note.setTextSize(15); content.addView(note);
        String requested = getIntent().getStringExtra("requested_mime");
        List<File> files = SelectedPhotoAccess.list(this, userId);
        for (File file : files) {
            if (requested != null && !"*/*".equals(requested) && !"image/*".equals(requested)
                    && !requested.equals(SelectedPhotoAccess.mime(file))) continue;
            visible.add(file);
        }
        if (state != null) {
            ArrayList<String> restored = state.getStringArrayList("selected_names");
            if (restored != null) for (File file : visible) if (restored.contains(file.getName())) chosen.add(file);
        }
        if (visible.isEmpty()) {
            TextView empty = new TextView(this); empty.setText("没有符合要求的已授权图片，真实相册不会显示。\n");
            content.addView(empty);
        }
        ListView list = new ListView(this);
        list.setId(android.R.id.list);
        list.setDividerHeight(dp(10));
        adapter = new PhotoAdapter(); list.setAdapter(adapter);
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        if (multiple) {
            done = new Button(this); updateDone();
            done.setOnClickListener(view -> complete()); content.addView(done);
        }
        Button cancel = new Button(this); cancel.setText("取消");
        cancel.setOnClickListener(view -> finish()); content.addView(cancel);
        setContentView(content);
    }

    private void updateDone() {
        if (done == null) return;
        done.setText("确认选择（" + chosen.size() + "）");
        done.setEnabled(!chosen.isEmpty());
    }

    @Override public void onSaveInstanceState(Bundle state) {
        ArrayList<String> names = new ArrayList<>();
        for (File file : chosen) names.add(file.getName());
        state.putStringArrayList("selected_names", names);
        super.onSaveInstanceState(state);
    }

    @Override public void onDestroy() {
        thumbnails.shutdownNow(); cache.evictAll();
        super.onDestroy();
    }

    private void requestThumbnail(File file, String key) {
        if (loading.contains(key) || isDestroyed() || thumbnails.isShutdown()) return;
        loading.add(key);
        thumbnails.execute(() -> {
            Bitmap decoded = null;
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(file.getAbsolutePath(), options);
                if (options.outWidth > 0 && options.outHeight > 0) {
                    options.inSampleSize = 1;
                    while (options.outWidth / options.inSampleSize > 384 || options.outHeight / options.inSampleSize > 384) {
                        options.inSampleSize *= 2;
                    }
                    options.inJustDecodeBounds = false;
                    options.inPreferredConfig = Bitmap.Config.RGB_565;
                    decoded = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
                }
            } catch (RuntimeException | OutOfMemoryError ignored) { /* Keep the placeholder for corrupt/unavailable files. */ }
            final Bitmap bitmap = decoded;
            runOnUiThread(() -> {
                if (isDestroyed()) { if (bitmap != null) bitmap.recycle(); return; }
                // A failed entry remains marked, preventing repeated decode attempts while scrolling.
                if (bitmap != null) { cache.put(key, bitmap); loading.remove(key); }
                adapter.notifyDataSetChanged();
            });
        });
    }

    private final class PhotoAdapter extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public File getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return SelectedPhotoAccess.id(getItem(position)); }
        @Override public boolean hasStableIds() { return true; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row;
            if (recycled == null) {
                row = new Row();
                LinearLayout layout = new LinearLayout(SelectedPhotoPickerActivity.this);
                layout.setOrientation(LinearLayout.HORIZONTAL); layout.setGravity(Gravity.CENTER_VERTICAL);
                layout.setPadding(dp(8), dp(8), dp(8), dp(8)); layout.setBackgroundColor(Color.WHITE);
                layout.setMinimumHeight(dp(160));
                row.image = new ImageView(SelectedPhotoPickerActivity.this);
                row.image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                row.image.setBackgroundColor(Color.rgb(235, 239, 245));
                layout.addView(row.image, new LinearLayout.LayoutParams(dp(140), dp(140)));
                row.label = new TextView(SelectedPhotoPickerActivity.this);
                row.label.setTextSize(15); row.label.setPadding(dp(12), 0, dp(6), 0);
                layout.addView(row.label, new LinearLayout.LayoutParams(0, -2, 1));
                row.check = new CheckBox(SelectedPhotoPickerActivity.this);
                row.check.setClickable(false); row.check.setFocusable(false);
                row.check.setVisibility(multiple ? View.VISIBLE : View.GONE); layout.addView(row.check);
                layout.setTag(row); recycled = layout;
            } else row = (Row) recycled.getTag();
            File file = getItem(position);
            String label = "图片 " + (position + 1);
            row.label.setText(label + "\n" + Math.max(1, file.length() / 1024) + " KB");
            row.image.setContentDescription(label); row.check.setContentDescription("选择" + label);
            row.check.setChecked(chosen.contains(file));
            String key = file.getAbsolutePath() + ':' + file.lastModified() + ':' + file.length();
            Bitmap thumbnail = cache.get(key);
            row.image.setImageBitmap(thumbnail);
            if (thumbnail == null) requestThumbnail(file, key);
            recycled.setOnClickListener(view -> {
                if (multiple) {
                    if (chosen.contains(file)) chosen.remove(file); else chosen.add(file);
                    notifyDataSetChanged(); updateDone();
                } else { chosen.clear(); chosen.add(file); complete(); }
            });
            return recycled;
        }
    }

    private static final class Row { ImageView image; TextView label; CheckBox check; }

    private void complete() {
        if (chosen.isEmpty()) { finish(); return; }
        Intent data = new Intent();
        data.setDataAndType(SelectedPhotoAccess.uri(chosen.get(0)), SelectedPhotoAccess.mime(chosen.get(0)));
        if (multiple) {
            ClipData clip = ClipData.newRawUri("已授权图片", SelectedPhotoAccess.uri(chosen.get(0)));
            for (int i = 1; i < chosen.size(); i++) clip.addItem(new ClipData.Item(SelectedPhotoAccess.uri(chosen.get(i))));
            data.setClipData(clip);
        }
        // These are virtual URIs resolved inside the guest, never grants on the real MediaStore.
        setResult(RESULT_OK, data); finish();
    }
}
