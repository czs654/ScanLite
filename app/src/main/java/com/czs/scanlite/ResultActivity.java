package com.czs.scanlite;

import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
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

/** 单页扫描结果页：保存 PDF / 图片 / 提取文字 / 分享。 */
public class ResultActivity extends AppCompatActivity {

    private File imageFile;
    private ImageView imageView;
    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_result);

        imageView = findViewById(R.id.resultImage);
        executor = Executors.newSingleThreadExecutor();

        String path = getIntent().getStringExtra("path");
        if (path == null || !new File(path).exists()) {
            Toast.makeText(this, "没有可预览的页面", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        imageFile = new File(path);
        Bitmap bmp = ImageUtil.decodeFile(path, 1800);
        if (bmp != null) imageView.setImageBitmap(bmp);

        Ui.press(findViewById(R.id.btnBack));
        Ui.tint(findViewById(R.id.btnBack), Ui.color("#24211E"));
        Ui.press(findViewById(R.id.btnSavePdf));
        Ui.press(findViewById(R.id.btnSaveJpg));
        Ui.press(findViewById(R.id.btnOcr));
        Ui.press(findViewById(R.id.btnShare));
        Ui.press(findViewById(R.id.btnRescan));
        Ui.press(findViewById(R.id.btnRotate));
        TextViewBack();
        imageView.setOnClickListener(v -> {
            Intent i = new Intent(this, PageViewActivity.class);
            i.putExtra("path", imageFile.getAbsolutePath());
            startActivity(i);
        });
        findViewById(R.id.btnRotate).setOnClickListener(v -> rotatePage());
        findViewById(R.id.btnSavePdf).setOnClickListener(v -> savePdf());
        findViewById(R.id.btnSaveJpg).setOnClickListener(v -> saveJpg());
        findViewById(R.id.btnOcr).setOnClickListener(v -> {
            Intent i = new Intent(this, OcrActivity.class);
            i.putExtra("path", imageFile.getAbsolutePath());
            startActivity(i);
        });
        findViewById(R.id.btnShare).setOnClickListener(v -> {
            try {
                ExportUtil.shareFile(this, imageFile, "image/jpeg", "分享扫描件");
            } catch (Throwable t) {
                Toast.makeText(this, "分享失败", Toast.LENGTH_SHORT).show();
            }
        });
        String auto = getIntent().getStringExtra("auto");
        if ("pdf".equals(auto)) savePdf();
        else if ("jpg".equals(auto)) saveJpg();
        findViewById(R.id.btnRescan).setOnClickListener(v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.putExtra("mode", "doc").putExtra("scanMode", "single");
            startActivity(i);
            finish();
        });
    }

    private void TextViewBack() {
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (imageFile != null && imageFile.exists()) {
            Bitmap bmp = ImageUtil.decodeFile(imageFile.getAbsolutePath(), 1800);
            if (bmp != null) imageView.setImageBitmap(bmp);
        }
    }

    /** 旋转页图并原地写回，后续 PDF/JPG/OCR/分享都按旋转后的方向导出。 */
    private void rotatePage() {
        final File f = imageFile;
        if (f == null || !f.exists()) return;
        executor.execute(() -> {
            boolean ok = ImageUtil.rotateSavedPage90(f);
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (ok) {
                    Bitmap bmp = ImageUtil.decodeFile(f.getAbsolutePath(), 1800);
                    if (bmp != null) imageView.setImageBitmap(bmp);
                    Toast.makeText(this, "已旋转，导出方向同步更新", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "旋转失败", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private String stamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    private void savePdf() {
        executor.execute(() -> {
            try {
                String name = "Scan_" + stamp() + ".pdf";
                File dir = new File(getCacheDir(), "export");
                if (!dir.exists()) dir.mkdirs();
                File pdf = new File(dir, name);
                ExportUtil.buildPdfFromFiles(getApplicationContext(),
                        Collections.singletonList(imageFile), pdf);
                String saved = ExportUtil.savePdfToDownloads(getApplicationContext(), pdf, name);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showExportDialog(pdf, saved);
                });
            } catch (Throwable t) {
                main.post(() -> Toast.makeText(this, "导出失败：" + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showExportDialog(File pdf, String savedPath) {
        String msg = savedPath != null ? "已保存到 " + savedPath : "文件已生成：" + pdf.getAbsolutePath();
        new AlertDialog.Builder(this)
                .setTitle("导出成功")
                .setMessage(msg)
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

    private void saveJpg() {
        executor.execute(() -> {
            String name = "Scan_" + stamp() + ".jpg";
            String saved = ExportUtil.saveImageToPictures(getApplicationContext(), imageFile, name);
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
