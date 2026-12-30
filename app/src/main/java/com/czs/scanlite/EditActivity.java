package com.czs.scanlite;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PointF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import org.opencv.core.Mat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 两步编辑：① 裁切（拖动四角） ② 滤镜（智能/打印/黑白…）→ 完成加入页面列表。
 */
public class EditActivity extends AppCompatActivity implements CropOverlayView.OnQuadChangedListener {

    private static final String TAG = "ScanLite";
    private static final int MAX_SIDE = 2600;

    private ImageView editImage;
    private CropOverlayView editOverlay;
    private ProgressBar progress;
    private View btnCancel;
    private TextView tvTitle, btnRotate, btnRetake, btnNext, btnPrev, btnDone;
    private LinearLayout cropBar, filterBar, filterRow;

    private Bitmap original;
    private PointF[] quad;
    private Mat warped;
    private Bitmap resultBitmap;
    private Filters.Filter currentFilter = Filters.Filter.SMART;
    private Filters.Filter initialFilter = Filters.Filter.SMART;
    private String next = "pages";   // result / pages / id_front / id_back
    private String idFrontPath;
    private String originMode, originScanMode, originSide, originFront, originFilter;

    private int stage = 0; // 0 = 裁切, 1 = 滤镜
    private int generation = 0;
    private boolean busy = false;
    private boolean saving = false;

    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<TextView> chipViews = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_edit);

        Intent src = getIntent();
        String path = src.getStringExtra("path");
        if (src.getStringExtra("next") != null) next = src.getStringExtra("next");
        idFrontPath = src.getStringExtra("idFront");
        // 记住来源相机参数，供「重拍」原路返回（P1-2 修复）
        originMode = src.getStringExtra("mode");
        originScanMode = src.getStringExtra("scanMode");
        originSide = src.getStringExtra("side");
        originFront = src.getStringExtra("front");
        originFilter = src.getStringExtra("filter");
        String filterName = getIntent().getStringExtra("filter");
        if (filterName != null) {
            try {
                initialFilter = Filters.Filter.valueOf(filterName);
            } catch (Throwable ignored) { }
        }
        currentFilter = initialFilter;
        executor = Executors.newSingleThreadExecutor();

        editImage = findViewById(R.id.editImage);
        editOverlay = findViewById(R.id.editOverlay);
        progress = findViewById(R.id.progress);
        btnCancel = findViewById(R.id.btnCancel);
        tvTitle = findViewById(R.id.tvTitle);
        btnRotate = findViewById(R.id.btnRotate);
        btnRetake = findViewById(R.id.btnRetake);
        btnNext = findViewById(R.id.btnNext);
        btnPrev = findViewById(R.id.btnPrev);
        btnDone = findViewById(R.id.btnDone);
        cropBar = findViewById(R.id.cropBar);
        filterBar = findViewById(R.id.filterBar);
        filterRow = findViewById(R.id.filterRow);

        original = ImageUtil.decodeFile(path, MAX_SIDE);
        if (original == null) {
            Toast.makeText(this, "图片读取失败", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        buildChips();

        quad = DocDetector.detect(original);
        if (quad == null) {
            quad = DocDetector.defaultQuad(original.getWidth(), original.getHeight(), 0.04f);
        }
        editImage.setImageBitmap(original);
        editOverlay.setFillCenter(false);
        editOverlay.setSourceSize(original.getWidth(), original.getHeight());
        editOverlay.setMode(CropOverlayView.MODE_EDIT);
        editOverlay.setQuad(quad);
        editOverlay.setOnQuadChangedListener(this);

        Ui.press(btnCancel);
        Ui.press(btnRetake);
        Ui.press(btnRotate);
        Ui.press(btnNext);
        Ui.press(btnPrev);
        Ui.press(btnDone);

        btnCancel.setOnClickListener(v -> goHome());
        btnRetake.setOnClickListener(v -> retake());
        btnRotate.setOnClickListener(v -> rotateSource());
        btnNext.setOnClickListener(v -> goFilterStage());
        btnPrev.setOnClickListener(v -> backToCropStage());
        btnDone.setOnClickListener(v -> finishAndSave());

        // 调试入口：autoSave=true 时自动进入滤镜阶段并在出图后自动完成
        if (getIntent().getBooleanExtra("autoSave", false)) {
            btnNext.post(this::goFilterStage);
        }
    }

    private void goHome() {
        Intent i = new Intent(this, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    /** P1-2 修复：MainActivity 拍照后已 finish()，重拍必须重新拉起相机并保留模式/滤镜/证件正反面。 */
    private void retake() {
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("mode", originMode != null ? originMode : "doc");
        if (originScanMode != null) i.putExtra("scanMode", originScanMode);
        if (originFilter != null) i.putExtra("filter", originFilter);
        if (originSide != null) i.putExtra("side", originSide);
        if (originFront != null) i.putExtra("front", originFront);
        startActivity(i);
        finish();
    }

    @Override
    public void onQuadChanged(PointF[] q) {
        quad = q;
    }

    // ---------------- 滤镜按钮 ----------------

    private void buildChips() {
        float d = getResources().getDisplayMetrics().density;
        for (Filters.Filter f : Filters.Filter.values()) {
            TextView tv = new TextView(this);
            tv.setText(f.label);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            tv.setTextColor(0xFFFFFFFF);
            tv.setGravity(Gravity.CENTER);
            tv.setBackgroundResource(R.drawable.bg_chip);
            int padH = (int) (16 * d), padV = (int) (8 * d);
            tv.setPadding(padH, padV, padH, padV);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = (int) (8 * d);
            tv.setLayoutParams(lp);
            final Filters.Filter filter = f;
            Ui.press(tv);
            tv.setOnClickListener(v -> selectFilter(filter));
            tv.setTag(f);
            chipViews.add(tv);
            filterRow.addView(tv);
        }
        refreshChips();
    }

    private void refreshChips() {
        for (TextView tv : chipViews) {
            tv.setSelected(tv.getTag() == currentFilter);
        }
    }

    private void selectFilter(Filters.Filter f) {
        currentFilter = f;
        refreshChips();
        if (warped == null) return;
        runFilter();
    }

    // ---------------- 阶段切换 ----------------

    private void rotateSource() {
        if (busy || stage != 0) return;
        int oldH = original.getHeight();
        PointF[] rotated = ImageUtil.rotateQuad90(quad, oldH);
        Bitmap newBmp = ImageUtil.rotate90(original);
        original.recycle();
        original = newBmp;
        quad = DocDetector.order(rotated);
        editImage.setImageBitmap(original);
        editOverlay.setSourceSize(original.getWidth(), original.getHeight());
        editOverlay.setQuad(quad);
    }

    private void goFilterStage() {
        if (busy || original == null) return;
        stage = 1;
        editOverlay.setVisibility(View.GONE);
        cropBar.setVisibility(View.GONE);
        filterBar.setVisibility(View.VISIBLE);
        Ui.fadeText(tvTitle, "美化");
        btnRotate.setVisibility(View.INVISIBLE);
        final Bitmap src = original;
        final PointF[] q = quad;
        setBusy(true);
        generation++;
        final int gen = generation;
        executor.execute(() -> {
            if (gen != generation) return;
            Mat w;
            try {
                w = Filters.warp(src, q);
            } catch (Throwable t) {
                Log.e(TAG, "warp failed", t);
                main.post(() -> {
                    setBusy(false);
                    Toast.makeText(EditActivity.this, "裁切失败", Toast.LENGTH_SHORT).show();
                });
                return;
            }
            main.post(() -> {
                if (gen != generation || isDestroyed()) {
                    w.release();
                    return;
                }
                releaseWarped();
                warped = w;
                currentFilter = initialFilter;
                refreshChips();
                runFilter();
            });
        });
    }

    private void backToCropStage() {
        if (busy || stage != 1) return;
        generation++;
        stage = 0;
        editOverlay.setVisibility(View.VISIBLE);
        cropBar.setVisibility(View.VISIBLE);
        filterBar.setVisibility(View.GONE);
        Ui.fadeText(tvTitle, "裁切");
        btnRotate.setVisibility(View.VISIBLE);
        editImage.setImageBitmap(original);
        editOverlay.setQuad(quad);
        releaseWarped();
        if (resultBitmap != null) {
            resultBitmap = null;
        }
    }

    private void runFilter() {
        if (warped == null) return;
        setBusy(true);
        generation++;
        final int gen = generation;
        final Filters.Filter f = currentFilter;
        final Mat src = warped;
        executor.execute(() -> {
            if (gen != generation) return;
            Bitmap out;
            try {
                out = Filters.render(src, f);
            } catch (Throwable t) {
                Log.e(TAG, "render failed", t);
                main.post(() -> setBusy(false));
                return;
            }
            main.post(() -> {
                if (gen != generation || isDestroyed()) {
                    out.recycle();
                    return;
                }
                resultBitmap = out;
                editImage.setImageBitmap(out);
                setBusy(false);
                // 调试入口：adb 传 autoSave=true 时，滤镜出图后自动走「完成」保存（验收导出链路用）
                if (getIntent().getBooleanExtra("autoSave", false) && !saving) finishAndSave();
            });
        });
    }

    private void finishAndSave() {
        if (busy || saving) return;
        if (resultBitmap == null) {
            Toast.makeText(this, "还在处理中，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        saving = true;
        setBusy(true);
        final Bitmap out = resultBitmap;
        final String route = next;
        executor.execute(() -> {
            try {
                if ("id_front".equals(route) || "id_back".equals(route)) {
                    File dir = new File(getCacheDir(), "id");
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, ("id_front".equals(route) ? "front_" : "back_")
                            + System.currentTimeMillis() + ".jpg");
                    ImageUtil.saveJpeg(out, f, 95);
                    final String savedPath = f.getAbsolutePath();
                    main.post(() -> {
                        saving = false;
                        setBusy(false);
                        if (isFinishing() || isDestroyed()) return;
                        if ("id_front".equals(route)) {
                            Intent i = new Intent(EditActivity.this, MainActivity.class);
                            i.putExtra("mode", "id");
                            i.putExtra("side", "back");
                            i.putExtra("front", savedPath);
                            startActivity(i);
                        } else {
                            Intent i = new Intent(EditActivity.this, IdResultActivity.class);
                            i.putExtra("front", idFrontPath);
                            i.putExtra("back", savedPath);
                            startActivity(i);
                        }
                        finish();
                    });
                    return;
                }
                // v3.3：落盘前默认按文字方向自动摆正一次；个别不准可在结果页/大图页手动旋转
                Bitmap fixed = PageOrientation.autoFix(out);
                if (fixed != out) out.recycle();
                DocStore.Doc doc = DocStore.current(getApplicationContext());
                File page = DocStore.addPage(getApplicationContext(), doc, fixed);
                main.post(() -> {
                    saving = false;
                    setBusy(false);
                    if (isFinishing() || isDestroyed()) return;
                    if ("result".equals(route)) {
                        Intent i = new Intent(EditActivity.this, ResultActivity.class);
                        i.putExtra("path", page.getAbsolutePath());
                        startActivity(i);
                    } else {
                        Intent i = new Intent(EditActivity.this, DocDetailActivity.class);
                        i.putExtra("docId", doc.id);
                        startActivity(i);
                    }
                    finish();
                });
            } catch (Throwable t) {
                Log.e(TAG, "save failed", t);
                main.post(() -> {
                    saving = false;
                    setBusy(false);
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(EditActivity.this, "保存失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void setBusy(boolean b) {
        busy = b;
        if (b) Ui.appear(progress); else Ui.disappear(progress);
        btnNext.setEnabled(!b);
        btnDone.setEnabled(!b);
        btnPrev.setEnabled(!b && !saving);
        btnCancel.setEnabled(!b);
        btnRetake.setEnabled(!b);
        btnRotate.setEnabled(!b);
        btnNext.setAlpha(b ? 0.5f : 1f);
        btnDone.setAlpha(b ? 0.5f : 1f);
    }

    private void releaseWarped() {
        if (warped != null) {
            warped.release();
            warped = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        generation++;
        if (executor != null) executor.shutdownNow();
        // 不在 onDestroy 释放 warped：后台线程可能仍在调用 OpenCV，等进程回收更安全
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (stage == 1 && !busy) {
            backToCropStage();
            return;
        }
        super.onBackPressed();
    }
}
