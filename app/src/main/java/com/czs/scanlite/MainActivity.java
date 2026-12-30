package com.czs.scanlite;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.PointF;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 相机页：实时四角识别 + 拍照。
 * 支持三种用途（intent extra "mode"）：
 *   doc  扫描文件：单页（拍完进裁切/滤镜→结果页） / 多页（连拍自动裁切入页）
 *   ocr  提取文字：拍完直接 OCR
 *   id   扫描证件：先正面后反面，最后正反面排版
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "ScanLite";

    private PreviewView previewView;
    private CropOverlayView overlay;
    private ImageView btnBack, flashBtn;
    private TextView pagesBtn, galleryBtn, segSingle, segMulti, autoLabel, hintText;
    private LinearLayout segWrap, autoBtn;
    private View autoDot, flashView;
    private ImageButton shutterBtn;

    private ImageCapture imageCapture;
    private ImageAnalysis imageAnalysis;
    private ProcessCameraProvider cameraProvider;

    private ExecutorService analysisExecutor;
    private ExecutorService singleExecutor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile long lastDetect = 0;
    private boolean torchOn = false;
    private boolean capturing = false;

    // 模式参数
    private String mode = "doc";          // doc / ocr / id
    private String scanMode = "single";   // single / multi（仅 doc）
    private String defaultFilter;         // 可选：默认滤镜名（如 DEHAND）
    private String side = "front";        // 仅 id：front / back
    private String frontPath;             // 仅 id：正面已处理图片路径

    // 自动拍
    private boolean autoCapture = false;
    private PointF[] prevQuad;
    private int stableFrames = 0;
    private long lastAutoShot = 0;
    private long lastHintAt = 0;

    // 预览框时序平滑（v2.9）：候选切换要连续命中、短暂丢失保持、角点 EMA 跟随，
    // 解决“已有四边形还在乱跳 / 偶发丢帧闪没”的问题。
    private PointF[] trackQuad;       // 当前显示的平滑框（预览坐标）
    private PointF[] pendingQuad;     // 待确认的新候选
    private int pendingCount = 0;
    private long lostSince = 0;       // 首次丢失时刻（0 = 未丢失）
    private static final long HOLD_MS = 420;      // 丢失后保持原框多久再清除
    private static final int SWITCH_FRAMES = 3;   // 切换到新目标需要的连续帧
    private static final float SAME_QUAD_FRAC = 0.12f; // 视为同一目标的角点平均位移阈值

    private ActivityResultLauncher<String> permLauncher;
    private ActivityResultLauncher<PickVisualMediaRequest> pickLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        Intent it = getIntent();
        if (it.getStringExtra("mode") != null) mode = it.getStringExtra("mode");
        if (it.getStringExtra("scanMode") != null) scanMode = it.getStringExtra("scanMode");
        defaultFilter = it.getStringExtra("filter");
        if (it.getStringExtra("side") != null) side = it.getStringExtra("side");
        frontPath = it.getStringExtra("front");

        previewView = findViewById(R.id.preview);
        overlay = findViewById(R.id.overlay);
        btnBack = findViewById(R.id.btnBack);
        flashBtn = findViewById(R.id.flashBtn);
        pagesBtn = findViewById(R.id.pagesBtn);
        shutterBtn = findViewById(R.id.shutterBtn);
        galleryBtn = findViewById(R.id.galleryBtn);
        segWrap = findViewById(R.id.segWrap);
        segSingle = findViewById(R.id.segSingle);
        segMulti = findViewById(R.id.segMulti);
        autoBtn = findViewById(R.id.autoBtn);
        autoDot = findViewById(R.id.autoDot);
        autoLabel = findViewById(R.id.autoLabel);
        hintText = findViewById(R.id.hintText);
        flashView = findViewById(R.id.flashView);

        overlay.setFillCenter(true);
        overlay.setMode(CropOverlayView.MODE_PREVIEW);
        Ui.tint(btnBack, Ui.color("#FFFFFF"));
        Ui.tint(flashBtn, Ui.color("#FFFFFF"));

        analysisExecutor = Executors.newSingleThreadExecutor();
        singleExecutor = Executors.newSingleThreadExecutor();

        permLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (Boolean.TRUE.equals(granted)) {
                startCamera();
            } else {
                Toast.makeText(this, "需要相机权限才能扫描", Toast.LENGTH_LONG).show();
            }
        });

        pickLauncher = registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
            if (uri != null) importFromGallery(uri);
        });

        Ui.press(btnBack);
        Ui.press(flashBtn);
        Ui.press(galleryBtn);
        Ui.press(pagesBtn);
        Ui.press(segSingle);
        Ui.press(segMulti);
        Ui.press(autoBtn);
        Ui.bounce(shutterBtn);

        btnBack.setOnClickListener(v -> goHome());
        shutterBtn.setOnClickListener(v -> takePhoto());
        flashBtn.setOnClickListener(v -> toggleTorch());
        galleryBtn.setOnClickListener(v ->
                pickLauncher.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));
        pagesBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, DocDetailActivity.class);
            i.putExtra("docId", DocStore.current(getApplicationContext()).id);
            startActivity(i);
        });

        segSingle.setOnClickListener(v -> setScanMode("single"));
        segMulti.setOnClickListener(v -> setScanMode("multi"));
        autoBtn.setOnClickListener(v -> toggleAuto());

        applyModeUi();

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            permLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    // ---------------- 模式 UI ----------------

    private void goHome() {
        Intent i = new Intent(this, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    /** 相机提示淡变切换并做 320ms 去抖，避免逐帧抖动。 */
    private void setHint(String text) {
        long now = SystemClock.uptimeMillis();
        String cur = hintText.getText() == null ? "" : hintText.getText().toString();
        if (cur.equals(text)) return;
        if (lastHintAt != 0 && now - lastHintAt < 320) return;
        lastHintAt = now;
        Ui.fadeText(hintText, text);
    }

    private void applyModeUi() {
        if ("ocr".equals(mode)) {
            segWrap.setVisibility(View.GONE);
            autoBtn.setVisibility(View.GONE);
            setHint("对准要识别的文字，拍下后自动识别");
        } else if ("id".equals(mode)) {
            segWrap.setVisibility(View.GONE);
            autoBtn.setVisibility(View.GONE);
            setHint("front".equals(side)
                    ? "把证件正面放入框内，拍下或从相册选"
                    : "再拍证件反面（有国徽/有效期限的一面）");
        } else {
            segWrap.setVisibility(View.VISIBLE);
            autoBtn.setVisibility(View.VISIBLE);
            boolean multi = "multi".equals(scanMode);
            segSingle.setBackgroundResource(multi ? 0 : R.drawable.bg_segment_active);
            segSingle.setTextColor(multi ? 0xE6FFFFFF : Ui.color("#24211E"));
            segMulti.setBackgroundResource(multi ? R.drawable.bg_segment_active : 0);
            segMulti.setTextColor(multi ? Ui.color("#24211E") : 0xE6FFFFFF);
            setHint(multi
                    ? "多页连拍：连续拍摄自动入页，点「页面」导出"
                    : "对准文档，边框贴合后拍下");
        }
        updatePagesBtn();
        updateAutoBtn();
    }

    private void updatePagesBtn() {
        int n = SessionStore.pages(this).size();
        boolean multi = "doc".equals(mode) && "multi".equals(scanMode);
        if (n > 0 || multi) {
            Ui.appear(pagesBtn);
            pagesBtn.setText("页面 " + n);
        } else {
            Ui.disappear(pagesBtn);
        }
    }

    private void updateAutoBtn() {
        autoBtn.setBackgroundResource(autoCapture ? R.drawable.bg_btn_primary : R.drawable.bg_pill_dark);
        autoDot.setBackgroundResource(autoCapture ? R.drawable.bg_dot_white : R.drawable.bg_status_dot_off);
        autoLabel.setText(autoCapture ? "自动拍：开" : "自动拍：关");
        autoLabel.setTextColor(autoCapture ? 0xFFFFFFFF : 0xE6FFFFFF);
    }

    private void setScanMode(String target) {
        if (!"doc".equals(mode) || capturing || target.equals(scanMode)) return;
        scanMode = target;
        resetTracker();
        applyModeUi();
    }

    private void toggleAuto() {
        autoCapture = !autoCapture;
        resetTracker();
        updateAutoBtn();
        setHint(autoCapture ? "已开自动拍：边框稳定后自动按下快门" :
                ("multi".equals(scanMode) ? "多页连拍：连续拍摄自动入页" : "对准文档，边框贴合后拍下"));
    }

    private void playShutterFlash() {
        if (flashView == null) return;
        flashView.animate().cancel();
        flashView.setVisibility(View.VISIBLE);
        flashView.setAlpha(0.42f);
        flashView.animate().alpha(0f).setDuration(200)
                .withEndAction(() -> flashView.setVisibility(View.GONE)).start();
    }

    private Filters.Filter defaultFilterObj() {
        if (defaultFilter != null) {
            try {
                return Filters.Filter.valueOf(defaultFilter);
            } catch (Throwable ignored) { }
        }
        return Filters.Filter.SMART;
    }

    @Override
    protected void onResume() {
        super.onResume();
        capturing = false;
        resetTracker();
        shutterBtn.setEnabled(true);
        updatePagesBtn();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (analysisExecutor != null) analysisExecutor.shutdownNow();
        if (singleExecutor != null) singleExecutor.shutdownNow();
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                imageCapture = new ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .build();

                imageAnalysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                imageAnalysis.setAnalyzer(analysisExecutor, this::analyzeFrame);

                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA,
                        preview, imageCapture, imageAnalysis);
            } catch (Exception e) {
                Log.e(TAG, "startCamera failed", e);
                Toast.makeText(this, "相机启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    /** 用 Y 平面（本身就是灰度）做实时边缘检测，不依赖 RGB 转换。 */
    private void analyzeFrame(ImageProxy image) {
        try {
            long now = SystemClock.uptimeMillis();
            if (now - lastDetect < 160) return;
            lastDetect = now;

            ImageProxy.PlaneProxy yp = image.getPlanes()[0];
            int w = image.getWidth(), h = image.getHeight();
            int rowStride = yp.getRowStride();
            int pixStride = yp.getPixelStride();
            if (pixStride != 1) return;
            ByteBuffer buf = yp.getBuffer();
            byte[] data = new byte[w * h];
            buf.rewind();
            for (int r = 0; r < h; r++) {
                buf.position(r * rowStride);
                buf.get(data, r * w, w);
            }

            Mat y = new Mat(h, w, CvType.CV_8UC1);
            y.put(0, 0, data);
            int sw = 448;
            int sh = Math.max(1, (int) Math.round(h * (sw / (double) w)));
            Mat small = new Mat();
            Imgproc.resize(y, small, new Size(sw, sh), 0, 0, Imgproc.INTER_AREA);
            y.release();

            int rot = image.getImageInfo().getRotationDegrees();
            Mat rotated = new Mat();
            if (rot == 90) Core.rotate(small, rotated, Core.ROTATE_90_CLOCKWISE);
            else if (rot == 180) Core.rotate(small, rotated, Core.ROTATE_180);
            else if (rot == 270) Core.rotate(small, rotated, Core.ROTATE_90_COUNTERCLOCKWISE);
            else small.copyTo(rotated);
            small.release();

            final int outW = rotated.cols(), outH = rotated.rows();
            // v4.4：CV 只给出整幅贴边大框时（浅色桌面上的白纸），用 FairScan 掩膜复核一次
            final PointF[] q = DocDetector.previewRefine(rotated, DocDetector.detectGray(rotated));
            rotated.release();

            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                overlay.setSourceSize(outW, outH);
                // 时序平滑：先把本帧检测结果并入轨迹，再按轨迹画框
                PointF[] shown = updateTracker(q, outW, outH);
                if (shown != null) {
                    overlay.setQuad(shown);
                    if ("doc".equals(mode)) setHint(autoCapture
                            ? "已找到纸张，稳定后自动拍" : "已找到纸张，边框贴合后可拍");
                } else {
                    overlay.clearQuad();
                    if ("doc".equals(mode)) setHint("未找到纸张：请让纸面正对镜头或改善光线");
                }
                overlay.setLocked(shown != null && "doc".equals(mode));
                maybeAutoCapture(q, outW, outH);
            });
        } catch (Throwable t) {
            Log.e(TAG, "analyzeFrame error", t);
        } finally {
            image.close();
        }
    }

    private void resetTracker() {
        trackQuad = null;
        pendingQuad = null;
        pendingCount = 0;
        lostSince = 0;
        stableFrames = 0;
        prevQuad = null;
    }

    private static PointF[] cloneQuad(PointF[] q) {
        if (q == null || q.length != 4) return null;
        PointF[] c = new PointF[4];
        for (int i = 0; i < 4; i++) c[i] = new PointF(q[i].x, q[i].y);
        return c;
    }

    private static float meanCornerDist(PointF[] a, PointF[] b) {
        if (a == null || b == null || a.length != 4 || b.length != 4) return Float.MAX_VALUE;
        float s = 0;
        for (int i = 0; i < 4; i++) s += (float) Math.hypot(a[i].x - b[i].x, a[i].y - b[i].y);
        return s / 4f;
    }

    /** 角点指数滑动平均：让识别框平滑跟随，而不是每帧硬跳。 */
    private static void blendInto(PointF[] dst, PointF[] src, float alpha) {
        for (int i = 0; i < 4; i++) {
            dst[i].x += (src[i].x - dst[i].x) * alpha;
            dst[i].y += (src[i].y - dst[i].y) * alpha;
        }
    }

    /**
     * 预览框轨迹更新（主线程）。
     *  - 同一目标：角点 EMA 平滑跟随（alpha 0.38）。
     *  - 新目标：必须连续 SWITCH_FRAMES 帧都在附近才切换，避免杂物瞬时误检抢框。
     *  - 丢帧：保持原框 HOLD_MS 再清除，避免“有没有”频繁闪烁。
     */
    private PointF[] updateTracker(PointF[] q, int outW, int outH) {
        long now = SystemClock.uptimeMillis();
        float size = Math.max(outW, outH);
        if (q != null && q.length == 4) {
            if (trackQuad == null) {
                trackQuad = cloneQuad(q);
                pendingQuad = null;
                pendingCount = 0;
            } else {
                float d = meanCornerDist(trackQuad, q);
                if (d <= size * SAME_QUAD_FRAC) {
                    blendInto(trackQuad, q, 0.38f);
                    pendingQuad = null;
                    pendingCount = 0;
                } else {
                    if (pendingQuad != null && meanCornerDist(pendingQuad, q) <= size * SAME_QUAD_FRAC) {
                        pendingCount++;
                        blendInto(pendingQuad, q, 0.5f);
                    } else {
                        pendingQuad = cloneQuad(q);
                        pendingCount = 1;
                    }
                    if (pendingCount >= SWITCH_FRAMES) {
                        trackQuad = cloneQuad(pendingQuad);
                        pendingQuad = null;
                        pendingCount = 0;
                    }
                }
            }
            lostSince = 0;
        } else if (trackQuad != null) {
            if (lostSince == 0) lostSince = now;
            if (now - lostSince > HOLD_MS) {
                trackQuad = null;
                pendingQuad = null;
                pendingCount = 0;
                lostSince = 0;
            }
        }
        return trackQuad;
    }

    /** 边框连续几帧稳定 → 自动触发拍照（仅 doc 模式且开着自动拍）。 */
    private void maybeAutoCapture(PointF[] q, int outW, int outH) {
        if (!autoCapture || capturing || !"doc".equals(mode) || q == null || prevQuad == null) {
            if (q == null) {
                stableFrames = 0;
                prevQuad = null;
            } else {
                prevQuad = q;
            }
            return;
        }
        if (sameQuad(prevQuad, q, Math.max(outW, outH))) stableFrames++;
        else stableFrames = 0;
        prevQuad = q;
        if (stableFrames >= 3 && SystemClock.uptimeMillis() - lastAutoShot > 1300) {
            stableFrames = 0;
            lastAutoShot = SystemClock.uptimeMillis();
            takePhoto();
        }
    }

    private boolean sameQuad(PointF[] a, PointF[] b, int size) {
        if (a == null || b == null || a.length != 4 || b.length != 4) return false;
        float sum = 0;
        for (int i = 0; i < 4; i++) {
            sum += (float) (Math.abs(a[i].x - b[i].x) + Math.abs(a[i].y - b[i].y));
        }
        return sum / 4f < Math.max(4f, size * 0.03f);
    }

    private void takePhoto() {
        if (capturing || imageCapture == null) return;
        capturing = true;
        shutterBtn.setEnabled(false);
        playShutterFlash();

        File dir = new File(getCacheDir(), "raw");
        if (!dir.exists()) dir.mkdirs();
        File outFile = new File(dir, "raw_" + System.currentTimeMillis() + ".jpg");

        ImageCapture.OutputFileOptions opts =
                new ImageCapture.OutputFileOptions.Builder(outFile).build();
        imageCapture.takePicture(opts, ContextCompat.getMainExecutor(this),
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(ImageCapture.OutputFileResults outputFileResults) {
                        capturing = false;
                        shutterBtn.setEnabled(true);
                        routeCapture(outFile.getAbsolutePath());
                    }

                    @Override
                    public void onError(ImageCaptureException exception) {
                        capturing = false;
                        shutterBtn.setEnabled(true);
                        Toast.makeText(MainActivity.this, "拍照失败：" + exception.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
    }

    /** 拍照/选图后的统一分流。 */
    private void routeCapture(String path) {
        if ("ocr".equals(mode)) {
            Intent i = new Intent(this, OcrActivity.class);
            i.putExtra("path", path);
            startActivity(i);
            finish();
            return;
        }
        if ("id".equals(mode)) {
            Intent i = new Intent(this, EditActivity.class);
            i.putExtra("path", path);
            i.putExtra("next", "front".equals(side) ? "id_front" : "id_back");
            if (frontPath != null) i.putExtra("idFront", frontPath);
            if (defaultFilter != null) i.putExtra("filter", defaultFilter);
            startActivity(i);
            finish();
            return;
        }
        if ("multi".equals(scanMode)) {
            capturing = true;
            shutterBtn.setEnabled(false);
            processForMulti(path);
            return;
        }
        Intent i = new Intent(this, EditActivity.class);
        i.putExtra("path", path);
        i.putExtra("next", "result");
        if (defaultFilter != null) i.putExtra("filter", defaultFilter);
        startActivity(i);
        finish();
    }

    /** 多页模式：后台自动找边→裁切→滤镜→入页，不打断连拍。 */
    private void processForMulti(String path) {
        singleExecutor.execute(() -> {
            try {
                Bitmap bmp = ImageUtil.decodeFile(path, 2600);
                if (bmp == null) throw new IllegalStateException("图片读取失败");
                PointF[] q = DocDetector.detect(bmp);
                if (q == null) q = DocDetector.defaultQuad(bmp.getWidth(), bmp.getHeight(), 0.03f);
                Mat w = Filters.warp(bmp, q);
                Bitmap out = Filters.render(w, defaultFilterObj());
                w.release();
                // v3.3：连拍保存同样先按文字方向默认摆正一次
                Bitmap fixed = PageOrientation.autoFix(out);
                if (fixed != out) { out.recycle(); out = fixed; }
                SessionStore.addPage(getApplicationContext(), out);
                out.recycle();
                bmp.recycle();
                final int n = SessionStore.pages(getApplicationContext()).size();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    capturing = false;
                    shutterBtn.setEnabled(true);
                    updatePagesBtn();
                    Ui.pulse(pagesBtn);
                    Toast.makeText(this, "已加入第 " + n + " 页", Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable t) {
                Log.e(TAG, "multi process failed", t);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    capturing = false;
                    shutterBtn.setEnabled(true);
                    Toast.makeText(this, "处理失败，可重拍", Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    @SuppressLint("RestrictedApi")
    private void toggleTorch() {
        if (imageCapture == null) return;
        Camera cam = imageCapture.getCamera();
        if (cam == null) return;
        if (!cam.getCameraInfo().hasFlashUnit()) {
            Toast.makeText(this, "此设备没有闪光灯", Toast.LENGTH_SHORT).show();
            return;
        }
        torchOn = !torchOn;
        cam.getCameraControl().enableTorch(torchOn);
        Ui.tint(flashBtn, Ui.color(torchOn ? "#C96A4B" : "#FFFFFF"));
    }

    private void importFromGallery(Uri uri) {
        singleExecutor.execute(() -> {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(getContentResolver(), uri);
                Bitmap bmp = ImageDecoder.decodeBitmap(src, (decoder, info, s) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int longSide = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    int sample = 1;
                    while (longSide / sample > 5200) sample *= 2;
                    decoder.setTargetSampleSize(sample);
                });
                if (bmp == null) throw new IllegalStateException("decode null");
                int longSide = Math.max(bmp.getWidth(), bmp.getHeight());
                if (longSide > 2600) {
                    float sc = 2600f / longSide;
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                            Math.round(bmp.getWidth() * sc), Math.round(bmp.getHeight() * sc), true);
                    bmp.recycle();
                    bmp = scaled;
                }
                String path = ImageUtil.saveCacheJpeg(getApplicationContext(), bmp);
                bmp.recycle();
                final String p = path;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    routeCapture(p);
                });
            } catch (Throwable t) {
                Log.e(TAG, "import gallery failed", t);
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "读取图片失败", Toast.LENGTH_SHORT).show());
            }
        });
    }
}
