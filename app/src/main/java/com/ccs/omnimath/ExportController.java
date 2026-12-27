package com.ccs.omnimath;

import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Exports images and text to a file the user picks, or hands them to another app.
 *
 * <p>The content is written to the cache before the file picker opens and copied from there
 * afterwards. The activity may be destroyed while the picker is open, for example when the
 * screen rotates, and whatever it kept in memory would be gone by then.</p>
 */
final class ExportController {

    static final int IMAGE = 0;
    static final int PROJECT = 1;
    static final int TABLE = 2;

    private static final String[] MIME_TYPES = {"image/png", "application/json", "text/csv"};
    private static final String[] FILE_NAMES = {
            "OmniMath-graph.png", "OmniMath-project.json", "OmniMath-values.csv"};
    private static final long SHARED_FILE_LIFETIME_MS = 24L * 60L * 60L * 1000L;
    private static final int PREVIEW_PIXELS = 640;
    private static final int EXPORT_PIXELS = 2048;

    interface ImageSource {
        @NonNull
        Bitmap render(int size, float zoom, boolean grid, boolean axes, boolean labels,
                      boolean points);
    }

    private interface Content {
        void writeTo(OutputStream output) throws IOException;
    }

    private final AppCompatActivity activity;
    private final Workspace workspace;
    private final Executor worker;
    @SuppressWarnings("unchecked")
    private final ActivityResultLauncher<String>[] launchers = new ActivityResultLauncher[3];
    /** Draws the image in the open dialog anew. */
    @Nullable private Runnable preview;

    ExportController(
            @NonNull AppCompatActivity activity, @NonNull Workspace workspace,
            @NonNull Executor worker) {
        this.activity = activity;
        this.workspace = workspace;
        this.worker = worker;
        for (int i = 0; i < launchers.length; ++i) {
            int type = i;
            launchers[i] = activity.registerForActivityResult(
                    new ActivityResultContracts.CreateDocument(MIME_TYPES[i]),
                    uri -> finish(type, uri));
        }
    }

    void exportText(int type, @NonNull String text) {
        start(type, text(text));
    }

    void shareText(int type, @NonNull String text) {
        share(type, text(text));
    }

