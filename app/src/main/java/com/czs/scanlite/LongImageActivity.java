package com.czs.scanlite;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 合并长图 / 图片转 PDF：多选图片，纵向拼接成一张长图，或打包成一页一张的 PDF。 */
public class LongImageActivity extends AppCompatActivity {

    private static final String TAG = "ScanLite";
    private static final int TARGET_WIDTH = 1080;
    private static final int MAX_TOTAL_HEIGHT = 18000;

    private TextView tvTitle, tvHint, tvSelected, tvEmpty;
    private ImageView previewImage;
    private ProgressBar progress;
    private HorizontalScrollView previewScroll;
    private LinearLayout previewRow;

    private final List<Uri> selected = new ArrayList<>();
    private String type = "long";   // long / pdf
    private boolean busy = false;

    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());

    private ActivityResultLauncher<PickVisualMediaRequest> pickLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_long_image);

        if (getIntent().getStringExtra("type") != null) type = getIntent().getStringExtra("type");

        tvTitle = findViewById(R.id.tvTitle);
        tvHint = findViewById(R.id.tvHint);
        tvSelected = findViewById(R.id.tvSelected);
        tvEmpty = findViewById(R.id.tvEmpty);
        previewImage = findViewById(R.id.previewImage);
        progress = findViewById(R.id.progress);
        previewScroll = findViewById(R.id.previewScroll);
        previewRow = findViewById(R.id.previewRow);

        executor = Executors.newSingleThreadExecutor();

        if ("pdf".equals(type)) {
            tvTitle.setText("图片转 PDF");
            tvHint.setText("选择多张图片，按选择顺序每张一页生成 PDF");
            tvEmpty.setText("选择图片后点“生成 PDF”");
            ((TextView) findViewById(R.id.btnGenerate)).setText("生成 PDF");
        } else {
            tvTitle.setText("合并长图");
            tvHint.setText("选择多张图片，按顺序纵向拼接成一张长图");
        }

        Ui.press(findViewById(R.id.btnBack));
        Ui.tint(findViewById(R.id.btnBack), Ui.color("#24211E"));
        Ui.press(findViewById(R.id.btnPick));
        Ui.press(findViewById(R.id.btnGenerate));
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        pickLauncher = registerForActivityResult(
                new ActivityResultContracts.PickMultipleVisualMedia(30), uris -> {
                    if (uris == null || uris.isEmpty()) return;
                    selected.clear();
                    selected.addAll(uris);
                    refreshThumbs();
                    updateHint();
                });

        findViewById(R.id.btnPick).setOnClickListener(v ->
                pickLauncher.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));

        findViewById(R.id.btnGenerate).setOnClickListener(v -> generate());

        updateHint();
    }

    private void updateHint() {
        if (selected.isEmpty()) {
            tvSelected.setText("还没有选择图片");
            previewScroll.setVisibility(View.GONE);
        } else {
            tvSelected.setText("已选 " + selected.size() + " 张（点缩略图可移除）");
            previewScroll.setVisibility(View.VISIBLE);
        }
    }

    private void refreshThumbs() {
        previewRow.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int size = (int) (64 * d);
        for (int i = 0; i < selected.size(); i++) {
            final int index = i;
            ImageView iv = new ImageView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.rightMargin = (int) (8 * d);
            iv.setLayoutParams(lp);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundResource(R.drawable.bg_icon_tile);
            Ui.press(iv);
            executor.execute(() -> {
                Bitmap thumb = decodeSmall(selected.get(index), 220);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (thumb != null) iv.setImageBitmap(thumb);
                });
            });
            iv.setOnClickListener(v -> {
                if (busy || index >= selected.size()) return;
                selected.remove(index);
                refreshThumbs();
                updateHint();
            });
            previewRow.addView(iv);
        }
    }

    private Bitmap decodeSmall(Uri uri, int maxSide) {
        try {
            ImageDecoder.Source src = ImageDecoder.createSource(getContentResolver(), uri);
            return ImageDecoder.decodeBitmap(src, (decoder, info, s) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int ls = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                int sample = 1;
                while (ls / sample > maxSide) sample *= 2;
                decoder.setTargetSampleSize(sample);
            });
        } catch (Throwable t) {
            Log.e(TAG, "decodeSmall failed", t);
            return null;
        }
    }

    private File decodeToCache(Uri uri, int maxSide, File dir) throws Exception {
        Bitmap bmp = decodeSmall(uri, maxSide);
        if (bmp == null) throw new IllegalStateException("图片读取失败");
        File f = new File(dir, "src_" + System.nanoTime() + ".jpg");
        ImageUtil.saveJpeg(bmp, f, 94);
        bmp.recycle();
        return f;
    }

    private void generate() {
        if (busy) return;
        if (selected.isEmpty()) {
            Toast.makeText(this, "请先选择图片", Toast.LENGTH_SHORT).show();
            return;
        }
        busy = true;
        progress.setVisibility(View.VISIBLE);
        tvEmpty.setVisibility(View.GONE);
        final List<Uri> uris = new ArrayList<>(selected);

        executor.execute(() -> {
            try {
                File dir = new File(getCacheDir(), "export");
                if (!dir.exists()) dir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                List<File> srcFiles = new ArrayList<>();
                for (Uri u : uris) srcFiles.add(decodeToCache(u, 2400, dir));

                if ("pdf".equals(type)) {
                    String name = "PDF_" + ts + ".pdf";
                    File pdf = new File(dir, name);
                    ExportUtil.buildPdfFromFiles(getApplicationContext(), srcFiles, pdf);
                    String saved = ExportUtil.savePdfToDownloads(getApplicationContext(), pdf, name);
                    main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        busy = false;
                        progress.setVisibility(View.GONE);
                        showPdfDialog(pdf, saved);
                    });
                } else {
                    Bitmap longImg = buildLongImage(srcFiles);
                    String name = "Long_" + ts + ".jpg";
                    File out = new File(dir, name);
                    ImageUtil.saveJpeg(longImg, out, 92);
                    longImg.recycle();
                    String saved = ExportUtil.saveImageToPictures(getApplicationContext(), out, name);
                    Bitmap preview = ImageUtil.decodeFile(out.getAbsolutePath(), 1400);
                    main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        busy = false;
                        progress.setVisibility(View.GONE);
                        if (preview != null) {
                            previewImage.setImageBitmap(preview);
                            previewImage.setVisibility(View.VISIBLE);
                            tvEmpty.setVisibility(View.GONE);
                        }
                        new AlertDialog.Builder(this)
                                .setTitle("长图已生成")
                                .setMessage(saved != null ? "已保存到 " + saved : "已生成到应用缓存")
                                .setPositiveButton("分享", (d, w) ->
                                        ExportUtil.shareFile(this, out, "image/jpeg", "分享长图"))
                                .setNegativeButton("关闭", null)
                                .show();
                    });
                }
            } catch (Throwable t) {
                Log.e(TAG, "generate failed", t);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    busy = false;
                    progress.setVisibility(View.GONE);
                    Toast.makeText(this, "生成失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    /** 按统一宽度纵向拼接，总高超过上限时整体缩小。 */
    private Bitmap buildLongImage(List<File> files) {
        List<Bitmap> bitmaps = new ArrayList<>();
        int width = TARGET_WIDTH;
        long totalH = 0;
        for (File f : files) {
            Bitmap b = ImageUtil.decodeFile(f.getAbsolutePath(), 3200);
            if (b == null) continue;
            float sc = width / (float) b.getWidth();
            int h = Math.max(1, Math.round(b.getHeight() * sc));
            Bitmap scaled = Bitmap.createScaledBitmap(b, width, h, true);
            if (scaled != b) b.recycle();
            bitmaps.add(scaled);
            totalH += h;
        }
        if (bitmaps.isEmpty()) throw new IllegalStateException("没有可用图片");
        int finalW = width;
        if (totalH > MAX_TOTAL_HEIGHT) {
            double shrink = MAX_TOTAL_HEIGHT / (double) totalH;
            finalW = Math.max(320, (int) (width * shrink));
        }
        double ratio = finalW / (double) width;
        int total = 0;
        for (Bitmap b : bitmaps) total += Math.max(1, (int) Math.round(b.getHeight() * ratio));

        Bitmap out = Bitmap.createBitmap(finalW, Math.max(1, total), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        int y = 0;
        for (Bitmap b : bitmaps) {
            int w = Math.max(1, (int) Math.round(b.getWidth() * ratio));
            int h = Math.max(1, (int) Math.round(b.getHeight() * ratio));
            c.drawBitmap(b, null, new android.graphics.Rect(0, y, w, y + h), paint);
            y += h;
            b.recycle();
        }
        return out;
    }

    private void showPdfDialog(File pdf, String saved) {
        new AlertDialog.Builder(this)
                .setTitle("PDF 已生成")
                .setMessage(saved != null ? "已保存到 " + saved : "已生成：" + pdf.getAbsolutePath())
                .setPositiveButton("分享", (d, w) -> ExportUtil.shareFile(this, pdf, "application/pdf", "分享 PDF"))
                .setNeutralButton("打开", (d, w) -> {
                    try {
                        ExportUtil.openFile(this, pdf, "application/pdf");
                    } catch (Throwable t) {
                        Toast.makeText(this, "没有可打开 PDF 的应用", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) executor.shutdownNow();
    }
}
