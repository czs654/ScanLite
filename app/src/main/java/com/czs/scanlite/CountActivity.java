package com.czs.scanlite;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 扫描计数：数签子 / 数钢管 / 数人，自动识别 + 手动点选修正。 */
public class CountActivity extends AppCompatActivity implements CountOverlayView.Listener {

    private ImageView imageView;
    private CountOverlayView overlay;
    private LinearLayout pickPanel, tabsRow;
    private ProgressBar progress;
    private TextView tvCount, btnSave;
    private SeekBar sensitivity;

    private Counter.Mode mode = Counter.Mode.STICKS;
    private Bitmap bitmap;
    private final List<TextView> tabViews = new ArrayList<>();
    private final Deque<List<CountOverlayView.Marker>> undoStack = new ArrayDeque<>();

    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());
    private File captureFile;

    private ActivityResultLauncher<Uri> takePicture;
    private ActivityResultLauncher<PickVisualMediaRequest> pickImage;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_count);

        imageView = findViewById(R.id.countImage);
        overlay = findViewById(R.id.countOverlay);
        pickPanel = findViewById(R.id.pickPanel);
        tabsRow = findViewById(R.id.countTabs);
        progress = findViewById(R.id.countProgress);
        tvCount = findViewById(R.id.tvCount);
        btnSave = findViewById(R.id.btnSave);
        sensitivity = findViewById(R.id.sensitivity);

        executor = Executors.newSingleThreadExecutor();
        overlay.setListener(this);

        takePicture = registerForActivityResult(new ActivityResultContracts.TakePicture(), ok -> {
            if (ok && captureFile != null && captureFile.exists()) loadFromFile(captureFile);
        });
        pickImage = registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
            if (uri != null) loadFromUri(uri);
        });

        buildTabs();

        // 调试入口（仅 adb 可传，正式入口不暴露）：直接带图打开，便于离线验证计数算法
        final String testPath = getIntent().getStringExtra("testPath");
        if (testPath != null && new File(testPath).exists()) {
            String cm = getIntent().getStringExtra("countMode");
            if (cm != null) {
                try {
                    mode = Counter.Mode.valueOf(cm);
                    refreshTabs();
                } catch (Throwable ignored) { }
            }
            executor.execute(() -> {
                Bitmap b = ImageUtil.decodeFile(testPath, 2000);
                if (getIntent().getBooleanExtra("sweep", false) && b != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int s = 0; s <= 100; s += 10) {
                        sb.append("s=").append(s).append(':')
                                .append(Counter.count(b, mode, s).size()).append(' ');
                    }
                    android.util.Log.i("ScanLite", "SWEEP " + sb);
                }
                main.post(() -> setBitmap(b));
            });
        }

        Ui.press(findViewById(R.id.btnBack));
        Ui.tint(findViewById(R.id.btnBack), Ui.color("#24211E"));
        Ui.press(findViewById(R.id.btnSave));
        Ui.press(findViewById(R.id.btnPickCamera));
        Ui.press(findViewById(R.id.btnPickGallery));
        Ui.press(findViewById(R.id.btnRecount));
        Ui.press(findViewById(R.id.btnUndo));
        Ui.press(findViewById(R.id.btnChange));

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnPickCamera).setOnClickListener(v -> launchCamera());
        findViewById(R.id.btnPickGallery).setOnClickListener(v ->
                pickImage.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build()));
        findViewById(R.id.btnRecount).setOnClickListener(v -> {
            if (bitmap != null) autoCount();
        });
        findViewById(R.id.btnUndo).setOnClickListener(v -> undo());
        findViewById(R.id.btnChange).setOnClickListener(v -> resetPick());
        btnSave.setOnClickListener(v -> saveResult());

        sensitivity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) { }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                if (bitmap != null) autoCount();
            }
        });

        tvCount.setText("数量：—");
    }

    private void buildTabs() {
        float d = getResources().getDisplayMetrics().density;
        for (Counter.Mode m : Counter.Mode.values()) {
            TextView tv = new TextView(this);
            tv.setText(m.label);
            tv.setTextSize(14);
            tv.setTextColor(getResources().getColorStateList(R.color.tab_text, null));
            tv.setGravity(Gravity.CENTER);
            tv.setBackgroundResource(R.drawable.bg_chip_light);
            Ui.press(tv);
            int ph = (int) (18 * d), pv = (int) (8 * d);
            tv.setPadding(ph, pv, ph, pv);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = (int) (8 * d);
            tv.setLayoutParams(lp);
            tv.setTag(m);
            tv.setOnClickListener(v -> {
                mode = m;
                refreshTabs();
                if (bitmap != null) autoCount();
                else Toast.makeText(this, m.tip, Toast.LENGTH_SHORT).show();
            });
            tabViews.add(tv);
            tabsRow.addView(tv);
        }
        refreshTabs();
    }

    private void refreshTabs() {
        for (TextView tv : tabViews) tv.setSelected(tv.getTag() == mode);
    }

    private void launchCamera() {
        try {
            File dir = new File(getCacheDir(), "capture");
            if (!dir.exists()) dir.mkdirs();
            captureFile = new File(dir, "count_" + System.currentTimeMillis() + ".jpg");
            if (!captureFile.exists()) //noinspection ResultOfMethodCallIgnored
                captureFile.createNewFile();
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", captureFile);
            takePicture.launch(uri);
        } catch (Throwable t) {
            Toast.makeText(this, "无法启动相机：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void loadFromFile(File f) {
        executor.execute(() -> {
            Bitmap b = ImageUtil.decodeFile(f.getAbsolutePath(), 2000);
            main.post(() -> setBitmap(b));
        });
    }

    private void loadFromUri(Uri uri) {
        executor.execute(() -> {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(getContentResolver(), uri);
                Bitmap b = ImageDecoder.decodeBitmap(src, (decoder, info, s) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int longSide = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    int sample = 1;
                    while (longSide / sample > 4200) sample *= 2;
                    decoder.setTargetSampleSize(sample);
                });
                if (b != null) {
                    int ls = Math.max(b.getWidth(), b.getHeight());
                    if (ls > 2000) {
                        float sc = 2000f / ls;
                        Bitmap scaled = Bitmap.createScaledBitmap(b,
                                Math.round(b.getWidth() * sc), Math.round(b.getHeight() * sc), true);
                        b.recycle();
                        b = scaled;
                    }
                }
                final Bitmap out = b;
                main.post(() -> setBitmap(out));
            } catch (Throwable t) {
                main.post(() -> Toast.makeText(this, "图片读取失败", Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void setBitmap(Bitmap b) {
        if (b == null) {
            Toast.makeText(this, "图片读取失败", Toast.LENGTH_SHORT).show();
            return;
        }
        if (bitmap != null && bitmap != b) bitmap.recycle();
        bitmap = b;
        pickPanel.setVisibility(View.GONE);
        imageView.setImageBitmap(b);
        overlay.setImageSize(b.getWidth(), b.getHeight());
        overlay.clear();
        undoStack.clear();
        autoCount();
    }

    private void resetPick() {
        if (bitmap != null) {
            bitmap.recycle();
            bitmap = null;
        }
        imageView.setImageBitmap(null);
        overlay.setImageSize(0, 0);
        overlay.clear();
        tvCount.setText("数量：—");
        pickPanel.setVisibility(View.VISIBLE);
        undoStack.clear();
    }

    private void pushUndo() {
        List<CountOverlayView.Marker> snap = new ArrayList<>();
        for (CountOverlayView.Marker m : overlay.getMarkers()) snap.add(new CountOverlayView.Marker(m.p.x, m.p.y, m.manual));
        undoStack.push(snap);
        if (undoStack.size() > 30) undoStack.removeLast();
    }

    private void undo() {
        if (undoStack.isEmpty()) {
            Toast.makeText(this, "没有可撤销的操作", Toast.LENGTH_SHORT).show();
            return;
        }
        overlay.setMarkers(undoStack.pop());
        updateCount();
    }

    private void autoCount() {
        final Bitmap b = bitmap;
        if (b == null) return;
        Ui.appear(progress);
        final Counter.Mode m = mode;
        final int sens = sensitivity.getProgress();
        executor.execute(() -> {
            List<PointF> pts;
            try {
                pts = Counter.count(b, m, sens);
            } catch (Throwable t) {
                pts = new ArrayList<>();
            }
            final List<PointF> result = pts;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Ui.disappear(progress);
                pushUndo();
                List<CountOverlayView.Marker> markers = new ArrayList<>();
                for (PointF p : result) markers.add(new CountOverlayView.Marker(p.x, p.y, false));
                overlay.setMarkers(markers);
                updateCount();
                if (result.isEmpty()) {
                    Toast.makeText(this, "没有自动识别到，可在画面上点按手动添加", Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    @Override
    public void onBeforeChange() {
        pushUndo();
    }

    @Override
    public void onMarkersChanged(List<CountOverlayView.Marker> markers) {
        updateCount();
    }

    private void updateCount() {
        String next = "数量：" + overlay.getMarkers().size();
        String cur = tvCount.getText() == null ? "" : tvCount.getText().toString();
        tvCount.setText(next);
        if (!cur.equals(next)) Ui.pulse(tvCount);
    }

    private void saveResult() {
        final Bitmap b = bitmap;
        if (b == null) {
            Toast.makeText(this, "先选择图片并识别", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<CountOverlayView.Marker> ms = new ArrayList<>();
        for (CountOverlayView.Marker m : overlay.getMarkers()) ms.add(new CountOverlayView.Marker(m.p.x, m.p.y, m.manual));
        if (ms.isEmpty()) {
            Toast.makeText(this, "当前数量为 0", Toast.LENGTH_SHORT).show();
            return;
        }
        Ui.appear(progress);
        executor.execute(() -> {
            try {
                Bitmap out = renderAnnotated(b, ms);
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                File dir = new File(getCacheDir(), "export");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, "Count_" + ts + ".jpg");
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    out.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                }
                out.recycle();
                String saved = ExportUtil.saveImageToPictures(getApplicationContext(), f, f.getName());
                final int count = ms.size();
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Ui.disappear(progress);
                    new AlertDialog.Builder(this)
                            .setTitle("计数完成：共 " + count + " 个")
                            .setMessage(saved != null ? "标注图已保存到 " + saved : "标注图已生成")
                            .setPositiveButton("分享", (d, w) -> ExportUtil.shareFile(this, f, "image/jpeg", "分享计数结果"))
                            .setNegativeButton("关闭", null)
                            .show();
                });
            } catch (Throwable t) {
                main.post(() -> {
                    Ui.disappear(progress);
                    Toast.makeText(this, "保存失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    /** 把标记和数字画到原图上。 */
    private Bitmap renderAnnotated(Bitmap src, List<CountOverlayView.Marker> markers) {
        Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(out);
        float r = Math.max(14f, Math.min(out.getWidth(), out.getHeight()) * 0.016f);
        Paint fillAuto = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillAuto.setColor(0xCC5B7A68);
        Paint fillManual = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillManual.setColor(0xCCC96A4B);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(2f, r * 0.14f));
        ring.setColor(Color.WHITE);
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(Color.WHITE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(r * 0.82f);
        text.setFakeBoldText(true);
        Paint.FontMetrics fm = text.getFontMetrics();
        float baseOffset = -(fm.ascent + fm.descent) / 2f;
        for (int i = 0; i < markers.size(); i++) {
            CountOverlayView.Marker m = markers.get(i);
            c.drawCircle(m.p.x, m.p.y, r, m.manual ? fillManual : fillAuto);
            c.drawCircle(m.p.x, m.p.y, r, ring);
            c.drawText(String.valueOf(i + 1), m.p.x, m.p.y + baseOffset, text);
        }
        return out;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) executor.shutdownNow();
    }
}