    private static Content text(String text) {
        return output -> output.write(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Content image(Bitmap bitmap) {
        return output -> {
            try {
                PngExporter.write300Dpi(bitmap, output);
            } finally {
                bitmap.recycle();
            }
        };
    }

    private File cachedFile(int type) throws IOException {
        File directory = new File(activity.getCacheDir(), "export");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create export storage");
        }
        return new File(directory, FILE_NAMES[type]);
    }

    private void start(int type, Content content) {
        worker.execute(() -> {
            try {
                try (OutputStream output = new FileOutputStream(cachedFile(type))) {
                    content.writeTo(output);
                }
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()) launchers[type].launch(FILE_NAMES[type]);
                });
            } catch (IOException | RuntimeException error) {
                fail(error);
            }
        });
    }

    /** Lets the user pick an app to send the content to. */
    private void share(int type, Content content) {
        worker.execute(() -> {
            try {
                File shared = new File(activity.getCacheDir(), "share");
                deleteOldFiles(shared);
                // The other app may read the file much later, so the next one must not replace it.
                File directory = new File(shared, String.valueOf(System.currentTimeMillis()));
                if (!directory.isDirectory() && !directory.mkdirs()) {
                    throw new IOException("Cannot create storage for shared files");
                }
                File file = new File(directory, FILE_NAMES[type]);
                try (OutputStream output = new FileOutputStream(file)) {
                    content.writeTo(output);
                }
                Uri uri = FileProvider.getUriForFile(
                        activity, activity.getPackageName() + ".files", file);
                Intent intent = new Intent(Intent.ACTION_SEND)
                        .setType(MIME_TYPES[type])
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                // The permission to read a file goes with the clip data.
                intent.setClipData(ClipData.newRawUri(null, uri));
                // This app opens projects too, but there is no point in sending one to itself.
                Intent chooser = Intent.createChooser(intent, null)
                        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[]{
                                new ComponentName(activity, OpenProjectActivity.class)});
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()) activity.startActivity(chooser);
                });
            } catch (IOException | RuntimeException error) {
                fail(error);
            }
        });
    }

    private static void deleteOldFiles(File shared) {
        File[] directories = shared.listFiles();
        if (directories == null) return;
        long now = System.currentTimeMillis();
        for (File directory : directories) {
            if (now - directory.lastModified() < SHARED_FILE_LIFETIME_MS) continue;
            File[] files = directory.listFiles();
            boolean empty = files != null;
            for (int i = 0; empty && i < files.length; ++i) empty = files[i].delete();
            if (!empty || !directory.delete()) {
                android.util.Log.w("OmniMath", "Cannot delete " + directory);
            }
        }
    }

    private void finish(int type, @Nullable Uri uri) {
        worker.execute(() -> {
            File file = null;
            try {
                file = cachedFile(type);
                if (uri == null) return;
                // "t" replaces the content of an existing file instead of overwriting its start.
                try (InputStream input = new FileInputStream(file);
                     OutputStream output =
                             activity.getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("Cannot open the chosen file");
                    byte[] buffer = new byte[16_384];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                }
                activity.runOnUiThread(() -> workspace.showMessage(type == IMAGE
                        ? R.string.export_success : R.string.export_file_success));
            } catch (IOException | RuntimeException error) {
                fail(error);
            } finally {
                if (file != null && !file.delete()) file.deleteOnExit();
            }
        });
    }

    private void fail(Exception error) {
        android.util.Log.e("OmniMath", "Export failed", error);
        activity.runOnUiThread(() -> workspace.showMessage(R.string.export_failed));
    }

    /** The graph has changed. */
    void refreshImagePreview() {
        if (preview != null) preview.run();
    }

    void showImagePreview(@NonNull ImageSource source) {
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Forms.dp(activity, 24), Forms.dp(activity, 8),
                Forms.dp(activity, 24), 0);

        ImageView image = new ImageView(activity);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        content.addView(image, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Forms.dp(activity, 280)));

        TextView zoomLabel = new TextView(activity);
        zoomLabel.setPadding(0, Forms.dp(activity, 12), 0, 0);
        content.addView(zoomLabel);
        Slider zoom = new Slider(activity);
        zoom.setValueFrom(50f);
        zoom.setValueTo(300f);
        zoom.setStepSize(10f);
        zoom.setValue(100f);
        content.addView(zoom);

        MaterialCheckBox grid = checkBox(R.string.export_grid);
        MaterialCheckBox axes = checkBox(R.string.export_axes);
        MaterialCheckBox labels = checkBox(R.string.export_labels);
        MaterialCheckBox points = checkBox(R.string.export_points);
        content.addView(pair(grid, axes));
        content.addView(pair(labels, points));

        Bitmap[] shown = new Bitmap[1];
        Runnable refresh = () -> {
            zoomLabel.setText(activity.getString(
                    R.string.export_zoom, Math.round(zoom.getValue())));
            Bitmap next = source.render(PREVIEW_PIXELS, zoom.getValue() / 100f,
                    grid.isChecked(), axes.isChecked(), labels.isChecked(), points.isChecked());
            image.setImageBitmap(next);
            if (shown[0] != null && shown[0] != next) shown[0].recycle();
            shown[0] = next;
        };
        zoom.addOnChangeListener((slider, value, fromUser) -> refresh.run());
        for (MaterialCheckBox box : new MaterialCheckBox[]{grid, axes, labels, points}) {
            box.setOnCheckedChangeListener((button, checked) -> refresh.run());
        }
        refresh.run();
        preview = refresh;

        Supplier<Content> file = () -> image(
                source.render(EXPORT_PIXELS, zoom.getValue() / 100f, grid.isChecked(),
                        axes.isChecked(), labels.isChecked(), points.isChecked()));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.export_title)
                .setView(scroll)
                .setNeutralButton(R.string.share, (dialog, which) -> share(IMAGE, file.get()))
                .setPositiveButton(R.string.export_save,
                        (dialog, which) -> start(IMAGE, file.get()))
                .setOnDismissListener(dialog -> {
                    preview = null;
                    image.setImageDrawable(null);
                    if (shown[0] != null) shown[0].recycle();
                });
        // A phone in portrait has no room for a third button; the back key cancels as well.
        if (activity.getResources().getConfiguration().screenWidthDp >= 480) {
            builder.setNegativeButton(android.R.string.cancel, null);
        }
        builder.show();
    }

    private LinearLayout pair(MaterialCheckBox first, MaterialCheckBox second) {
        LinearLayout row = new LinearLayout(activity);
        row.addView(first, new LinearLayout.LayoutParams(0, Forms.dp(activity, 48), 1f));
        row.addView(second, new LinearLayout.LayoutParams(0, Forms.dp(activity, 48), 1f));
        return row;
    }

    private MaterialCheckBox checkBox(@StringRes int text) {
        MaterialCheckBox checkBox = new MaterialCheckBox(activity);
        checkBox.setText(text);
        checkBox.setChecked(true);
        return checkBox;
    }
}
