package com.czs.scanlite;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 单页大图查看 + 方向旋转（v3.2）。
 * 旋转直接写回页图文件，因此返回后缩略图、单页结果页、导出 PDF/JPG、OCR、分享全部使用旋转后的方向。
 */
public class PageViewActivity extends AppCompatActivity {

    private File pageFile;
    private ImageView imageView;
    private View topBar, hint;
    private boolean immersive = false;
    private boolean busy = false;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_page_view);

        String path = getIntent().getStringExtra("path");
        if (path == null || !new File(path).exists()) {
            Toast.makeText(this, "页面不存在", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        pageFile = new File(path);

        imageView = findViewById(R.id.pageImage);
        topBar = findViewById(R.id.topBar);
        hint = findViewById(R.id.hint);
        TextView btnRotate = findViewById(R.id.btnRotate);
        Ui.press(findViewById(R.id.btnBack));
        Ui.press(btnRotate);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnRotate.setOnClickListener(v -> rotate());
        imageView.setOnClickListener(v -> {
            immersive = !immersive;
            topBar.setVisibility(immersive ? View.GONE : View.VISIBLE);
            hint.setVisibility(immersive ? View.GONE : View.VISIBLE);
        });

        loadPreview();
    }

    private void loadPreview() {
        Bitmap bmp = ImageUtil.decodeFile(pageFile.getAbsolutePath(), 2200);
        if (bmp != null) imageView.setImageBitmap(bmp);
    }

    private void rotate() {
        if (busy) return;
        busy = true;
        executor.execute(() -> {
            boolean ok = ImageUtil.rotateSavedPage90(pageFile);
            main.post(() -> {
                busy = false;
                if (isFinishing() || isDestroyed()) return;
                if (ok) {
                    loadPreview();
                    setResult(Activity.RESULT_OK, new Intent().putExtra("path", pageFile.getAbsolutePath()));
                    Toast.makeText(this, "已旋转，导出方向同步更新", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "旋转失败", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
