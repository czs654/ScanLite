package com.czs.scanlite;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 证件扫描结果：正反面按 A4（85.6×54mm 原尺寸）排版 → PDF / JPG / 分享。 */
public class IdResultActivity extends AppCompatActivity {

    private Bitmap composed;
    private File composedFile;
    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_id_result);
        executor = Executors.newSingleThreadExecutor();

        Ui.press(findViewById(R.id.btnBack));
        Ui.tint(findViewById(R.id.btnBack), Ui.color("#24211E"));
        Ui.press(findViewById(R.id.btnSavePdf));
        Ui.press(findViewById(R.id.btnSaveJpg));
        Ui.press(findViewById(R.id.btnShare));
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        ImageView preview = findViewById(R.id.idPreview);

        String front = getIntent().getStringExtra("front");
        String back = getIntent().getStringExtra("back");
        if (front == null || back == null) {
            Toast.makeText(this, "缺少证件图片", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        executor.execute(() -> {
            Bitmap layout = compose(new File(front), new File(back));
            File out = new File(getCacheDir(), "id_layout_" + System.currentTimeMillis() + ".jpg");
            ImageUtil.saveJpeg(layout, out, 95);
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                composed = layout;
                composedFile = out;
                preview.setImageBitmap(layout);
                findViewById(R.id.btnSavePdf).setOnClickListener(v -> savePdf());
                findViewById(R.id.btnSaveJpg).setOnClickListener(v -> saveJpg());
                findViewById(R.id.btnShare).setOnClickListener(v -> {
                    try {
                        ExportUtil.shareFile(this, composedFile, "image/jpeg", "分享证件扫描件");
                    } catch (Throwable t) { Toast.makeText(this, "分享失败", Toast.LENGTH_SHORT).show(); }
                });
            });
        });
    }

    /** A4 画布（1240×1754）：正面在上、反面在下，证件按 85.6×54mm 比例放置。 */
    private Bitmap compose(File frontF, File backF) {
        int W = 1240, H = 1754;
        Bitmap page = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(page);
        c.drawColor(Color.WHITE);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        float cardW = W * 85.6f / 210f;          // 约 505px
        float cardH = cardW * 54f / 85.6f;       // 约 319px
        float top = H * 0.11f;
        float gap = H * 0.07f;
        Bitmap f = ImageUtil.decodeFile(frontF.getAbsolutePath(), 1600);
        Bitmap b = ImageUtil.decodeFile(backF.getAbsolutePath(), 1600);
        drawFitted(c, f, new RectF((W - cardW) / 2f, top, (W + cardW) / 2f, top + cardH), paint);
        float top2 = top + cardH + gap;
        drawFitted(c, b, new RectF((W - cardW) / 2f, top2, (W + cardW) / 2f, top2 + cardH), paint);
        if (f != null) f.recycle();
        if (b != null) b.recycle();
        return page;
    }

    private void drawFitted(Canvas c, Bitmap bmp, RectF dst, Paint paint) {
        if (bmp == null) return;
        float s = Math.min(dst.width() / bmp.getWidth(), dst.height() / bmp.getHeight());
        float dw = bmp.getWidth() * s, dh = bmp.getHeight() * s;
        float left = dst.left + (dst.width() - dw) / 2f;
        float top = dst.top + (dst.height() - dh) / 2f;
        c.drawBitmap(bmp, null, new RectF(left, top, left + dw, top + dh), paint);
    }

    private String stamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    private void savePdf() {
        if (composedFile == null) return;
        executor.execute(() -> {
            try {
                String name = "IDCard_" + stamp() + ".pdf";
                File dir = new File(getCacheDir(), "export");
                if (!dir.exists()) dir.mkdirs();
                File pdf = new File(dir, name);
                ExportUtil.buildPdfFromFiles(getApplicationContext(),
                        Collections.singletonList(composedFile), pdf);
                String saved = ExportUtil.savePdfToDownloads(getApplicationContext(), pdf, name);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("导出成功")
                            .setMessage(saved != null ? "已保存到 " + saved : "文件已生成：" + pdf.getAbsolutePath())
                            .setPositiveButton("分享", (d, w) -> ExportUtil.shareFile(this, pdf, "application/pdf", "分享 PDF"))
                            .setNeutralButton("打开", (d, w) -> {
                                try { ExportUtil.openFile(this, pdf, "application/pdf"); }
                                catch (Throwable t) { Toast.makeText(this, "没有可打开 PDF 的应用", Toast.LENGTH_SHORT).show(); }
                            })
                            .setNegativeButton("关闭", null).show();
                });
            } catch (Throwable t) {
                main.post(() -> Toast.makeText(this, "导出失败：" + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void saveJpg() {
        if (composedFile == null) return;
        executor.execute(() -> {
            String name = "IDCard_" + stamp() + ".jpg";
            String saved = ExportUtil.saveImageToPictures(getApplicationContext(), composedFile, name);
            main.post(() -> Toast.makeText(this,
                    saved != null ? "已保存到 相册/ScanLite" : "保存失败", Toast.LENGTH_LONG).show());
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) executor.shutdownNow();
    }
}
