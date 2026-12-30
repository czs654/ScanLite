package com.czs.scanlite;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 文字提取结果页：复制 / 存 TXT / 转 Word / 分享。 */
public class OcrActivity extends AppCompatActivity {

    private EditText ocrText;
    private ProgressBar progress;
    private TextView status;
    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean recognized = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ocr);

        ocrText = findViewById(R.id.ocrText);
        progress = findViewById(R.id.ocrProgress);
        status = findViewById(R.id.ocrStatus);
        executor = Executors.newSingleThreadExecutor();

        Ui.tint(findViewById(R.id.btnBack), Ui.color("#24211E"));
        Ui.press(findViewById(R.id.btnBack));
        Ui.press(findViewById(R.id.btnCopy));
        Ui.press(findViewById(R.id.btnTxt));
        Ui.press(findViewById(R.id.btnWord));
        Ui.press(findViewById(R.id.btnShareText));

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnCopy).setOnClickListener(v -> {
            String t = ocrText.getText().toString();
            if (!recognized || t.isEmpty()) { toast("还没有识别结果"); return; }
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("ocr", t));
            toast("已复制");
        });
        findViewById(R.id.btnTxt).setOnClickListener(v -> exportText("txt"));
        findViewById(R.id.btnWord).setOnClickListener(v -> exportText("docx"));
        findViewById(R.id.btnShareText).setOnClickListener(v -> {
            String t = ocrText.getText().toString();
            if (!recognized || t.isEmpty()) { toast("还没有识别结果"); return; }
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, t);
            startActivity(Intent.createChooser(send, "分享文字"));
        });

        String path = getIntent().getStringExtra("path");
        if (path == null) { toast("缺少图片"); finish(); return; }
        runOcr(new File(path));
    }

    private void runOcr(File file) {
        Ui.appear(progress);
        Ui.appear(status);
        Ui.fadeText(status, "正在识别文字…");
        executor.execute(() -> {
            try {
                Bitmap bmp = ImageUtil.decodeFile(file.getAbsolutePath(), 2400);
                if (bmp == null) throw new IllegalStateException("图片读取失败");
                String text = OcrEngine.recognize(bmp);
                bmp.recycle();
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Ui.disappear(progress);
                    recognized = true;
                    if (text == null || text.trim().isEmpty()) {
                        Ui.fadeText(status, "没有识别到文字，可返回重拍（尽量正对、光线均匀）");
                    } else {
                        Ui.disappear(status);
                        ocrText.setText(text);
                    }
                });
            } catch (Throwable t) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Ui.disappear(progress);
                    Ui.fadeText(status, "识别失败：" + t.getMessage());
                });
            }
        });
    }

    private void exportText(String type) {
        String t = ocrText.getText().toString();
        if (!recognized || t.trim().isEmpty()) { toast("还没有识别结果"); return; }
        executor.execute(() -> {
            try {
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                File dir = new File(getCacheDir(), "export");
                if (!dir.exists()) dir.mkdirs();
                String saved;
                if ("txt".equals(type)) {
                    File f = new File(dir, "OCR_" + ts + ".txt");
                    try (FileOutputStream fos = new FileOutputStream(f)) {
                        fos.write(t.getBytes(StandardCharsets.UTF_8));
                    }
                    saved = ExportUtil.saveTextToDownloads(getApplicationContext(), f, f.getName(), "text/plain");
                } else {
                    File f = new File(dir, "OCR_" + ts + ".docx");
                    DocxWriter.write(f, t);
                    saved = ExportUtil.saveTextToDownloads(getApplicationContext(), f,
                            f.getName(), "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
                }
                final String msg = saved != null ? ("已保存到 " + saved) : "保存失败";
                main.post(() -> toast(msg));
            } catch (Throwable ex) {
                main.post(() -> toast("保存失败：" + ex.getMessage()));
            }
        });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) executor.shutdownNow();
    }
}
