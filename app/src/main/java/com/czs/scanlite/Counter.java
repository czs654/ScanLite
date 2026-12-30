package com.czs.scanlite;

import android.graphics.Bitmap;
import android.graphics.PointF;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfRect;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.opencv.objdetect.HOGDescriptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 本地计数算法：
 * - 数签子 / 数钢管：灰度 → 高斯模糊 → 霍夫圆检测（圆形/环形端面）
 * - 数人：OpenCV HOG + 默认行人 SVM，检测框 NMS 去重
 * 识别结果都允许在界面上手动增删修正。
 */
public class Counter {

    public enum Mode {
        STICKS("数签子", "拍摄竹签/细长物的垂直横截面"),
        PIPES("数钢管", "拍摄钢管/圆管端面"),
        PEOPLE("数人", "拍摄多人场景（正立全身更准）");

        public final String label;
        public final String tip;

        Mode(String label, String tip) {
            this.label = label;
            this.tip = tip;
        }
    }

    /** 返回原图坐标系下的中心点列表。 */
    public static List<PointF> count(Bitmap bmp, Mode mode, int sensitivity) {
        if (mode == Mode.PEOPLE) return countPeople(bmp, sensitivity);
        return countRods(bmp, mode, sensitivity);
    }

    private static List<PointF> countRods(Bitmap bmp, Mode mode, int sensitivity) {
        List<PointF> result = new ArrayList<>();
        int maxSide = 1400;
        float scale = Math.min(1f, maxSide / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
        Bitmap small = Bitmap.createScaledBitmap(bmp,
                Math.max(1, Math.round(bmp.getWidth() * scale)),
                Math.max(1, Math.round(bmp.getHeight() * scale)), true);
        Mat rgba = new Mat();
        Utils.bitmapToMat(small, rgba);
        Mat gray = new Mat();
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY);
        Mat blur = new Mat();
        Imgproc.GaussianBlur(gray, blur, new Size(5, 5), 1.2);

        int w = blur.cols(), h = blur.rows();
        int minDim = Math.min(w, h);
        double s = Math.max(0, Math.min(1, sensitivity / 100.0)); // 0 少 ~ 1 多
        int minR, maxR;
        if (mode == Mode.PIPES) {
            minR = Math.max(8, minDim / 28);
            maxR = Math.max(minR + 6, minDim / 5);
        } else {
            minR = Math.max(4, minDim / 90);
            maxR = Math.max(minR + 4, minDim / 14);
        }
        // 参数在实机测试图（63 根竹签 / 25 根粗签）上标定：默认灵敏度 50 时误差 ≤2
        double ks = minDim / 1400.0;                // 阈值随图像尺度缩放
        double param2 = (62 - 16 * s) * ks;          // 越大越严格（检出越少）
        double minDist = Math.max(minR * 1.5, ks * (50 - 12 * s));

        Mat circles = new Mat();
        Imgproc.HoughCircles(blur, circles, Imgproc.HOUGH_GRADIENT, 1.2, minDist, 110, param2, minR, maxR);
        // 同一根签子/钢管常被检出多个同心或偏心的圆：按半径大→小保留，中心距 < 0.60*(r1+r2) 视为重复
        List<float[]> raw = new ArrayList<>();
        for (int i = 0; i < circles.cols(); i++) {
            double[] c = circles.get(0, i);
            if (c == null) continue;
            raw.add(new float[]{(float) c[0], (float) c[1], (float) c[2]});
        }
        circles.release();
        raw.sort((a, b) -> Float.compare(b[2], a[2]));
        List<float[]> kept = new ArrayList<>();
        for (float[] c : raw) {
            boolean dup = false;
            for (float[] k : kept) {
                float d = (float) Math.hypot(c[0] - k[0], c[1] - k[1]);
                if (d < 0.60f * (c[2] + k[2])) {
                    dup = true;
                    break;
                }
            }
            if (!dup) kept.add(c);
        }
        for (float[] c : kept) {
            result.add(new PointF(c[0] / scale, c[1] / scale));
        }
        blur.release();
        gray.release();
        rgba.release();
        if (small != bmp) small.recycle();
        return result;
    }

    private static List<PointF> countPeople(Bitmap bmp, int sensitivity) {
        List<PointF> centers = new ArrayList<>();
        int maxSide = 900;
        float scale = Math.min(1f, maxSide / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
        Bitmap small = Bitmap.createScaledBitmap(bmp,
                Math.max(1, Math.round(bmp.getWidth() * scale)),
                Math.max(1, Math.round(bmp.getHeight() * scale)), true);
        Mat rgba = new Mat();
        Utils.bitmapToMat(small, rgba);
        Mat gray = new Mat();
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY);
        Imgproc.equalizeHist(gray, gray);
        rgba.release();

        HOGDescriptor hog = new HOGDescriptor();
        hog.setSVMDetector(HOGDescriptor.getDefaultPeopleDetector());
        MatOfRect found = new MatOfRect();
        MatOfDouble weights = new MatOfDouble();
        try {
            double hitThreshold = 0.65 - 0.45 * (Math.max(0, Math.min(100, sensitivity)) / 100.0);
            hog.detectMultiScale(gray, found, weights, hitThreshold, new Size(8, 8), new Size(24, 24), 1.05, 2);
        } catch (Throwable ignored) { }

        Rect[] rects = found.toArray();
        List<Rect> list = new ArrayList<>();
        Collections.addAll(list, rects);
        // 按面积大→小，做 NMS（IoU > 0.45 抑制）
        list.sort((a, b) -> Integer.compare(b.width * b.height, a.width * a.height));
        List<Rect> kept = new ArrayList<>();
        for (Rect r : list) {
            boolean dup = false;
            for (Rect k : kept) {
                if (iou(r, k) > 0.45f) {
                    dup = true;
                    break;
                }
            }
            if (!dup) kept.add(r);
        }
        for (Rect r : kept) {
            centers.add(new PointF((r.x + r.width / 2f) / scale, (r.y + r.height / 2f) / scale));
        }
        gray.release();
        found.release();
        weights.release();
        if (small != bmp) small.recycle();
        return centers;
    }

    private static float iou(Rect a, Rect b) {
        int x1 = Math.max(a.x, b.x), y1 = Math.max(a.y, b.y);
        int x2 = Math.min(a.x + a.width, b.x + b.width);
        int y2 = Math.min(a.y + a.height, b.y + b.height);
        int iw = Math.max(0, x2 - x1), ih = Math.max(0, y2 - y1);
        float inter = iw * ih;
        float uni = a.width * a.height + b.width * b.height - inter;
        return uni <= 0 ? 0 : inter / uni;
    }
}
