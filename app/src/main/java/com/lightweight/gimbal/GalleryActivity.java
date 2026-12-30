package com.lightweight.gimbal;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Grid of the photos and videos taken with this app, newest first. */
public final class GalleryActivity extends Activity {
    private static final class Item {
        final Uri uri;
        final boolean video;

        Item(Uri uri, boolean video) {
            this.uri = uri;
            this.video = video;
        }
    }

    private final List<Item> items = new ArrayList<>();
    private final LruCache<Uri, Bitmap> thumbs = new LruCache<>(80);
    private final Map<Uri, Boolean> round = new HashMap<>(); // which are 360 photos
    private final ExecutorService loader = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View old, ViewGroup parent) { return cell(items.get(i), old, parent); }
    };
    private TextView empty;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        GridView grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(115));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(2));
        grid.setVerticalSpacing(dp(2));
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, i, id) -> startActivity(
                new Intent(this, ViewActivity.class)
                        .setData(items.get(i).uri)
                        .putExtra(ViewActivity.VIDEO, items.get(i).video)));

        empty = new TextView(this);
        empty.setText("No photos or videos yet");
        empty.setGravity(Gravity.CENTER);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);
        root.addView(grid);
        root.addView(empty);
        setContentView(root);
    }

    // Reload on every return, so deletions and trimmed copies show up.
    @Override
    protected void onResume() {
        super.onResume();
        items.clear();
        String type = MediaStore.Files.FileColumns.MEDIA_TYPE;
        // Without storage permission this only returns files this app created.
        try (Cursor c = getContentResolver().query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                new String[] { MediaStore.MediaColumns._ID, type },
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE 'DCIM/Gimbal%' AND " + type + " IN (?,?)",
                new String[] { String.valueOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE),
                        String.valueOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) },
                MediaStore.MediaColumns.DATE_ADDED + " DESC, " + MediaStore.MediaColumns._ID + " DESC")) {
            while (c != null && c.moveToNext()) {
                boolean video = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
                Uri collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                items.add(new Item(Uri.withAppendedPath(collection, c.getString(0)), video));
            }
        }
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    @Override
    protected void onDestroy() {
        loader.shutdownNow();
        super.onDestroy();
    }

    private View cell(Item item, View old, ViewGroup parent) {
        FrameLayout cell = (FrameLayout) old;
        if (cell == null) {
            int side = ((GridView) parent).getColumnWidth();
            cell = new FrameLayout(this);
            cell.setLayoutParams(new GridView.LayoutParams(-1, side > 0 ? side : dp(115)));
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cell.addView(image, new FrameLayout.LayoutParams(-1, -1));
            TextView play = new TextView(this);
            play.setText("▶");
            play.setTextSize(20);
            play.setTextColor(Color.WHITE);
            play.setShadowLayer(6, 0, 0, Color.BLACK);
            cell.addView(play, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));
            TextView all = new TextView(this);
            all.setText("360°");
            all.setTextSize(16);
            all.setTextColor(Color.WHITE);
            all.setShadowLayer(6, 0, 0, Color.BLACK);
            all.setPadding(0, 0, dp(6), dp(2));
            cell.addView(all, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
        }
        ImageView image = (ImageView) cell.getChildAt(0);
        View all = cell.getChildAt(2);
        cell.getChildAt(1).setVisibility(item.video ? View.VISIBLE : View.GONE);
        all.setVisibility(Boolean.TRUE.equals(round.get(item.uri)) ? View.VISIBLE : View.GONE);
        image.setTag(item.uri);
        Bitmap ready = thumbs.get(item.uri);
        image.setImageBitmap(ready);
        if (ready == null) {
            loader.execute(() -> {
                boolean whole = !item.video && is360(item.uri);
                try {
                    Bitmap b = getContentResolver().loadThumbnail(item.uri, new Size(320, 320), null);
                    main.post(() -> {
                        thumbs.put(item.uri, b);
                        round.put(item.uri, whole);
                        // The cell may have been reused for another item meanwhile.
                        if (!item.uri.equals(image.getTag())) return;
                        image.setImageBitmap(b);
                        all.setVisibility(whole ? View.VISIBLE : View.GONE);
                    });
                } catch (IOException | RuntimeException e) {
                    android.util.Log.w("Gimbal", "No thumbnail for " + item.uri, e);
                }
            });
        }
        return cell;
    }

    private boolean is360(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return Sphere.read(in) != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
