package com.czs.scanlite;

import android.graphics.PointF;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

/**
 * 文字 / 表格方向引导的导出范围矫正（仅在透视裁切导出时调用，不修改检测四角）。
 *
 * 原理：先用当前四角做一次透视矫正，再用霍夫长线段（排除红色印章）估计页内文字行 /
 * 表格横竖线的倾角；仅在方向一致性足够高、倾角 1.2°~12° 时把四角围绕中心旋转
 * -angle 再矫正，使导出页的文字行水平 / 竖排竖直、表格横平竖直，避免文字被拉扯歪斜。
 * 若二次估计未改善则回退原四角。纯本机 OpenCV 运算，零联网。
 */
public final class OrientationRectifier {
    private OrientationRectifier() { }

    static final double MIN_ANGLE = 1.2;
    static final double MAX_ANGLE = 12.0;
    static final double MIN_CONS = 0.45;
    static final int MIN_SEGS = 12;
    static final int WORK_CAP = 1600;
    static final int WARP_CAP = 1200;

    /** 返回按文字/表格方向修正后的四角（坐标与输入 rgba 同尺度）；不可靠时原样返回。 */
    public static PointF[] rectify(Mat rgba, PointF[] q) {
        if (rgba == null || rgba.empty() || q == null || q.length != 4) return q;
        try {
            int w = rgba.cols(), h = rgba.rows();
            double sc = Math.min(1.0, WORK_CAP / (double) Math.max(w, h));
            Mat small = new Mat();
            if (sc < 1.0) {
                Imgproc.resize(rgba, small, new Size(Math.max(1, (int) Math.round(w * sc)),
                        Math.max(1, (int) Math.round(h * sc))), 0, 0, Imgproc.INTER_AREA);
            } else {
                small = rgba;
            }
            PointF[] qs = new PointF[4];
            for (int i = 0; i < 4; i++) qs[i] = new PointF(q[i].x * (float) sc, q[i].y * (float) sc);
            try {
                PointF[] r = rectifyAtScale(small, qs);
                if (r == null) return q;
                PointF[] out = new PointF[4];
                float inv = 1f / (float) sc;
                for (int i = 0; i < 4; i++) out[i] = new PointF(r[i].x * inv, r[i].y * inv);
                return out;
            } finally {
                if (small != rgba) small.release();
            }
        } catch (Throwable t) {
            try { android.util.Log.e("OrientationRectifier", "rectify failed", t); } catch (Throwable ignored) { }
            return q;
        }
    }

    private static PointF[] rectifyAtScale(Mat rgba, PointF[] q) {
        Mat w0 = warpQuad(rgba, q, WARP_CAP);
        if (w0 == null) return null;
        try {
            double[] e0 = estimateAngle(w0);
            double a0 = e0[0], cons0 = e0[1];
            int n0 = (int) e0[2];
            if (Math.abs(a0) < MIN_ANGLE || Math.abs(a0) > MAX_ANGLE || cons0 < MIN_CONS || n0 < MIN_SEGS)
                return null;
            PointF[] q1 = rotateQuad(q, -a0);
            Mat w1 = warpQuad(rgba, q1, WARP_CAP);
            if (w1 == null) return null;
            double[] e1;
            try {
                e1 = estimateAngle(w1);
            } finally {
                w1.release();
            }
            double a1 = e1[0];
            if (Math.abs(a1) >= Math.abs(a0) * 0.95) {
                if (Math.abs(a1) >= MIN_ANGLE && Math.abs(a1) < MAX_ANGLE &&
                        e1[1] >= MIN_CONS && Math.abs(a1) < Math.abs(a0)) {
                    PointF[] q2 = rotateQuad(q1, -0.8 * a1);
                    Mat w2 = warpQuad(rgba, q2, WARP_CAP);
                    if (w2 != null) {
                        double a2;
                        try { a2 = estimateAngle(w2)[0]; } finally { w2.release(); }
                        if (Math.abs(a2) < Math.abs(a1)) {
                            q1 = q2;
                            a1 = a2;
                        }
                    }
                }
                if (Math.abs(a1) >= Math.abs(a0)) return null;
            }
            return q1;
        } finally {
            w0.release();
        }
    }

    /** 与 Filters.warp 同式的透视矫正，输出长边不超过 cap（用于方向估计）。 */
    static Mat warpQuad(Mat rgba, PointF[] q, int cap) {
        double wTop = dist(q[0], q[1]);
        double wBot = dist(q[3], q[2]);
        double hLeft = dist(q[0], q[3]);
        double hRight = dist(q[1], q[2]);
        double w = Math.max(wTop, wBot), h = Math.max(hLeft, hRight);
        double sc = Math.min(1.0, cap / Math.max(1.0, Math.max(w, h)));
        int ow = Math.max(8, (int) Math.round(w * sc));
        int oh = Math.max(8, (int) Math.round(h * sc));
        MatOfPoint2f src = new MatOfPoint2f(
                new Point(q[0].x, q[0].y), new Point(q[1].x, q[1].y),
                new Point(q[2].x, q[2].y), new Point(q[3].x, q[3].y));
        MatOfPoint2f dst = new MatOfPoint2f(
                new Point(0, 0), new Point(ow, 0), new Point(ow, oh), new Point(0, oh));
        Mat m = Imgproc.getPerspectiveTransform(src, dst);
        Mat out = new Mat();
        try {
            Imgproc.warpPerspective(rgba, out, m, new Size(ow, oh), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE);
        } finally {
            src.release(); dst.release(); m.release();
        }
        return out;
    }

