package com.czs.scanlite;

import android.graphics.Bitmap;
import android.graphics.Rect;

import com.google.android.gms.tasks.Task;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * v3.3 默认文字方向自动摆正：用已有离线 ML Kit 中文 OCR 在 0° / 90° / 270° 中挑「文字正立」的朝向。
 * 只做一次默认旋转；个别仍不对的页面由 PageViewActivity / ResultActivity 手动 90° 修正。
 * 判据：横向宽行（行框宽高比大）的有效字数得分 + 0° 偏置 + 领先阈值，
 * 因此竖排正立合同、纯图页、低置信页都保持原样，不会乱转。需在后台线程调用。
 */
public class PageOrientation {

    private static final int OCR_CAP = 960;
    private static final double MIN_SCORE = 14.0;
    private static final double MARGIN = 1.35;
    private static final double ZERO_BIAS = 1.15;

    /** 返回顺时针应旋转的角度 0 / 90 / 270；0 表示保持原方向。 */
    public static int detectRotation(Bitmap page) {
        if (page == null || page.getWidth() < 64 || page.getHeight() < 64) return 0;
        Bitmap small = scaleTo(page, OCR_CAP);
        TextRecognizer rec = null;
        try {
            rec = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
            double s0 = score(rec, small);
            Bitmap r90 = ImageUtil.rotate90(small);
            double s90 = score(rec, r90);
            Bitmap r180 = ImageUtil.rotate90(r90);
            Bitmap r270 = ImageUtil.rotate90(r180);
            double s270 = score(rec, r270);
            r90.recycle();
            r180.recycle();
            r270.recycle();

            double b0 = s0 * ZERO_BIAS, b90 = s90, b270 = s270;
            double best = Math.max(b0, Math.max(b90, b270));
            double second = Math.min(b0, Math.min(b90, b270));
            double mid = b0 + b90 + b270 - best - second;
            if (best < MIN_SCORE || best < mid * MARGIN) return 0;
            if (best == b0) return 0;
            return best == b90 ? 90 : 270;
        } catch (Throwable ignored) {
            return 0;
        } finally {
            if (rec != null) {
                try { rec.close(); } catch (Throwable ignored) { }
            }
            if (small != page) small.recycle();
        }
    }

    /** 按判据默认摆正一次；不触发时返回原 Bitmap（不复制、不回收）。 */
    public static Bitmap autoFix(Bitmap page) {
        int deg = detectRotation(page);
        if (deg == 0) return page;
        Bitmap out = rotate(page, deg);
        return out != null ? out : page;
    }

    private static double score(TextRecognizer rec, Bitmap bmp) {
        if (bmp == null) return 0;
        InputImage image = InputImage.fromBitmap(bmp, 0);
        Task<Text> task = rec.process(image);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Text> res = new AtomicReference<>();
        task.addOnSuccessListener(t -> { res.set(t); latch.countDown(); })
                .addOnFailureListener(e -> latch.countDown());
        try {
            if (!latch.await(12, TimeUnit.SECONDS) || res.get() == null) return 0;
        } catch (InterruptedException e) {
            return 0;
        }
        double sum = 0;
        for (Text.TextBlock b : res.get().getTextBlocks()) {
            for (Text.Line ln : b.getLines()) {
                String raw = ln.getText();
                Rect bb = ln.getBoundingBox();
                if (raw == null || bb == null || bb.height() <= 0) continue;
                String t = raw.replaceAll("\\s+", "");
                if (t.length() < 2) continue;
                int valid = 0;
                for (int i = 0; i < t.length(); i++) {
                    if (Character.isLetterOrDigit(t.charAt(i))) valid++;
                }
                if (valid < 2) continue;
                double aspect = bb.width() / (double) bb.height();
                // 正立横排文字的行框明显宽于高；竖排正立 / 90° 侧倒时行框偏方或竖长
                double shape = Math.max(0.0, Math.min(1.0, (aspect - 1.3) / 3.0));
                sum += Math.min(valid, 20) * shape;
            }
        }
        return sum;
    }

    private static Bitmap scaleTo(Bitmap src, int cap) {
        int w = src.getWidth(), h = src.getHeight();
        int longSide = Math.max(w, h);
        if (longSide <= cap) return src;
        float s = cap / (float) longSide;
        return Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * s)),
                Math.max(1, Math.round(h * s)), true);
    }

    private static Bitmap rotate(Bitmap src, int deg) {
        if (deg == 0) return src;
        try {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postRotate(deg);
            return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
        } catch (Throwable t) {
            return null;
        }
    }
}
