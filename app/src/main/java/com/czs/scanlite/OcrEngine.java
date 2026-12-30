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

/** ML Kit 离线中文文字识别（中英混排）。 */
public class OcrEngine {

    /** 同步识别（需在后台线程调用）。 */
    public static String recognize(Bitmap bmp) throws Exception {
        TextRecognizer recognizer = TextRecognition.getClient(
                new ChineseTextRecognizerOptions.Builder().build());
        try {
            InputImage image = InputImage.fromBitmap(bmp, 0);
            Task<Text> task = recognizer.process(image);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> text = new AtomicReference<>("");
            AtomicReference<Exception> error = new AtomicReference<>(null);
            task.addOnSuccessListener(t -> {
                StringBuilder sb = new StringBuilder();
                for (Text.TextBlock block : t.getTextBlocks()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(block.getText());
                }
                text.set(sb.toString());
                latch.countDown();
            }).addOnFailureListener(e -> {
                error.set(e);
                latch.countDown();
            });
            if (!latch.await(40, TimeUnit.SECONDS)) {
                throw new IllegalStateException("识别超时");
            }
            if (error.get() != null) throw error.get();
            return text.get();
        } finally {
            try {
                recognizer.close();
            } catch (Throwable ignored) { }
        }
    }

    /**
     * v3.0 文档自动标题：只识别页面顶部 45% 区域，按“字号（行高）+ 位置靠上”挑最像标题的一行。
     * 过滤纯数字/日期/太短的行，截断到 18 字；识别不到返回 null。需在后台线程调用。
     */
    public static String recognizeTitle(Bitmap page) throws Exception {
        if (page == null) return null;
        int w = page.getWidth(), h = page.getHeight();
        if (w < 40 || h < 40) return null;
        Bitmap top = Bitmap.createBitmap(page, 0, 0, w, Math.max(1, h * 35 / 100));
        try {
            TextRecognizer recognizer = TextRecognition.getClient(
                    new ChineseTextRecognizerOptions.Builder().build());
            try {
                InputImage image = InputImage.fromBitmap(top, 0);
                Task<Text> task = recognizer.process(image);
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<Text> res = new AtomicReference<>();
                task.addOnSuccessListener(t -> { res.set(t); latch.countDown(); })
                    .addOnFailureListener(e -> latch.countDown());
                if (!latch.await(20, TimeUnit.SECONDS) || res.get() == null) return null;
                // 先收集所有候选行，取行高中位数作参照：真标题通常是「显著更大 + 居中 + 4~14 字 + 靠上」的一行，
                // 而不是表格里字号接近但更长、带数字/标点的说明行。
                java.util.List<String> texts = new java.util.ArrayList<>();
                java.util.List<Rect> boxes = new java.util.ArrayList<>();
                java.util.List<Integer> heights = new java.util.ArrayList<>();
                for (Text.TextBlock b : res.get().getTextBlocks()) {
                    for (Text.Line ln : b.getLines()) {
                        String t = cleanTitle(ln.getText());
                        Rect bb = ln.getBoundingBox();
                        if (t == null || bb == null || bb.height() <= 0) continue;
                        texts.add(t);
                        boxes.add(bb);
                        heights.add(bb.height());
                    }
                }
                if (texts.isEmpty()) return null;
                java.util.Collections.sort(heights);
                double medH = Math.max(1, heights.get(heights.size() / 2));
                String best = null;
                double bestScore = Double.NEGATIVE_INFINITY;
                for (int i = 0; i < texts.size(); i++) {
                    String t = texts.get(i);
                    Rect bb = boxes.get(i);
                    double hRatio = bb.height() / medH;
                    double center = 1.0 - Math.min(1.0,
                            Math.abs((bb.left + bb.right) / 2.0 - w / 2.0) / (w / 2.0));
                    double topness = 1.0 - Math.min(1.0, bb.top / (double) Math.max(1, top.getHeight()));
                    double s = bb.height() * 2.5 + center * 40 + topness * 30 + Math.min(2.0, hRatio) * 25;
                    if (t.length() > 14) s -= (t.length() - 14) * 5;
                    if (t.length() < 4) s -= 20;
                    int digits = 0;
                    for (int k = 0; k < t.length(); k++) if (Character.isDigit(t.charAt(k))) digits++;
                    if (digits * 3 > t.length()) s -= 25;
                    if (t.contains("有限公司") || t.contains("集团") || t.contains("研究院")) s -= 18;
                    if (s > bestScore) { bestScore = s; best = t; }
                }
                return best;
            } finally {
                try { recognizer.close(); } catch (Throwable ignored) { }
            }
        } finally {
            if (top != page) top.recycle();
        }
    }

    private static String cleanTitle(String raw) {
        if (raw == null) return null;
        String t = raw.replaceAll("\\s+", " ").trim();
        t = t.replaceAll("^[\\s·•\\-—_=|]+", "").replaceAll("[\\s:：.。,，;；、\\-—]+$", "").trim();
        if (t.length() < 2) return null;
        // 纯数字 / 日期 / 页码 / 纯符号
        if (t.matches("^[0-9\\s\\-~/.:：年月日号页第()（）]+$")) return null;
        int letters = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c)) letters++;
        }
        if (letters < 2) return null;
        if (t.length() > 18) t = t.substring(0, 18);
        return t;
    }
}