    /** 围绕中心视觉逆时针旋转 deg 度（与 Python rot_quad 同式）。 */
    static PointF[] rotateQuad(PointF[] q, double deg) {
        float cx = 0, cy = 0;
        for (PointF p : q) { cx += p.x; cy += p.y; }
        cx /= q.length; cy /= q.length;
        double r = Math.toRadians(deg), c = Math.cos(r), s = Math.sin(r);
        PointF[] out = new PointF[q.length];
        for (int i = 0; i < q.length; i++) {
            double dx = q[i].x - cx, dy = q[i].y - cy;
            out[i] = new PointF((float) (cx + c * dx + s * dy),
                    (float) (cy - s * dx + c * dy));
        }
        return out;
    }

    /** 返回 {angleDeg, consistency, segmentCount}；angleDeg>0 表示文字线向右下倾斜。 */
    static double[] estimateAngle(Mat warped) {
        int w = warped.cols(), h = warped.rows();
        Mat gray = new Mat(), edge = new Mat(), lines = new Mat();
        try {
            if (warped.channels() == 4) Imgproc.cvtColor(warped, gray, Imgproc.COLOR_RGBA2GRAY);
            else if (warped.channels() == 3) Imgproc.cvtColor(warped, gray, Imgproc.COLOR_BGR2GRAY);
            else warped.copyTo(gray);
            // 排除红色印章：R-B>35 且 R-G>35 的像素设为白（warped 来自 bitmapToMat，通道序 RGBA）
            if (warped.channels() >= 3) {
                List<Mat> cs = new ArrayList<>();
                try {
                    Core.split(warped, cs);
                    if (cs.size() >= 3) {
                        byte[] rr = new byte[w * h], gg = new byte[w * h], bb = new byte[w * h];
                        byte[] gy = new byte[w * h];
                        cs.get(0).get(0, 0, rr); cs.get(1).get(0, 0, gg); cs.get(2).get(0, 0, bb);
                        gray.get(0, 0, gy);
                        for (int i = 0; i < gy.length; i++) {
                            int R = rr[i] & 0xff, G = gg[i] & 0xff, B = bb[i] & 0xff;
                            if (R - B > 35 && R - G > 35) gy[i] = (byte) 255;
                        }
                        gray.put(0, 0, gy);
                    }
                } finally {
                    for (Mat c : cs) c.release();
                }
            }
            Imgproc.GaussianBlur(gray, gray, new Size(3, 3), 0);
            Imgproc.Canny(gray, edge, 50, 150);
            int minL = Math.max(36, (int) Math.round(0.045 * w));
            Imgproc.HoughLinesP(edge, lines, 1, Math.PI / 720, 55, minL, 12);
            List<double[]> hs = new ArrayList<>(), vs = new ArrayList<>();
            for (int i = 0; i < lines.rows(); i++) {
                double[] l = lines.get(i, 0);
                double dx = l[2] - l[0], dy = l[3] - l[1];
                double L = Math.hypot(dx, dy);
                double a = Math.toDegrees(Math.atan2(dy, dx));
                if (a >= 90) a -= 180;
                if (a < -90) a += 180;
                if (Math.abs(a) <= 15.0) hs.add(new double[]{a, L});
                else if (Math.abs(Math.abs(a) - 90.0) <= 15.0)
                    vs.add(new double[]{a > 0 ? a - 90.0 : a + 90.0, L});
            }
            double[] ph = peak(hs), pv = peak(vs);
            boolean useH = ph[2] >= pv[2];
            double[] pick = useH ? ph : pv;
            return new double[]{pick[0], pick[1], hs.size() + vs.size()};
        } finally {
            gray.release(); edge.release(); lines.release();
        }
    }

    /** 角度直方图峰值 + ±2° 峰窗内加权均值：返回 {angle, consistency, totalWeight}。 */
    private static double[] peak(List<double[]> segs) {
        if (segs.isEmpty()) return new double[]{0, 0, 0};
        int nb = 61; // -15..+15 step 0.5
        double[] bins = new double[nb];
        double[] wts = new double[segs.size()];
        double tot = 0;
        for (int i = 0; i < segs.size(); i++) {
            double wt = Math.log1p(segs.get(i)[1] / 40.0);
            wts[i] = wt;
            tot += wt;
            int k = (int) Math.round((segs.get(i)[0] + 15.0) / 0.5);
            if (k >= 0 && k < nb) bins[k] += wt;
        }
        int k0 = 0;
        for (int k = 1; k < nb; k++) if (bins[k] > bins[k0]) k0 = k;
        double center = -15.0 + 0.5 * k0;
        double sa = 0, sw = 0;
        for (int i = 0; i < segs.size(); i++) {
            if (Math.abs(segs.get(i)[0] - center) <= 2.0) {
                sa += segs.get(i)[0] * wts[i];
                sw += wts[i];
            }
        }
        if (sw < 1e-6) return new double[]{center, 0, tot};
        return new double[]{sa / sw, sw / Math.max(1e-6, tot), tot};
    }

    private static double dist(PointF a, PointF b) {
        return Math.hypot(a.x - b.x, a.y - b.y);
    }
}
