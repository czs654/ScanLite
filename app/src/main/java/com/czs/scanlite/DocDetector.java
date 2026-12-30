package com.czs.scanlite;

import android.graphics.Bitmap;
import android.graphics.PointF;

import java.io.File;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.RotatedRect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 文档四角检测 v4.2（2026-12）。
 *
 * 与 v2 的差别：
 *  - 候选来源从 3 张二值图扩到 8 张：自适应 Canny / 低阈 Canny / 自适应阈值 / Otsu / Lab 色度边 /
 *    CLAHE-Canny / 亮低饱和纸掩膜 / 白度(V-1.5S) 掩膜；轮廓既做 approxPolyDP 也做凸包近似；
 *    被画面边框截断的轮廓生成“贴边框四边形”；再用 Hough 直线四线组合枚举四边形。
 *  - 评分：面积 + 几何(直角/对边比/矩形度) + 四条边的梯度支撑(沿边采样 40 点) + 内外亮度/饱和度对比；
 *    允许四边形角点落在画面外（出画文档），面积/支撑按可见部分算。
 *  - 嵌套细化：大框里套着另一个“像纸”的高分小框（两张纸叠放）时取上层那张。
 *  - 细化：轮廓点逐边拟合直线求交 + cornerSubPix。
 *  - 兜底：整幅基本都是纸→全画框；否则纸掩膜最大轮廓的最小外接矩形。
 * 与 v4.1 的差别（截断纸专项）：
 *  - lcut 候选：纸大半出画、只剩两条真实可见边时，用两条检测线 + 画面两条边框构造四边形
 *    （可见区纸掩膜密度 ≥0.55 防布纹假框）；配 E2f 反扩张护栏（纸完整在画面内时回退常规候选）。
 *  - 嵌套护栏：E1（第二轮起拦连环下钻）+ E2i'（内层弦边内侧带掩膜密度 <0.5 拒绝）
 *    + NEST_OV 0.80→0.90。
 * 纯本地 OpenCV，无模型文件。
 */
public class DocDetector {

    static final int WORK = 720;
    static final double NEST_GAP = 0.26, NEST_OV = 0.90, NEST_CON = 0.62, NEST_EDGE = 0.82;
    static final int LINE_MAX = 14, MAX_LINE_QUADS = 80;
    static final double[] EPS4 = {0.02, 0.03, 0.015, 0.045};
    static final double[] EPS_HULL = {0.012, 0.02, 0.03, 0.045, 0.06, 0.08};

    // FairScan 分割模型 hybrid（v2.5）：仅静态图检测启用；相机实时预览保持纯 CV
    private static boolean modelTried = false, modelEnabled = false;

    private static synchronized boolean modelReady() {
        if (!modelTried) {
            modelTried = true;
            modelEnabled = FairScanEngine.get().init(ScanApp.context());
        }
        return modelEnabled && FairScanEngine.isReady();
    }

    /** 首页空闲时后台预热模型，消除首次静态图检测的等待。 */
    public static synchronized void warmUp(android.content.Context ctx) {
        if (!modelTried) {
            modelTried = true;
            modelEnabled = FairScanEngine.get().init(ctx);
        }
    }

    /** 供真机 CLI 基准直接指定模型路径；返回是否加载成功。 */
    public static synchronized boolean setModelPath(String path) {
        modelTried = true;
        modelEnabled = (path != null && new File(path).exists())
                && FairScanEngine.get().initFile(path);
        return modelEnabled;
    }

    // ================= 公共入口 =================

    /** 对 Bitmap 检测四角，返回 [左上, 右上, 右下, 左下]（源图像像素坐标）；失败返回 null。 */
    public static PointF[] detect(Bitmap bmp) {
        float scale = Math.min(1f, WORK / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
        int w = Math.max(1, Math.round(bmp.getWidth() * scale));
        int h = Math.max(1, Math.round(bmp.getHeight() * scale));
        Mat rgba = new Mat();
        Utils.bitmapToMat(bmp, rgba);
        Mat bgr = new Mat(), full = null;
        Imgproc.cvtColor(rgba, scale < 1f ? (full = new Mat()) : bgr, Imgproc.COLOR_RGBA2BGR);
        rgba.release();
        if (scale < 1f) {
            // v3.1.1：与 Python 原型 / 基准统一用 INTER_AREA 下采样（Bitmap.createScaledBitmap 是双线性，
            // 会让 FairScan 掩膜在 u2 这类浅色叠纸场景多吞进桌面，框选下边偏低）
            Imgproc.resize(full, bgr, new Size(w, h), 0, 0, Imgproc.INTER_AREA);
            full.release();
        }
        PointF[] q;
        try {
            q = detectBgr(bgr, true);
        } finally {
            bgr.release();
        }
        if (q == null) return null;
        float inv = 1f / scale;
        for (PointF p : q) {
            p.x *= inv;
            p.y *= inv;
        }
        return order(q);
    }

    /** 单通道灰度 Mat（相机预览帧）检测四角；失败返回 null。实时帧不跑模型。 */
    public static PointF[] detectGray(Mat gray) {
        if (gray == null || gray.empty()) return null;
        Mat bgr = new Mat();
        Imgproc.cvtColor(gray, bgr, Imgproc.COLOR_GRAY2BGR);
        PointF[] q;
        try {
            q = detectBgr(bgr, false);
        } finally {
            bgr.release();
        }
        if (q == null) return null;
        return order(q);
    }

    /**
     * v4.4 预览兜底（仅相机实时帧）：用 FairScan 掩膜复核 CV 框，两种情况切换：
     * ① 整幅贴边大框（浅色桌面上的白纸，桌面和白纸同色，CV 抓到整片桌面）；
     * ② v3.1.2 翻页连拍：CV 把「翻起的空白页 + 下方平铺页」并成一个大梯形，掩膜只覆盖
     *    其中一张较大的平整白纸（掩膜四边形基本被 CV 框包含、面积为其 35%~90%、IoU<0.90）。
     * 推理按 0.4s 节流（预览 6fps），中间帧沿用上次结果，避免预览掉帧。
     */
    private static long lastRefineNs = 0L;
    private static PointF[] lastRefined = null;

    public static PointF[] previewRefine(Mat gray, PointF[] q) {
        if (q == null || q.length != 4 || gray == null || gray.empty()) return q;
        try {
            if (!modelReady()) return q;
            int w = gray.cols(), h = gray.rows();
            double[] qd = new double[8];
            for (int i = 0; i < 4; i++) { qd[2 * i] = q[i].x; qd[2 * i + 1] = q[i].y; }
            qd = orderD(qd);
            double m = 0.03 * Math.max(w, h);
            int onBorder = 0;
            for (int i = 0; i < 4; i++) {
                double x = qd[2 * i], y = qd[2 * i + 1];
                if (x <= m || x >= w - m || y <= m || y >= h - m) onBorder++;
            }
            boolean bigFrame = polyArea(qd) >= 0.55 * w * h && onBorder >= 2;
            // 节流：掩膜复核最多每 0.4s 一次（预览 6fps），中间帧沿用上次结果，避免预览掉帧
            long nowNs = System.nanoTime();
            if (nowNs - lastRefineNs < 400_000_000L) return lastRefined != null ? lastRefined : q;
            lastRefineNs = nowNs;
            Mat bgr = new Mat();
            try {
                Imgproc.cvtColor(gray, bgr, Imgproc.COLOR_GRAY2BGR);
                double[] hq = hybridQuad(bgr, qd, w, h, 0.90, bigFrame, true);
                lastRefined = (hq == null) ? null : order(toPoints(hq));
                return lastRefined != null ? lastRefined : q;
            } finally {
                bgr.release();
            }
        } catch (Throwable t) {
            try { android.util.Log.e("DocDetector", "previewRefine failed", t); } catch (Throwable ignored) { }
            return q;
        }
    }

    // ================= 主流程 =================

    static final class Cand {
        double[] q;
        MatOfPoint contour;
        String src;
        double score;
        double area, geo, edge, con;
        double white;   // v4.4 四边形内域白纸占比 0..1

        Cand(double[] q, MatOfPoint c, String src) {
            this.q = q;
            this.contour = c;
            this.src = src;
        }
    }

    static PointF[] detectBgr(Mat im) {
        return detectBgr(im, false);
    }

    static PointF[] detectBgr(Mat im, boolean useModel) {
        final int w = im.cols(), h = im.rows();
        final int n = w * h;
        final double imgArea = (double) n;
        final double diag = Math.hypot(w, h);

        Mat gray = new Mat(), blur = new Mat(), hsv = new Mat();
        Imgproc.cvtColor(im, gray, Imgproc.COLOR_BGR2GRAY);
        Imgproc.GaussianBlur(gray, blur, new Size(5, 5), 0);
        Imgproc.cvtColor(im, hsv, Imgproc.COLOR_BGR2HSV);
        Mat V8 = new Mat(), S8 = new Mat();
        Core.extractChannel(hsv, V8, 2);
        Core.extractChannel(hsv, S8, 1);
        hsv.release();

        // 浮点数组：后续打分全部走数组，避免每候选一次的 JNI 往返
        float[] V = new float[n], S = new float[n], gxA = new float[n], gyA = new float[n];
        byte[] tmpb = new byte[n];
        V8.get(0, 0, tmpb);
        for (int i = 0; i < n; i++) V[i] = tmpb[i] & 0xff;
        S8.get(0, 0, tmpb);
        for (int i = 0; i < n; i++) S[i] = tmpb[i] & 0xff;

        Mat gx = new Mat(), gy = new Mat();
        Imgproc.Sobel(blur, gx, CvType.CV_32F, 1, 0, 3);
        Imgproc.Sobel(blur, gy, CvType.CV_32F, 0, 1, 3);
        gx.get(0, 0, gxA);
        gy.get(0, 0, gyA);
        gx.release();
        gy.release();

        Mat eMed = new Mat(), eLo = new Mat(), ada = new Mat(), ots = new Mat(), echroma = new Mat(), eCl = new Mat();
        Mat imBlur = new Mat(), lab = new Mat(), la = new Mat(), lb = new Mat(), ea = new Mat(), eb = new Mat();
        Mat clahe = null, clBlur = new Mat(), gV = new Mat(), gW = new Mat(), binTmp = new Mat();
        Mat paper = new Mat(), paper2 = new Mat(), wsB = new Mat(), bgd = new Mat();

        List<Mat> owned = new ArrayList<>();
        owned.add(gray); owned.add(blur); owned.add(V8); owned.add(S8);
        owned.add(eMed); owned.add(eLo); owned.add(ada); owned.add(ots); owned.add(echroma); owned.add(eCl);
        owned.add(imBlur); owned.add(lab); owned.add(la); owned.add(lb); owned.add(ea); owned.add(eb);
        owned.add(clBlur); owned.add(gV); owned.add(gW); owned.add(binTmp);
        owned.add(paper); owned.add(paper2); owned.add(wsB); owned.add(bgd);

        List<Mat> mapsOwned = new ArrayList<>();
        try {
            // ---------- 1. 候选二值图 ----------
            int med = medianOf(gray);
            double lo = Math.max(8, 0.55 * med), hi = Math.max(30, 2.0 * lo);
            Imgproc.Canny(blur, eMed, lo, hi);
            Imgproc.Canny(blur, eLo, 20, 70);
            int block = odd(Math.max(25, Math.min(h, w) / 14));
            Imgproc.adaptiveThreshold(gray, ada, 255, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                    Imgproc.THRESH_BINARY_INV, block, 8);
            Imgproc.threshold(blur, ots, 0, 255, Imgproc.THRESH_BINARY_INV | Imgproc.THRESH_OTSU);

            Imgproc.GaussianBlur(im, imBlur, new Size(5, 5), 0);
            Imgproc.cvtColor(imBlur, lab, Imgproc.COLOR_BGR2Lab);
            Core.extractChannel(lab, la, 1);
            Core.extractChannel(lab, lb, 2);
            byte[] labAll = new byte[n * 3];
            lab.get(0, 0, labAll);
            Imgproc.Canny(la, ea, 10, 34);
            Imgproc.Canny(lb, eb, 10, 34);
            Core.bitwise_or(ea, eb, echroma);

            clahe = new Mat();
            Imgproc.createCLAHE(3.0, new Size(8, 8)).apply(gray, clahe);
            owned.add(clahe);
            Imgproc.GaussianBlur(clahe, clBlur, new Size(5, 5), 0);
            Imgproc.Canny(clBlur, eCl, 18, 55);

            Imgproc.GaussianBlur(V8, gV, new Size(0, 0), 3);
            double vOtsu = Imgproc.threshold(gV, binTmp, 0, 255,
                    Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);
            double vthr = Math.min(250.0, vOtsu * 0.92);
            byte[] pb = new byte[n];
            for (int i = 0; i < n; i++) pb[i] = (byte) ((V[i] > vthr && S[i] < 90) ? 255 : 0);
            Mat paperRaw = new Mat(h, w, CvType.CV_8UC1);
            paperRaw.put(0, 0, pb);
            morph(paperRaw, paper, Imgproc.MORPH_OPEN, 5, 1);
            morph(paper, paper, Imgproc.MORPH_CLOSE, 15, 2);
            paperRaw.release();

            byte[] wb = new byte[n];
            for (int i = 0; i < n; i++) {
                double v = V[i] - 1.5 * S[i];
                wb[i] = (byte) Math.max(0, Math.min(255, Math.round(v)));
            }
            Mat wsRaw = new Mat(h, w, CvType.CV_8UC1);
            wsRaw.put(0, 0, wb);
            Imgproc.GaussianBlur(wsRaw, wsB, new Size(0, 0), 2.5);
            wsRaw.release();
            double wsT = Imgproc.threshold(wsB, binTmp, 0, 255,
                    Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);
            wsB.get(0, 0, wb);
            byte[] p2 = new byte[n];
            for (int i = 0; i < n; i++) p2[i] = (byte) (((wb[i] & 0xff) > wsT) ? 255 : 0);
            Mat wsRaw2 = new Mat(h, w, CvType.CV_8UC1);
            wsRaw2.put(0, 0, p2);
            morph(wsRaw2, paper2, Imgproc.MORPH_OPEN, 5, 1);
            morph(paper2, paper2, Imgproc.MORPH_CLOSE, 15, 2);
            wsRaw2.release();
            // 背景色差分割 bgd：把画面四边像素在 Lab 空间的中位色当“桌面”，色差图的 Otsu 连片区当纸。
            // 浅色桌面上的白纸用亮度/白度阈值分不开（paper/ws 会糊成一整片），这一路能整张分出来。
            {
                byte[] labB = labAll;
                int bw = Math.max(4, Math.min(h, w) / 36);
                int cap = 2 * bw * w + 2 * bw * h;
                int[] bL = new int[cap], bA = new int[cap], bB = new int[cap];
                int cnt = 0;
                for (int y = 0; y < h; y++) {
                    boolean yb = (y < bw || y >= h - bw);
                    for (int x = 0; x < w; x++) {
                        if (!yb && x >= bw && x < w - bw) continue;
                        int i3 = (y * w + x) * 3;
                        bL[cnt] = labB[i3] & 0xff; bA[cnt] = labB[i3 + 1] & 0xff; bB[cnt] = labB[i3 + 2] & 0xff;
                        cnt++;
                        if (cnt >= cap) break;
                    }
                    if (cnt >= cap) break;
                }
                Arrays.sort(bL, 0, cnt); Arrays.sort(bA, 0, cnt); Arrays.sort(bB, 0, cnt);
                double mL = bL[cnt / 2], mA = bA[cnt / 2], mB = bB[cnt / 2];
                float[] dA = new float[n];
                double maxD = 1.0;
                for (int i = 0; i < n; i++) {
                    double dl = 0.6 * ((labB[i * 3] & 0xff) - mL);
                    double da = (labB[i * 3 + 1] & 0xff) - mA;
                    double db = (labB[i * 3 + 2] & 0xff) - mB;
                    double d = Math.sqrt(dl * dl + da * da + db * db);
                    dA[i] = (float) d;
                    if (d > maxD) maxD = d;
                }
                byte[] db8 = new byte[n];
                for (int i = 0; i < n; i++) {
                    int v = (int) Math.round(dA[i] * 255.0 / maxD);
                    db8[i] = (byte) (v > 255 ? 255 : v);
                }
                Mat dbRaw = new Mat(h, w, CvType.CV_8UC1);
                dbRaw.put(0, 0, db8);
                Imgproc.GaussianBlur(dbRaw, binTmp, new Size(0, 0), 2.0);
                double dOtsu = Imgproc.threshold(binTmp, binTmp, 0, 255,
                        Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);
                int dThr = (int) Math.max(18, dOtsu);
                byte[] bgb = new byte[n];
                for (int i = 0; i < n; i++) bgb[i] = (byte) (((db8[i] & 0xff) > dThr) ? 255 : 0);
                Mat bgRaw = new Mat(h, w, CvType.CV_8UC1);
                bgRaw.put(0, 0, bgb);
                morph(bgRaw, bgd, Imgproc.MORPH_OPEN, 5, 1);
                morph(bgd, bgd, Imgproc.MORPH_CLOSE, 15, 2);
                bgRaw.release();
                dbRaw.release();
            }
            double paperFrac = Core.countNonZero(paper) / imgArea;

            Mat mCannyMed = close5(eMed, 5, 2);
            Mat mCannyLo = close5(eLo, 5, 1);
            Mat mAda = close5(ada, 5, 2);
            Mat mOtsu = close5(ots, 5, 2);
            Mat mChroma = close5(echroma, 5, 2);
            Mat mClahe = close5(eCl, 5, 2);
            mapsOwned.addAll(Arrays.asList(mCannyMed, mCannyLo, mAda, mOtsu, mChroma, mClahe));

            String[] names = {"canny_med", "canny_lo", "ada", "otsu", "chroma", "canny_clahe", "paper", "ws", "bgd"};
            Mat[] maps = {mCannyMed, mCannyLo, mAda, mOtsu, mChroma, mClahe, paper, paper2, bgd};
            boolean[] isMask = {false, false, false, false, false, false, true, true, true};

            List<Cand> cands = new ArrayList<>();

            // ---------- 2. 轮廓候选 ----------
            for (int mi = 0; mi < maps.length; mi++) {
                List<MatOfPoint> cnts = new ArrayList<>();
                Mat hier = new Mat();
                Imgproc.findContours(maps[mi], cnts, hier,
                        isMask[mi] ? Imgproc.RETR_EXTERNAL : Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE);
                hier.release();
                final double[] areas = new double[cnts.size()];
                for (int i = 0; i < cnts.size(); i++) areas[i] = Imgproc.contourArea(cnts.get(i), false);
                Integer[] idx = new Integer[cnts.size()];
                for (int i = 0; i < idx.length; i++) idx[i] = i;
                Arrays.sort(idx, (a, b) -> Double.compare(areas[b], areas[a]));
                int tried = 0;
                for (int k = 0; k < idx.length; k++) {
                    if (tried++ >= 12) break;
                    int ci = idx[k];
                    double a = areas[ci];
                    if (a < imgArea * 0.04 || a > imgArea * 0.985) continue;
                    MatOfPoint c = cnts.get(ci);
                    convex4FromContour(c, EPS4, names[mi], cands);
                    Point[] hull = convexHullPoints(c);
                    convex4FromPoints(hull, EPS_HULL, c, names[mi], cands);
                    if (touchBorder(c, w, h)) {
                        borderQuads(hull, w, h, EPS_HULL, c, names[mi] + "_cut", cands);
                    }
                }
                // 注意：contours 里的 MatOfPoint 被 Cand 引用，不能释放；不引用的交给 GC
            }

            // ---------- 3. 直线候选 ----------
            Mat edge = new Mat();
            Core.bitwise_or(eLo, eCl, edge);
            Core.bitwise_or(edge, eMed, edge);
            List<Line> lines = buildLines(edge, w, h);
            edge.release();
            List<double[]> lq = lineQuads(lines, w, h, imgArea);
            if (lq.size() > 0) {
                double[] pre = new double[lq.size()];
                for (int i = 0; i < lq.size(); i++) pre[i] = geomScore(lq.get(i), w, h, imgArea);
                Integer[] order = new Integer[lq.size()];
                for (int i = 0; i < order.length; i++) order[i] = i;
                Arrays.sort(order, (a, b) -> Double.compare(pre[b], pre[a]));
                List<double[]> kept = new ArrayList<>();
                for (int k = 0; k < order.length; k++) {
                    int qi = order[k];
                    if (pre[qi] <= 0) break;
                    double[] q = lq.get(qi);
                    boolean dup = false;
                    for (double[] q2 : kept) {
                        if (meanCornerDist(q, q2) < 0.015 * diag) { dup = true; break; }
                    }
                    if (dup) continue;
                    kept.add(q);
                    cands.add(new Cand(q, null, "lines"));
                    if (kept.size() >= MAX_LINE_QUADS) break;
                }
            }

            // ---------- 3b. 两线+边框的截断候选（lcut） ----------
            // 纸大半出画、画面里只剩两条真实边时，四线组合法无法构造真值框（截断的弦边
            // 没有直线支持）。用两条不平行检测线作为纸的真实边，与画面两条边框组合成四边形。
            // 来源独立（lcut），且要求可见区内纸掩膜密度 >= 0.55 —— 格子布/杂物纹理
            // 会产生大量"两线+边框"假框，掩膜密度是"框里是纸"的硬证据。
            {
                List<double[]> lqCut = cutQuads(lines, w, h, imgArea);
                if (!lqCut.isEmpty()) {
                    byte[] pwb = new byte[n];
                    byte[] pb1 = new byte[n], pb2 = new byte[n], pb3 = new byte[n];
                    paper.get(0, 0, pb1);
                    paper2.get(0, 0, pb2);
                    bgd.get(0, 0, pb3);
                    for (int i = 0; i < n; i++) {
                        pwb[i] = (byte) (((pb1[i] & 0xff) | (pb2[i] & 0xff) | (pb3[i] & 0xff)) != 0 ? 255 : 0);
                    }
                    double[] preCut = new double[lqCut.size()];
                    Integer[] orderCut = new Integer[lqCut.size()];
                    for (int i = 0; i < lqCut.size(); i++) {
                        preCut[i] = geomScore(lqCut.get(i), w, h, imgArea);
                        orderCut[i] = i;
                    }
                    Arrays.sort(orderCut, (a, b) -> Double.compare(preCut[b], preCut[a]));
                    List<double[]> keptCut = new ArrayList<>();
                    for (int k = 0; k < orderCut.length; k++) {
                        int qi = orderCut[k];
                        if (preCut[qi] <= 0) break;
                        double[] q = lqCut.get(qi);
                        boolean dup = false;
                        for (double[] q2 : keptCut) {
                            if (meanCornerDist(q, q2) < 0.015 * diag) { dup = true; break; }
                        }
                        if (dup) continue;
                        // 可见区纸掩膜密度门（凸裁剪后顶点数 3~8，用 clipRect 的完整多边形）
                        double[] cp = clipRect(q, w, h);
                        int np = (int) cp[0];
                        if (np < 3) continue;
                        Mat mp = new Mat(h, w, CvType.CV_8UC1);
                        Point[] pv = new Point[np];
                        for (int i = 0; i < np; i++) pv[i] = new Point(cp[1 + 2 * i], cp[2 + 2 * i]);
                        Imgproc.fillPoly(mp, java.util.Collections.singletonList(new MatOfPoint(pv)), new Scalar(255));
                        byte[] fill = new byte[n];
                        mp.get(0, 0, fill);
                        mp.release();
                        int tot = 0, hit = 0;
                        for (int i = 0; i < n; i++) {
                            if (fill[i] != 0) {
                                tot++;
                                if (pwb[i] != 0) hit++;
                            }
                        }
                        if (tot <= 0 || hit / (double) tot < 0.55) continue;
                        keptCut.add(q);
                    }
                    for (double[] q : keptCut) cands.add(new Cand(q, null, "lcut"));
                }
            }

            // ---------- 4. 打分 ----------
            Ctx ctx = new Ctx(w, h, imgArea, V, S, gxA, gyA, V8, S8, labAll);
            List<Cand> seen = new ArrayList<>();
            Cand best = null;
            try {
                for (Cand c : cands) {
                    boolean relax = c.src.startsWith("paper") || c.src.startsWith("ws")
                            || c.src.startsWith("bgd") || c.src.startsWith("lcut");
                    double s = ctx.score(c.q, relax);
                    if (s < 0) continue;
                    c.score = s;
                    c.area = ctx.iArea; c.geo = ctx.iGeo; c.edge = ctx.iEdge; c.con = ctx.iCon;
                    c.white = ctx.iWhite;
                    if (s < 0.45) continue;
                    boolean dup = false;
                    for (Cand o : seen) {
                        if (o.src.equals(c.src) && meanCornerDist(o.q, c.q) < 0.02 * Math.max(w, h)) {
                            dup = true; break;
                        }
                    }
                    if (dup) continue;
                    seen.add(c);
                    if (s > (best == null ? 0 : best.score)) best = c;
                }

                // v4.4 白色四边形优先：与前几名打平（差 <=0.01）且白度 >=0.85 时优先取白纸四边形；
                // 明显更高的非白候选（彩色纸盒/深色本子）保持不变。
                if (best != null && best.white < 0.85) {
                    Cand wWhite = null;
                    for (Cand c : seen) {
                        if (c.white >= 0.85 && c.score >= best.score - 0.01) {
                            if (wWhite == null || c.score > wWhite.score) wWhite = c;
                        }
                    }
                    if (wWhite != null) best = wWhite;
                }

                // ---------- 5. 反扩张护栏（E2f）+ 嵌套细化 ----------
                // lcut（两线+边框）候选若与某个常规候选高度重叠、且常规候选几乎完全在它
                // 内部、面积更小、分数接近 —— 说明 lcut 只是把同一条纸的一条边扩到了画面
                // 边框（纸完整在画面内的场景），取常规候选；并跳过嵌套细化（否则会在正确
                // 框上继续下钻到表格内框）。
                boolean skipNest = false;
                if (best != null && "lcut".equals(best.src)) {
                    double topS0 = best.score;
                    for (Cand c : seen) {
                        if ("lcut".equals(c.src)) continue;
                        double ovIn = overlapFrac(c.q, best.q);
                        double a2 = polyArea(c.q), ab = polyArea(best.q);
                        if (ovIn >= 0.98 && a2 < 0.92 * ab && c.score >= topS0 - 0.05) {
                            best = c;
                            skipNest = true;
                            break;
                        }
                    }
                }
                if (best != null && !seen.isEmpty() && !skipNest) {
                    double topS = best.score;
                    double[] bestQ = best.q;
                    for (int depth = 0; depth < 3; depth++) {
                        double curArea = polyArea(bestQ);
                        Cand inner = null;
                        for (Cand c : seen) {
                            if (c.score < topS - NEST_GAP) continue;
                            if (c.con < NEST_CON || c.edge < NEST_EDGE) continue;
                            // E2i'：内层的弦边（两端都贴画面边框的边）必须是"真截断"——
                            // 弦边内侧紧邻像素带要像纸（掩膜密度 >= 0.5）。布纹/杂物框的
                            // 弦边内侧是桌面（密度≈0），真截断纸的弦边内侧是纸（密度=1）。
                            double[] q2o = orderD(c.q);
                            boolean reject = false;
                            for (int k = 0; k < 4; k++) {
                                double px = q2o[2 * k], py = q2o[2 * k + 1];
                                double rx = q2o[2 * ((k + 1) % 4)], ry = q2o[2 * ((k + 1) % 4) + 1];
                                boolean onB0 = px < 6 || px > w - 6 || py < 6 || py > h - 6;
                                boolean onB1 = rx < 6 || rx > w - 6 || ry < 6 || ry > h - 6;
                                if (!(onB0 && onB1)) continue;
                                double din = chordBandMaskDensity(q2o, k, gray, V, S, w, h);
                                if (din >= 0 && din < 0.5) { reject = true; break; }
                            }
                            if (reject) continue;
                            double a2 = polyArea(c.q);
                            if (a2 < 0.20 * curArea || a2 > 0.88 * curArea) continue;
                            int shared = 0;
                            for (int i = 0; i < 4; i++) {
                                double dx = c.q[2 * i] - bestQ[0], dy = c.q[2 * i + 1] - bestQ[1];
                                double bestD = Double.MAX_VALUE;
                                for (int j = 0; j < 4; j++) {
                                    double ddx = c.q[2 * i] - bestQ[2 * j], ddy = c.q[2 * i + 1] - bestQ[2 * j + 1];
                                    double d = Math.hypot(ddx, ddy);
                                    if (d < bestD) bestD = d;
                                }
                                if (bestD < 0.02 * Math.max(w, h)) shared++;
                            }
                            if (shared >= 2) continue;
                            if (coincidentEdges(c.q, bestQ, 0.015 * Math.max(w, h)) >= 2) continue;
                            if (overlapFrac(c.q, bestQ) < NEST_OV) continue;
                            // 反嵌套护栏（E1）：第二轮及以后的"连环下钻"——内层面积骤缩
                            // （<0.55×）且分数明显低于最高分（<0.97×）时拦下；第一轮放行
                            // （两张纸叠放的合法细化发生在 depth=0）。
                            if (depth >= 1 && a2 < 0.55 * curArea && c.score < 0.97 * topS) continue;
                            if (inner == null || c.score > inner.score) inner = c;
                        }
                        if (inner == null) break;
                        best = inner;
                        bestQ = best.q;
                    }
                }

                // ---------- 6. 兜底 ----------
                if (best == null) {
                    if (paperFrac > 0.80) {
                        return toPoints(rectQuad(0.012 * w, 0.012 * h, 0.988 * w, 0.988 * h));
                    }
                    double[] q = minRectFallback(paper, w, h, imgArea);
                    if (q != null) return toPoints(q);
                    return null;
                }

                // ---------- 7. 细化 ----------
                double[] q = best.q;
                if (best.contour != null) {
                    double[] qr = lineFitQuad(best.contour, q, w, h);
                    if (qr != null) q = qr;
                }
                q = subPix(gray, q, w, h);
                if (useModel && modelReady()) {
                    double[] hq = hybridQuad(im, q, w, h);
                    if (hq != null) q = hq;
                }
                return toPoints(q);
            } finally {
                ctx.release();
            }
        } finally {
            for (Mat m : mapsOwned) {
                try { m.release(); } catch (Throwable ignored) { }
            }
            for (Mat m : owned) {
                try { m.release(); } catch (Throwable ignored) { }
            }
            // 兜底时用到的 paper 可能已被 mapsOwned/owned 释放，上面顺序里 paper 只在 owned 中，无重复释放问题
        }
    }

    // ================= 打分上下文 =================

    static final class Ctx {
        final int w, h, n;
        final double imgArea;
        final float[] V, S, gxA, gyA;
        final byte[] labB;
        final Mat V8, S8, mask, er, di, ring, k11, k17;
        // 上一次打分的分项
        double iArea, iGeo, iEdge, iCon, iWhite;

        Ctx(int w, int h, double imgArea, float[] V, float[] S, float[] gxA, float[] gyA, Mat V8, Mat S8, byte[] labB) {
            this.w = w; this.h = h; this.n = w * h; this.imgArea = imgArea;
            this.V = V; this.S = S; this.gxA = gxA; this.gyA = gyA; this.V8 = V8; this.S8 = S8;
            this.labB = labB;
            mask = new Mat(h, w, CvType.CV_8UC1);
            er = new Mat();
            di = new Mat();
            ring = new Mat();
            k11 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(11, 11));
            k17 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(17, 17));
        }

        void release() {
            try { mask.release(); er.release(); di.release(); ring.release(); k11.release(); k17.release(); } catch (Throwable ignored) { }
        }

        /**
         * 四边形内域“纸面/单一物体”同质性（v4.3）：双线性网格采样内域 Lab，取中位色，
         * 统计“色度接近中位色(±13) 且亮度不偏离过多（允许深色文字/印章）”的占比。
         * 印刷页/书封/纸盒接近 1；货架、桌面杂物等混杂场景只有 0.6~0.7。
         */
        double quadHom(double[] q) {
            final int N = 22;
            double[] L = new double[N * N], A = new double[N * N], B = new double[N * N];
            int cnt = 0;
            for (int iu = 0; iu < N; iu++) {
                double u = 0.06 + 0.88 * iu / (N - 1.0);
                for (int iv = 0; iv < N; iv++) {
                    double v = 0.06 + 0.88 * iv / (N - 1.0);
                    double x = (1 - u) * (1 - v) * q[0] + u * (1 - v) * q[2] + u * v * q[4] + (1 - u) * v * q[6];
                    double y = (1 - u) * (1 - v) * q[1] + u * (1 - v) * q[3] + u * v * q[5] + (1 - u) * v * q[7];
                    int xi = (int) Math.round(x), yi = (int) Math.round(y);
                    if (xi < 0 || xi >= w || yi < 0 || yi >= h) continue;
                    int i3 = (yi * w + xi) * 3;
                    L[cnt] = labB[i3] & 0xff;
                    A[cnt] = labB[i3 + 1] & 0xff;
                    B[cnt] = labB[i3 + 2] & 0xff;
                    cnt++;
                }
            }
            if (cnt < 40) return 0;
            double mL = medianOf(L, cnt), mA = medianOf(A, cnt), mB = medianOf(B, cnt);
            int inl = 0;
            for (int i = 0; i < cnt; i++) {
                double cd = Math.hypot(A[i] - mA, B[i] - mB);
                double ld = L[i] - mL;
                if (cd < 13.0 && ld > -110.0 && ld < 60.0) inl++;
            }
            return inl / (double) cnt;
        }

        /**
         * v4.4 四边形内域“白纸感”占比：双线性网格采样内域，统计 S<64(低饱和) 且 V>140(亮) 的占比。
         * 白纸/印刷页 0.85~1.0；彩色纸盒/深色桌面/杂乱背景 0.2~0.6。仅用作“打平时白纸优先”。
         */
        double quadWhite(double[] q) {
            final int N = 22;
            int cnt = 0, hit = 0;
            for (int iu = 0; iu < N; iu++) {
                double u = 0.06 + 0.88 * iu / (N - 1.0);
                for (int iv = 0; iv < N; iv++) {
                    double v = 0.06 + 0.88 * iv / (N - 1.0);
                    double x = (1 - u) * (1 - v) * q[0] + u * (1 - v) * q[2] + u * v * q[4] + (1 - u) * v * q[6];
                    double y = (1 - u) * (1 - v) * q[1] + u * (1 - v) * q[3] + u * v * q[5] + (1 - u) * v * q[7];
                    int xi = (int) Math.round(x), yi = (int) Math.round(y);
                    if (xi < 0 || xi >= w || yi < 0 || yi >= h) continue;
                    int idx = yi * w + xi;
                    cnt++;
                    if (S[idx] < 64f && V[idx] > 140f) hit++;
                }
            }
            return cnt < 40 ? 0.0 : hit / (double) cnt;
        }

        private static double medianOf(double[] a, int n) {
            double[] c = Arrays.copyOf(a, n);
            Arrays.sort(c);
            return (n & 1) == 1 ? c[n / 2] : 0.5 * (c[n / 2 - 1] + c[n / 2]);
        }

        double score(double[] qin, boolean relax) {
            double[] q = orderD(qin);
            if (!isQuad(q)) return -1;
            // 角点不能离画面太远
            for (int i = 0; i < 4; i++) {
                double x = q[2 * i], y = q[2 * i + 1];
                if (x < -0.40 * w || x > 1.40 * w || y < -0.40 * h || y > 1.40 * h) return -1;
            }
            double areaFull = polyArea(q);
            double visArea = clipArea(q, w, h);
            if (areaFull <= 0 || visArea / areaFull < 0.45) return -1;
            if (visArea < imgArea * 0.04) return -1;
            double areaS = Math.min(1.0, visArea / (0.35 * imgArea));

            // 几何
            double angSum = 0;
            for (int i = 0; i < 4; i++) {
                double ax = q[2 * i], ay = q[2 * i + 1];
                double bx = q[2 * ((i + 1) % 4)], by = q[2 * ((i + 1) % 4) + 1];
                double cx = q[2 * ((i + 2) % 4)], cy = q[2 * ((i + 2) % 4) + 1];
                double v1x = ax - bx, v1y = ay - by, v2x = cx - bx, v2y = cy - by;
                double l1 = Math.hypot(v1x, v1y), l2 = Math.hypot(v2x, v2y);
                if (l1 < 1e-6 || l2 < 1e-6) return -1;
                double cosv = Math.abs((v1x * v2x + v1y * v2y) / (l1 * l2));
                double dev = Math.abs(90.0 - Math.toDegrees(Math.acos(Math.min(1.0, cosv))));
                angSum += Math.max(0.0, 1.0 - dev / 38.0);
            }
            double angS = angSum / 4.0;
            double[] ls = new double[4];
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                ls[i] = Math.hypot(q[2 * j] - q[2 * i], q[2 * j + 1] - q[2 * i + 1]);
            }
            double sideS = 0.5 * (Math.min(ls[0], ls[2]) / (Math.max(ls[0], ls[2]) + 1e-6)
                    + Math.min(ls[1], ls[3]) / (Math.max(ls[1], ls[3]) + 1e-6));
            double rectArea = ((ls[0] + ls[2]) * 0.5) * ((ls[1] + ls[3]) * 0.5);
            double rectS = Math.min(1.0, areaFull / (rectArea + 1e-6));
            double geoS = 0.5 * angS + 0.25 * Math.max(0.0, (sideS - 0.35) / 0.65) + 0.25 * rectS;

            // 边支撑
            final int K = 40;
            double[] supArr = new double[4];
            double supMin = 1.0;
            int judged = 0;
            for (int i = 0; i < 4; i++) {
                double x0 = q[2 * i], y0 = q[2 * i + 1];
                double x1 = q[2 * ((i + 1) % 4)], y1 = q[2 * ((i + 1) % 4) + 1];
                double dx = x1 - x0, dy = y1 - y0;
                double L = Math.hypot(dx, dy) + 1e-6;
                double ux = dx / L, uy = dy / L;
                double nx = -uy, ny = ux;
                int insideCnt = 0, okCnt = 0;
                for (int k = 0; k < K; k++) {
                    double t = 0.04 + (0.96 - 0.04) * k / (K - 1.0);
                    double xs = x0 + dx * t, ys = y0 + dy * t;
                    // 只评估“法向取样窗完整落在画面内”的点：贴画框的边（纸被截断处）没有可判定梯度，跳过整条边
                    if (xs < 3 || xs > w - 4 || ys < 3 || ys > h - 4) continue;
                    insideCnt++;
                    double bestG = 0;
                    for (int o = -2; o <= 2; o++) {
                        int sx = (int) Math.round(xs + nx * o), sy = (int) Math.round(ys + ny * o);
                        if (sx < 0) sx = 0; else if (sx >= w) sx = w - 1;
                        if (sy < 0) sy = 0; else if (sy >= h) sy = h - 1;
                        int idx = sy * w + sx;
                        double gn = Math.abs(gxA[idx] * nx + gyA[idx] * ny);
                        if (gn > bestG) bestG = gn;
                    }
                    if (bestG > 12.0) okCnt++;
                }
                if (insideCnt < 8) continue;
                double sup = okCnt / (double) insideCnt;
                supArr[judged++] = sup;
                if (sup < supMin) supMin = sup;
            }
            if (judged < 2) return -1;
            double edgeMin, edgeMean;
            if (supMin < 0.35) {
                // 纸被画框截断时，候选四边形有一条“弦边”（沿边框斜接出画），支撑天然弱。
                // 仅对纸掩膜来源放行：另 >=2 条边强支撑（>=0.55）即可，edge 用强边算。
                int strongCnt = 0;
                double sSum = 0, sMin = 1.0;
                for (int j = 0; j < judged; j++) {
                    if (supArr[j] >= 0.55) { strongCnt++; sSum += supArr[j]; if (supArr[j] < sMin) sMin = supArr[j]; }
                }
                if (!(relax && strongCnt >= 2 && supMin >= 0.05)) return -1;
                edgeMin = sMin; edgeMean = sSum / strongCnt;
            } else {
                double sSum = 0;
                for (int j = 0; j < judged; j++) sSum += supArr[j];
                edgeMin = supMin; edgeMean = sSum / judged;
            }
            // 近乎整幅画框的候选必须有 >=3 条真实边支撑：防止贴着画面边框的伪框（边在边框上被跳过）拿高分
            if (visArea > 0.88 * imgArea && judged < 3) return -1;
            double edgeS = 0.55 * edgeMin + 0.45 * edgeMean;

            // 内外对比
            mask.setTo(new Scalar(0));
            MatOfPoint mp = new MatOfPoint(new Point[]{
                    new Point(q[0], q[1]), new Point(q[2], q[3]),
                    new Point(q[4], q[5]), new Point(q[6], q[7])});
            Imgproc.fillPoly(mask, java.util.Collections.singletonList(mp), new Scalar(255));
            mp.release();
            Imgproc.erode(mask, er, k11);
            Imgproc.dilate(mask, di, k17);
            Core.subtract(di, mask, ring);
            if (Core.countNonZero(er) == 0 || Core.countNonZero(ring) == 0) return -1;
            double vin = Core.mean(V8, er).val[0], vout = Core.mean(V8, ring).val[0];
            double sin = Core.mean(S8, er).val[0], sout = Core.mean(S8, ring).val[0];
            double conS = Math.max(0.0, Math.min(1.0, 0.5 + (vin - vout) / 90.0 + (sout - sin) / 110.0));

            double vis = visArea / areaFull;
            double visS = Math.min(1.0, vis / 0.85);
            double sc = 0.24 * areaS + 0.22 * geoS + 0.30 * edgeS + 0.24 * conS;
            // v4.3：内域同质性系数（抑制“抓一大片杂物当文档”，保留小目标书本/日历）
            double hom = quadHom(q);
            double homS = Math.max(0.0, Math.min(1.0, (hom - 0.65) / 0.30));
            sc *= (0.45 + 0.55 * homS) * (0.90 + 0.10 * visS);
            iArea = areaS; iGeo = geoS; iEdge = edgeS; iCon = conS;
            iWhite = quadWhite(q);
            return sc;
        }
    }

    // ================= 候选生成 =================

    static void convex4FromContour(MatOfPoint c, double[] epsList, String src, List<Cand> out) {
        MatOfPoint2f c2 = new MatOfPoint2f(c.toArray());
        double peri = Imgproc.arcLength(c2, true);
        for (double er : epsList) {
            MatOfPoint2f ap = new MatOfPoint2f();
            Imgproc.approxPolyDP(c2, ap, Math.max(1.0, er * peri), true);
            Point[] p = ap.toArray();
            ap.release();
            if (p.length == 4) {
                double[] q = orderD(toD(p));
                if (isQuad(q)) out.add(new Cand(q, c, src));
            }
        }
        c2.release();
    }

    static void convex4FromPoints(Point[] pts, double[] epsList, MatOfPoint c, String src, List<Cand> out) {
        MatOfPoint2f c2 = new MatOfPoint2f(pts);
        double peri = Imgproc.arcLength(c2, true);
        for (double er : epsList) {
            MatOfPoint2f ap = new MatOfPoint2f();
            Imgproc.approxPolyDP(c2, ap, Math.max(1.0, er * peri), true);
            Point[] p = ap.toArray();
            ap.release();
            if (p.length == 4) {
                double[] q = orderD(toD(p));
                if (isQuad(q)) out.add(new Cand(q, c, src));
            }
        }
        c2.release();
    }

    /** 被边框截断的轮廓 → 四边形：落在同一条画面边上的多个顶点合并成两个端点。 */
    static void borderQuads(Point[] hull, int w, int h, double[] epsList, MatOfPoint c, String src, List<Cand> out) {
        MatOfPoint2f c2 = new MatOfPoint2f(hull);
        double peri = Imgproc.arcLength(c2, true);
        final double tol = 3.0;
        for (double er : epsList) {
            MatOfPoint2f ap = new MatOfPoint2f();
            Imgproc.approxPolyDP(c2, ap, Math.max(2.0, er * peri), true);
            Point[] p = ap.toArray();
            ap.release();
            if (p.length < 3) continue;
            List<Point> keep = new ArrayList<>(Arrays.asList(p));
            for (int side = 0; side < 4; side++) {
                List<Integer> on = new ArrayList<>();
                for (int i = 0; i < keep.size(); i++) {
                    Point pt = keep.get(i);
                    boolean hit;
                    if (side == 0) hit = Math.abs(pt.x) <= tol;
                    else if (side == 1) hit = Math.abs(pt.x - (w - 1)) <= tol;
                    else if (side == 2) hit = Math.abs(pt.y) <= tol;
                    else hit = Math.abs(pt.y - (h - 1)) <= tol;
                    if (hit) on.add(i);
                }
                if (on.size() > 2) {
                    final int sd = side;
                    on.sort((a, b) -> {
                        Point pa = keep.get(a), pb = keep.get(b);
                        double va = sd < 2 ? pa.y : pa.x;
                        double vb = sd < 2 ? pb.y : pb.x;
                        return Double.compare(va, vb);
                    });
                    // 去掉中间的
                    List<Integer> drop = new ArrayList<>(on.subList(1, on.size() - 1));
                    drop.sort((a, b) -> Integer.compare(b, a));
                    for (int di : drop) keep.remove(di);
                }
            }
            if (keep.size() == 4) {
                double[] q = orderD(toD(keep.toArray(new Point[0])));
                if (isQuad(q)) out.add(new Cand(q, c, src));
            }
        }
        c2.release();
    }

    static Point[] convexHullPoints(MatOfPoint c) {
        Point[] pts = c.toArray();
        MatOfPoint mp = new MatOfPoint(pts);
        MatOfInt hi = new MatOfInt();
        Imgproc.convexHull(mp, hi);
        int[] idx = hi.toArray();
        Point[] out = new Point[idx.length];
        for (int i = 0; i < idx.length; i++) out[i] = pts[idx[i]];
        mp.release();
        hi.release();
        return out;
    }

    static boolean touchBorder(MatOfPoint c, int w, int h) {
        for (Point p : c.toArray()) {
            if (p.x <= 2 || p.x >= w - 3 || p.y <= 2 || p.y >= h - 3) return true;
        }
        return false;
    }

    // ================= 直线四线组合 =================

    static final class Line {
        double th, rho, len;
        List<double[]> iv = new ArrayList<>();
    }

    static List<double[]> lineQuads(Mat edge, int w, int h, double imgArea) {
        return lineQuads(buildLines(edge, w, h), w, h, imgArea);
    }

    /** HoughLinesP → 归并共线线段 → 直线表（含支撑区间 iv），供四线组合与两线+边框共用。 */
    static List<Line> buildLines(Mat edge, int w, int h) {
        double minDim = Math.min(w, h);
        double diag = Math.hypot(w, h);
        Mat hlines = new Mat();
        Imgproc.HoughLinesP(edge, hlines, 1, Math.PI / 360,
                (int) Math.max(30, 0.035 * minDim), 0.08 * minDim, Math.max(6, minDim / 60));
        int ns = hlines.rows();
        if (ns < 4) { hlines.release(); return new ArrayList<>(); }
        double[][] segs = new double[ns][4];
        int[] tmp = new int[4];
        for (int i = 0; i < ns; i++) {
            hlines.get(i, 0, tmp);
            segs[i][0] = tmp[0]; segs[i][1] = tmp[1]; segs[i][2] = tmp[2]; segs[i][3] = tmp[3];
        }
        hlines.release();

        // 归并共线线段
        List<double[]> items = new ArrayList<>(); // th,rho,len,x1,y1,x2,y2
        for (double[] s : segs) {
            double dx = s[2] - s[0], dy = s[3] - s[1];
            double L = Math.hypot(dx, dy);
            if (L < 4) continue;
            double th = ((Math.atan2(dy, dx) % Math.PI) + Math.PI) % Math.PI;
            double nx = -Math.sin(th), ny = Math.cos(th);
            double rho = nx * s[0] + ny * s[1];
            items.add(new double[]{th, rho, L, s[0], s[1], s[2], s[3]});
        }
        items.sort((a, b) -> Double.compare(b[2], a[2]));
        List<double[]> clusters = new ArrayList<>(); // th, rho, totLen, [segments...] -> keep separate list
        List<List<double[]>> clusterSegs = new ArrayList<>();
        for (double[] it : items) {
            double th = it[0], rho = it[1], L = it[2];
            boolean placed = false;
            for (int ci = 0; ci < clusters.size(); ci++) {
                double[] c = clusters.get(ci);
                double diff = Math.abs(th - c[0]);
                double dth = Math.min(diff, Math.PI - diff);
                if (dth > Math.toRadians(2.5)) continue;
                double rhoCmp = diff > Math.PI / 2 ? -rho : rho;
                if (Math.abs(rhoCmp - c[1]) > 6.0) continue;
                double tot = c[2];
                double nth = c[0];
                if (diff <= Math.PI / 2) nth = c[0] + (th - c[0]) * L / (tot + L);
                else {
                    double adj = th > c[0] ? th - Math.PI : th + Math.PI;
                    nth = c[0] + (adj - c[0]) * L / (tot + L);
                }
                c[0] = nth;
                c[1] = (c[1] * tot + rhoCmp * L) / (tot + L);
                c[2] = tot + L;
                clusterSegs.get(ci).add(it);
                placed = true;
                break;
            }
            if (!placed) {
                clusters.add(new double[]{th, rho, L});
                List<double[]> l = new ArrayList<>();
                l.add(it);
                clusterSegs.add(l);
            }
        }
        List<Line> lines = new ArrayList<>();
        for (int ci = 0; ci < clusters.size(); ci++) {
            double[] c = clusters.get(ci);
            Line ln = new Line();
            ln.th = ((c[0] % Math.PI) + Math.PI) % Math.PI;
            ln.rho = c[1];
            ln.len = c[2];
            if (ln.len < 0.10 * diag) continue;
            double ux = Math.cos(ln.th), uy = Math.sin(ln.th);
            List<double[]> iv = new ArrayList<>();
            for (double[] s : clusterSegs.get(ci)) {
                double t1 = ux * s[3] + uy * s[4], t2 = ux * s[5] + uy * s[6];
                iv.add(new double[]{Math.min(t1, t2), Math.max(t1, t2)});
            }
            iv.sort((a, b) -> Double.compare(a[0], b[0]));
            List<double[]> merged = new ArrayList<>();
            for (double[] seg : iv) {
                if (!merged.isEmpty() && seg[0] <= merged.get(merged.size() - 1)[1] + 1e-6) {
                    merged.get(merged.size() - 1)[1] = Math.max(merged.get(merged.size() - 1)[1], seg[1]);
                } else merged.add(new double[]{seg[0], seg[1]});
            }
            ln.iv = merged;
            lines.add(ln);
        }
        lines.sort((a, b) -> Double.compare(b.len, a.len));
        return lines;
    }

    static List<double[]> lineQuads(List<Line> linesIn, int w, int h, double imgArea) {
        List<double[]> result = new ArrayList<>();
        double diag = Math.hypot(w, h);
        if (linesIn.size() < 4) return result;
        List<Line> lines = new ArrayList<>(linesIn);
        int nl = Math.min(LINE_MAX, lines.size());
        double slack = 0.03 * diag;

        // 交点表
        double[][][] inter = new double[nl][nl][];
        for (int i = 0; i < nl; i++) {
            for (int j = i + 1; j < nl; j++) {
                double d = Math.abs(lines.get(i).th - lines.get(j).th);
                d = Math.min(d, Math.PI - d);
                if (d < Math.toRadians(8) || d > Math.toRadians(172)) continue;
                double[] p = intersect(lines.get(i), lines.get(j));
                if (p == null) continue;
                if (p[0] < -0.4 * w || p[0] > 1.4 * w || p[1] < -0.4 * h || p[1] > 1.4 * h) continue;
                inter[i][j] = inter[j][i] = p;
            }
        }
        for (int a = 0; a < nl; a++) {
            for (int b = a + 1; b < nl; b++) {
                for (int c = b + 1; c < nl; c++) {
                    for (int d = c + 1; d < nl; d++) {
                        int[][] cyc = {{a, b, c, d}, {a, b, d, c}, {a, c, b, d}};
                        for (int[] cy : cyc) {
                            double[][] ps = new double[4][];
                            ps[0] = inter[cy[0]][cy[1]];
                            ps[1] = inter[cy[1]][cy[2]];
                            ps[2] = inter[cy[2]][cy[3]];
                            ps[3] = inter[cy[3]][cy[0]];
                            if (ps[0] == null || ps[1] == null || ps[2] == null || ps[3] == null) continue;
                            double[] flat = {ps[0][0], ps[0][1], ps[1][0], ps[1][1], ps[2][0], ps[2][1], ps[3][0], ps[3][1]};
                            double[] q = orderD(flat);
                            if (!isQuad(q)) continue;
                            if (clipArea(q, w, h) < imgArea * 0.05) continue;
                            boolean ok = true;
                            for (int e = 0; e < 4; e++) {
                                double px = q[2 * e], py = q[2 * e + 1];
                                double qx = q[2 * ((e + 1) % 4)], qy = q[2 * ((e + 1) % 4) + 1];
                                boolean cov = false;
                                for (int li : cy) {
                                    if (spanOk(lines.get(li), px, py, qx, qy, slack, w, h, diag)) { cov = true; break; }
                                }
                                if (!cov) { ok = false; break; }
                            }
                            if (!ok) continue;
                            result.add(q);
                        }
                    }
                }
            }
        }
        return result;
    }

    static double[] intersect(Line l1, Line l2) {
        double x1 = -Math.sin(l1.th) * l1.rho, y1 = Math.cos(l1.th) * l1.rho;
        double dx1 = Math.cos(l1.th), dy1 = Math.sin(l1.th);
        double x2 = -Math.sin(l2.th) * l2.rho, y2 = Math.cos(l2.th) * l2.rho;
        double dx2 = Math.cos(l2.th), dy2 = Math.sin(l2.th);
        double den = dx1 * dy2 - dy1 * dx2;
        if (Math.abs(den) < 1e-6) return null;
        double t = ((x2 - x1) * dy2 - (y2 - y1) * dx2) / den;
        return new double[]{x1 + t * dx1, y1 + t * dy1};
    }

    /**
     * 两线 + 画面边框构造"纸被截断"候选（来源 lcut）：纸大半出画、画面里只剩两条
     * 真实边（一长一短或两条长边）时，四线组合法无法构造真值框（截断的弦边没有直线
     * 支持）。用两条不平行检测线作为纸的真实边，与画面两条边框组合成四边形，枚举全部
     * 边框组合。两条真实边的可见段必须有支撑区间覆盖（弦边沿边框走，不需要支持）。
     */
    static List<double[]> cutQuads(List<Line> linesIn, int w, int h, double imgArea) {
        List<double[]> out = new ArrayList<>();
        if (linesIn.size() < 2) return out;
        List<Line> lines = new ArrayList<>(linesIn);
        lines.sort((a, b) -> Double.compare(b.len, a.len));
        int n = Math.min(LINE_MAX, lines.size());
        double diag = Math.hypot(w, h);
        double slack = 0.03 * diag;
        // 画面 4 条边框（点向式 th/rho；th=90° 时法向 n=(-1,0)，n·p=-x，故 x=w 的 rho=-w）
        Line bx0 = new Line(); bx0.th = Math.PI / 2; bx0.rho = 0.0; bx0.len = diag;
        Line bx1 = new Line(); bx1.th = Math.PI / 2; bx1.rho = -(double) w; bx1.len = diag;
        Line by0 = new Line(); by0.th = 0.0; by0.rho = 0.0; by0.len = diag;
        Line by1 = new Line(); by1.th = 0.0; by1.rho = (double) h; by1.len = diag;
        Line[] borders = {bx0, bx1, by0, by1};
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double dth = Math.abs(lines.get(i).th - lines.get(j).th);
                dth = Math.min(dth, Math.PI - dth);
                if (dth < Math.toRadians(20) || dth > Math.toRadians(160)) continue;
                double[] C = intersect(lines.get(i), lines.get(j));
                if (C == null) continue;
                if (C[0] < -0.25 * w || C[0] > 1.25 * w || C[1] < -0.25 * h || C[1] > 1.25 * h) continue;
                for (int b1 = 0; b1 < 4; b1++) {
                    for (int b2 = b1 + 1; b2 < 4; b2++) {
                        double[] PB = intersect(borders[b1], borders[b2]);
                        if (PB == null) continue;
                        // 两种接法：l0 连 b1 / l1 连 b2，以及反过来
                        int[][] pairs = {{i, j}, {j, i}};
                        for (int[] pr : pairs) {
                            Line l0 = lines.get(pr[0]), l1 = lines.get(pr[1]);
                            double[] P1 = intersect(l0, borders[b1]);
                            double[] P2 = intersect(l1, borders[b2]);
                            if (P1 == null || P2 == null) continue;
                            double[] flat = {C[0], C[1], P1[0], P1[1], PB[0], PB[1], P2[0], P2[1]};
                            double[] q = orderD(flat);
                            if (!isQuad(q)) continue;
                            if (clipArea(q, w, h) < imgArea * 0.05) continue;
                            // 两条真实边：四边形中各找一条与该线共线的边，可见段须有支撑覆盖
                            int ok = 0;
                            for (Line ln : new Line[]{lines.get(i), lines.get(j)}) {
                                boolean hit = false;
                                for (int e = 0; e < 4 && !hit; e++) {
                                    double px = q[2 * e], py = q[2 * e + 1];
                                    double qx = q[2 * ((e + 1) % 4)], qy = q[2 * ((e + 1) % 4) + 1];
                                    double mx = (px + qx) / 2, my = (py + qy) / 2;
                                    double nx = -Math.sin(ln.th), ny = Math.cos(ln.th);
                                    if (Math.abs(nx * mx + ny * my - ln.rho) < slack * 1.5
                                            && spanOk(ln, px, py, qx, qy, slack, w, h, diag)) {
                                        hit = true;
                                    }
                                }
                                if (hit) ok++;
                            }
                            if (ok < 2) continue;
                            out.add(q);
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * 候选 q 的第 edgeIdx 条边（应为弦边）内侧 4~10px 带内的纸掩膜密度；返回 -1 表示
     * 掩膜不可用。掩膜按 Python 原型的环绕语义独立重算（paper | ws）。
     */
    static double chordBandMaskDensity(double[] q, int edgeIdx, Mat gray, float[] V, float[] S, int w, int h) {
        double[] qq = orderD(q);
        double p0x = qq[2 * edgeIdx], p0y = qq[2 * edgeIdx + 1];
        double p1x = qq[2 * ((edgeIdx + 1) % 4)], p1y = qq[2 * ((edgeIdx + 1) % 4) + 1];
        double dx = p1x - p0x, dy = p1y - p0y;
        double L = Math.hypot(dx, dy) + 1e-6;
        double ux = dx / L, uy = dy / L;
        double nx = -uy, ny = ux;
        double cx = 0, cy = 0;
        for (int i = 0; i < 4; i++) { cx += qq[2 * i]; cy += qq[2 * i + 1]; }
        cx /= 4.0; cy /= 4.0;
        double mx = (p0x + p1x) / 2, my = (p0y + p1y) / 2;
        if ((cx - mx) * nx + (cy - my) * ny < 0) { nx = -nx; ny = -ny; }

        int n = w * h;
        // paper 掩膜
        Mat v8 = new Mat(h, w, CvType.CV_8UC1);
        byte[] vb = new byte[n];
        for (int i = 0; i < n; i++) vb[i] = (byte) Math.max(0, Math.min(255, Math.round(V[i])));
        v8.put(0, 0, vb);
        Mat gV = new Mat();
        Imgproc.GaussianBlur(v8, gV, new Size(0, 0), 3);
        double vOtsu = Imgproc.threshold(gV, gV, 0, 255,
                Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);
        double vthr = Math.min(250.0, vOtsu * 0.92);
        byte[] paperM = new byte[n];
        for (int i = 0; i < n; i++) {
            paperM[i] = (byte) ((V[i] > vthr && S[i] < 90) ? 255 : 0);
        }
        Mat pm = new Mat(h, w, CvType.CV_8UC1);
        pm.put(0, 0, paperM);
        Mat k5 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(5, 5));
        Mat pm2 = new Mat();
        Imgproc.morphologyEx(pm, pm2, Imgproc.MORPH_OPEN, k5);
        // ws 掩膜：Python 的 (V-1.5S).astype(uint8) 是环绕语义，这里保持一致
        byte[] wsM = new byte[n];
        for (int i = 0; i < n; i++) {
            int v = Math.round(V[i] - 1.5f * S[i]);
            wsM[i] = (byte) (((v & 0xff) != 0) ? 255 : 0);
        }
        Mat wm = new Mat(h, w, CvType.CV_8UC1);
        wm.put(0, 0, wsM);
        Imgproc.GaussianBlur(wm, wm, new Size(0, 0), 2.5);
        double wsT = Imgproc.threshold(wm, wm, 0, 255,
                Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);
        byte[] wb2 = new byte[n];
        wm.get(0, 0, wb2);
        for (int i = 0; i < n; i++) {
            wsM[i] = (byte) (((wb2[i] & 0xff) > (int) wsT) ? 255 : 0);
        }
        wm.put(0, 0, wsM);
        Imgproc.morphologyEx(wm, wm, Imgproc.MORPH_OPEN, k5);
        Core.bitwise_or(pm2, wm, pm2);
        byte[] mask3 = new byte[n];
        pm2.get(0, 0, mask3);

        int tot = 0, hit = 0;
        for (double off = 4.0; off < 11.0; off += 1.5) {
            for (int k = 0; k < 24; k++) {
                double t = 0.05 + (0.95 - 0.05) * k / 23.0;
                double x = p0x + dx * t + nx * off;
                double y = p0y + dy * t + ny * off;
                int xi = (int) Math.round(Math.min(w - 1.0, Math.max(0.0, x)));
                int yi = (int) Math.round(Math.min(h - 1.0, Math.max(0.0, y)));
                tot++;
                if (mask3[yi * w + xi] != 0) hit++;
            }
        }
        k5.release(); pm.release(); pm2.release(); wm.release(); gV.release(); v8.release();
        return tot > 0 ? hit / (double) tot : -1;
    }

    /** 线段裁剪到 [0,w]x[0,h]，返回参数区间 {t0,t1}；完全在外返回 null。 */
    static double[] clipSegRect(double x0, double y0, double x1, double y1, int w, int h) {
        double dx = x1 - x0, dy = y1 - y0;
        double t0 = 0, t1 = 1;
        double[] pp = {-dx, dx, -dy, dy};
        double[] qq = {x0, w - x0, y0, h - y0};
        for (int i = 0; i < 4; i++) {
            double p = pp[i], q = qq[i];
            if (Math.abs(p) < 1e-9) {
                if (q < 0) return null;
                continue;
            }
            double t = q / p;
            if (p < 0) {
                if (t > t1) return null;
                if (t > t0) t0 = t;
            } else {
                if (t < t0) return null;
                if (t < t1) t1 = t;
            }
        }
        if (t0 >= t1) return null;
        return new double[]{t0, t1};
    }

    static boolean spanOk(Line ln, double px, double py, double qx, double qy, double slack, int w, int h, double diag) {
        double[] seg = clipSegRect(px, py, qx, qy, w, h);
        if (seg == null) return true;
        double dx = qx - px, dy = qy - py;
        double L = Math.hypot(dx, dy);
        if (L < 1e-6 || (seg[1] - seg[0]) * L < 0.04 * diag) return true;
        double ax = px + dx * seg[0], ay = py + dy * seg[0];
        double bx = px + dx * seg[1], by = py + dy * seg[1];
        double ux = Math.cos(ln.th), uy = Math.sin(ln.th);
        double a0 = ux * ax + uy * ay, a1 = ux * bx + uy * by;
        double lo = Math.min(a0, a1), hi = Math.max(a0, a1);
        if (hi - lo < 1e-6) return false;
        double cov = 0;
        for (double[] iv : ln.iv) {
            double a2 = Math.max(iv[0] - slack, lo), b2 = Math.min(iv[1] + slack, hi);
            if (b2 > a2) cov += b2 - a2;
        }
        return cov / (hi - lo) >= 0.6;
    }

    /** 纯几何廉价预评分（不做形态学/采样），用于直线候选裁剪。 */
    static double geomScore(double[] q, int w, int h, double imgArea) {
        double areaFull = polyArea(q);
        double va = clipArea(q, w, h);
        if (va < imgArea * 0.05) return -1;
        if (areaFull <= 0 || va / areaFull < 0.45) return -1;
        double angSum = 0;
        for (int i = 0; i < 4; i++) {
            double ax = q[2 * i], ay = q[2 * i + 1];
            double bx = q[2 * ((i + 1) % 4)], by = q[2 * ((i + 1) % 4) + 1];
            double cx = q[2 * ((i + 2) % 4)], cy = q[2 * ((i + 2) % 4) + 1];
            double v1x = ax - bx, v1y = ay - by, v2x = cx - bx, v2y = cy - by;
            double l1 = Math.hypot(v1x, v1y), l2 = Math.hypot(v2x, v2y);
            if (l1 < 1e-6 || l2 < 1e-6) return -1;
            double cosv = Math.abs((v1x * v2x + v1y * v2y) / (l1 * l2));
            double dev = Math.abs(90.0 - Math.toDegrees(Math.acos(Math.min(1.0, cosv))));
            angSum += Math.max(0.0, 1.0 - dev / 40.0);
        }
        double[] ls = new double[4];
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            ls[i] = Math.hypot(q[2 * j] - q[2 * i], q[2 * j + 1] - q[2 * i + 1]);
        }
        double sideS = 0.5 * (Math.min(ls[0], ls[2]) / (Math.max(ls[0], ls[2]) + 1e-6)
                + Math.min(ls[1], ls[3]) / (Math.max(ls[1], ls[3]) + 1e-6));
        if (Math.min(sideS, 1.0) < 0.3) return -1;
        return 0.45 * (angSum / 4.0) + 0.35 * sideS + 0.20 * Math.min(1.0, va / (0.35 * imgArea));
    }

    // ================= 兜底 / 细化 =================

    static double[] minRectFallback(Mat paper, int w, int h, double imgArea) {
        List<MatOfPoint> cnts = new ArrayList<>();
        Mat hier = new Mat();
        Imgproc.findContours(paper, cnts, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
        hier.release();
        cnts.sort((a, b) -> Double.compare(Imgproc.contourArea(b, false), Imgproc.contourArea(a, false)));
        for (int k = 0; k < Math.min(2, cnts.size()); k++) {
            MatOfPoint c = cnts.get(k);
            double a = Imgproc.contourArea(c, false);
            if (a < imgArea * 0.08) continue;
            MatOfPoint2f c2 = new MatOfPoint2f(c.toArray());
            RotatedRect rr = Imgproc.minAreaRect(c2);
            c2.release();
            double rw = rr.size.width, rh = rr.size.height;
            if (rw * rh <= 0 || Math.min(rw, rh) / Math.max(rw, rh) < 0.25) continue;
            if (a / (rw * rh) < 0.80) continue;
            Point[] bp = new Point[4];
            rr.points(bp);
            double[] q = orderD(toD(bp));
            // 规范成上边较短的方向
            double top = Math.hypot(q[2] - q[0], q[3] - q[1]);
            double left = Math.hypot(q[6] - q[0], q[7] - q[1]);
            if (top > left) {
                q = orderD(new double[]{q[2], q[3], q[4], q[5], q[6], q[7], q[0], q[1]});
            }
            return q;
        }
        return null;
    }

    /** 用轮廓点对四边分别拟合直线，再求相邻直线交点（比 approxPolyDP 精确）。 */
    static double[] lineFitQuad(MatOfPoint c, double[] qin, int w, int h) {
        double[] q = orderD(qin);
        Point[] pa = c.toArray();
        if (pa.length < 20) return null;
        int m = pa.length;
        double[] px = new double[m], py = new double[m];
        for (int i = 0; i < m; i++) { px[i] = pa[i].x; py[i] = pa[i].y; }
        double[][] lines = new double[4][3]; // nx, ny, c
        for (int i = 0; i < 4; i++) {
            double ax = q[2 * i], ay = q[2 * i + 1];
            double bx = q[2 * ((i + 1) % 4)], by = q[2 * ((i + 1) % 4) + 1];
            double dx = bx - ax, dy = by - ay;
            double L = Math.hypot(dx, dy) + 1e-6;
            double ux = dx / L, uy = dy / L;
            double nx = -uy, ny = ux;
            double tol = Math.max(2.5, 0.022 * L);
            double[] selD = new double[m];
            int cnt = 0;
            for (int k = 0; k < m; k++) {
                double rx = px[k] - ax, ry = py[k] - ay;
                double t = rx * ux + ry * uy;
                double dist = Math.abs(rx * nx + ry * ny);
                if (dist < tol && t > -0.08 * L && t < 1.08 * L) {
                    selD[cnt] = dist;
                    cnt++;
                }
            }
            if (cnt < 12) return null;
            double[] ds = Arrays.copyOf(selD, cnt);
            Arrays.sort(ds);
            double thr = ds[(int) Math.floor(0.6 * (cnt - 1))] + 1e-6;
            // 取离边最近的 60% 点做 PCA 直线拟合
            double sumT = 0, sumX = 0, sumY = 0;
            int use = 0;
            for (int k = 0; k < m; k++) {
                double rx = px[k] - ax, ry = py[k] - ay;
                double t = rx * ux + ry * uy;
                double dist = Math.abs(rx * nx + ry * ny);
                if (dist < tol && dist <= thr && t > -0.08 * L && t < 1.08 * L) {
                    sumX += px[k]; sumY += py[k];
                    use++;
                }
            }
            if (use < 8) return null;
            double mx = sumX / use, my = sumY / use;
            double sxx = 0, sxy = 0, syy = 0;
            for (int k = 0; k < m; k++) {
                double rx = px[k] - ax, ry = py[k] - ay;
                double t = rx * ux + ry * uy;
                double dist = Math.abs(rx * nx + ry * ny);
                if (dist < tol && dist <= thr && t > -0.08 * L && t < 1.08 * L) {
                    double ddx = px[k] - mx, ddy = py[k] - my;
                    sxx += ddx * ddx; sxy += ddx * ddy; syy += ddy * ddy;
                }
            }
            // 主方向 = 协方差最大特征向量
            double theta = 0.5 * Math.atan2(2 * sxy, sxx - syy);
            double vx = Math.cos(theta), vy = Math.sin(theta);
            double lx = -vy, ly = vx;           // 法向
            double cval = lx * mx + ly * my;
            lines[i][0] = lx; lines[i][1] = ly; lines[i][2] = cval;
        }
        double[] out = new double[8];
        for (int i = 0; i < 4; i++) {
            double[] l1 = lines[(i + 3) % 4], l2 = lines[i];
            double det = l1[0] * l2[1] - l1[1] * l2[0];
            if (Math.abs(det) < 1e-6) return null;
            double x = (l1[2] * l2[1] - l2[2] * l1[1]) / det;
            double y = (l1[0] * l2[2] - l2[0] * l1[2]) / det;
            out[2 * i] = x; out[2 * i + 1] = y;
            if (Math.hypot(x - q[2 * i], y - q[2 * i + 1]) > 0.06 * Math.max(w, h)) return null;
        }
        if (!isQuad(out)) return null;
        return orderD(out);
    }

    /** cornerSubPix 亚像素细化：只动画面内的角点，夹到离边 8px，位移过大则保留原值。 */
    static double[] subPix(Mat gray, double[] qin, int w, int h) {
        double[] q = orderD(qin);
        try {
            Point[] input = new Point[4];
            for (int i = 0; i < 4; i++) {
                input[i] = new Point(
                        Math.max(8, Math.min(w - 9, q[2 * i])),
                        Math.max(8, Math.min(h - 9, q[2 * i + 1])));
            }
            MatOfPoint2f corners = new MatOfPoint2f(input);
            Imgproc.cornerSubPix(gray, corners, new Size(5, 5), new Size(-1, -1),
                    new org.opencv.core.TermCriteria(org.opencv.core.TermCriteria.EPS
                            + org.opencv.core.TermCriteria.COUNT, 15, 0.05));
            Point[] p = corners.toArray();
            corners.release();
            double[] out = new double[8];
            for (int i = 0; i < 4; i++) {
                double ox = q[2 * i], oy = q[2 * i + 1];
                boolean outer = (ox < 4 || ox > w - 5 || oy < 4 || oy > h - 5);
                if (!outer && Math.hypot(p[i].x - ox, p[i].y - oy) < 0.015 * Math.max(w, h)) {
                    out[2 * i] = p[i].x; out[2 * i + 1] = p[i].y;
                } else {
                    out[2 * i] = ox; out[2 * i + 1] = oy;
                }
            }
            double[] q2 = orderD(out);
            if (isQuad(q2)) return q2;
        } catch (Throwable ignored) { }
        return q;
    }

    // ================= FairScan Hybrid（v2.5） =================

    /**
     * 无监督几何判据：掩膜凸性 ≥0.95、凸包近似 ≤4 顶点、CV 框与掩膜 IoU <0.90
     * 时，认为 FairScan 抓到了 CV 漏掉的真截断纸，采用掩膜拟合四边形；否则保持 CV。
     * 真实照片 val 44%→55%（合成红线 gt80 78/80、gt_cut 25/30 不回退），与置信度无关。
     */
    static double[] hybridQuad(Mat im, double[] cvq, int w, int h) {
        return hybridQuad(im, cvq, w, h, 0.95);
    }

    /** convMin：掩膜凸性下限。静态图用 0.95；预览兜底（CV 只给出整幅大框时）放宽到 0.90。 */
    static double[] hybridQuad(Mat im, double[] cvq, int w, int h, double convMin) {
        return hybridQuad(im, cvq, w, h, convMin, true, false);
    }

    /** bigFrame：预览 CV 框是否为「整幅贴边大框」；allowFlip：预览是否允许 v3.1.2 翻页门控。静态路径两者保持旧行为。 */
    static double[] hybridQuad(Mat im, double[] cvq, int w, int h, double convMin,
                               boolean bigFrame, boolean allowFlip) {
        Mat mask = FairScanEngine.get().predictMask(im);
        if (mask == null) return null;
        try {
            List<MatOfPoint> cnts = new ArrayList<>();
            Mat hier = new Mat();
            Imgproc.findContours(mask, cnts, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            hier.release();
            if (cnts.isEmpty()) return null;
            MatOfPoint cnt = null;
            double bestA = -1;
            for (MatOfPoint c : cnts) {
                double a = Imgproc.contourArea(c, false);
                if (a > bestA) { bestA = a; cnt = c; }
            }
            if (cnt == null || bestA < w * h * 0.04) return null;

            MatOfInt hi = new MatOfInt();
            Imgproc.convexHull(cnt, hi);
            Point[] cpa = cnt.toArray();
            int[] idx = hi.toArray();
            Point[] hpa = new Point[idx.length];
            for (int i = 0; i < idx.length; i++) hpa[i] = cpa[idx[i]];
            hi.release();
            MatOfPoint2f hull2 = new MatOfPoint2f(hpa);
            double ha = Imgproc.contourArea(hull2);
            double conv = Core.countNonZero(mask) / (ha + 1e-6);
            MatOfPoint2f apH = new MatOfPoint2f();
            Imgproc.approxPolyDP(hull2, apH, 0.02 * Imgproc.arcLength(hull2, true), true);
            int nv = apH.rows();
            apH.release();
            hull2.release();
            if (nv > 6) return null;

            Mat cvM = new Mat(h, w, CvType.CV_8UC1, new Scalar(0));
            double[] o = orderD(cvq);
            MatOfPoint cvp = new MatOfPoint(new Point[]{
                    new Point(Math.round(o[0]), Math.round(o[1])),
                    new Point(Math.round(o[2]), Math.round(o[3])),
                    new Point(Math.round(o[4]), Math.round(o[5])),
                    new Point(Math.round(o[6]), Math.round(o[7]))});
            Imgproc.fillConvexPoly(cvM, cvp, new Scalar(1));
            cvp.release();
            byte[] cb = new byte[w * h], mb = new byte[w * h];
            cvM.get(0, 0, cb);
            mask.get(0, 0, mb);
            cvM.release();
            int inter = 0, union = 0, mArea = 0, cvArea = 0;
            for (int i = 0; i < cb.length; i++) {
                boolean a = (cb[i] & 0xff) > 0, b = (mb[i] & 0xff) > 0;
                if (a) cvArea++;
                if (b) mArea++;
                if (a && b) inter++;
                if (a || b) union++;
            }
            double iou = union > 0 ? inter / (double) union : 0;
            double iouLim = (nv <= 4) ? 0.96 : 0.65;
            // v2.7 条件判据：conv>=convMin；nv<=4 用 iou<0.96，nv=5/6 要求 CV 与掩膜明显分歧 iou<0.65
            boolean oldOk = bigFrame && conv >= convMin && iou < iouLim;
            // v3.1.2 翻页连拍门控：CV 把「翻起的空白页 + 下方平铺页」并成一个梯形时，
            // 掩膜只覆盖其中一张大纸（凸四边形、IoU<0.90、面积占 CV 框 35%~90%、91%+ 被 CV 框包含）
            double areaRatio = cvArea > 0 ? mArea / (double) cvArea : 0;
            double contain = mArea > 0 ? inter / (double) mArea : 0;
            boolean flipOk = allowFlip && conv >= 0.95 && nv <= 4 && iou < 0.90
                    && areaRatio >= 0.35 && areaRatio <= 0.90 && contain >= 0.85;
            if (!oldOk && !flipOk) return null;
            double[] q = quadApprox(cnt, w, h);
            if (q == null) return null;
            // v3.1：暗物体修剪——框里混进大块深色异物（黑夹子、背包带、桌面暗角等）时，
            // 细化阶段对「框内暗物体像素」计惩罚，把越过纸边的那几个角收回来。
            Mat obj = objMask(im, mask, w, h);
            try {
                return refineQuadToMask(mask, obj, q, w, h);
            } finally {
                try { if (obj != null) obj.release(); } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            try { android.util.Log.e("DocDetector", "hybrid failed", t); } catch (Throwable ignored) { }
            return null;
        } finally {
            try { mask.release(); } catch (Throwable ignored) { }
        }
    }

    /** 暗物体掩码（长边 720 尺度）：灰度 < max(40, 0.38×白纸亮度 P75) → 5×5 开运算（去掉文字/表格细线）
     *  → 3×3 膨胀。只保留“成块的深色异物”。白纸亮度取自掩膜内灰度 75 分位。返回 null 表示不可用。 */
    static Mat objMask(Mat im, Mat mask, int w, int h) {
        if (im == null || im.empty() || mask == null || mask.empty()) return null;
        Mat small = null, sm = null, gray = null, bin = null;
        try {
            double scale = Math.min(1.0, 720.0 / Math.max(w, h));
            int dw = w, dh = h;
            Mat src = im, mk = mask;
            if (scale < 1.0) {
                dw = Math.max(1, (int) Math.round(w * scale));
                dh = Math.max(1, (int) Math.round(h * scale));
                small = new Mat();
                sm = new Mat();
                Imgproc.resize(im, small, new Size(dw, dh), 0, 0, Imgproc.INTER_AREA);
                Imgproc.resize(mask, sm, new Size(dw, dh), 0, 0, Imgproc.INTER_NEAREST);
                src = small;
                mk = sm;
            }
            gray = new Mat();
            if (src.channels() == 1) src.copyTo(gray);
            else Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY);
            // 掩膜内灰度直方图 → P75 白纸亮度
            byte[] gb = new byte[dw * dh], mb = new byte[dw * dh];
            gray.get(0, 0, gb);
            mk.get(0, 0, mb);
            int[] hist = new int[256];
            int n = 0;
            for (int i = 0; i < gb.length; i++) {
                if ((mb[i] & 0xff) > 0) { hist[gb[i] & 0xff]++; n++; }
            }
            double thr = 85.0;
            if (n > 0) {
                int acc = 0, target = (int) (0.75 * n), p75 = 200;
                for (int v = 0; v < 256; v++) { acc += hist[v]; if (acc >= target) { p75 = v; break; } }
                thr = Math.max(40.0, 0.38 * p75);
            }
            bin = new Mat();
            Imgproc.threshold(gray, bin, thr - 0.5, 255, Imgproc.THRESH_BINARY_INV);
            Mat k5 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(5, 5));
            Mat k3 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
            Imgproc.morphologyEx(bin, bin, Imgproc.MORPH_OPEN, k5);
            Imgproc.dilate(bin, bin, k3);
            k5.release();
            k3.release();
            Mat out = bin.clone();
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (small != null) small.release(); } catch (Throwable ignored) { }
            try { if (sm != null) sm.release(); } catch (Throwable ignored) { }
            try { if (gray != null) gray.release(); } catch (Throwable ignored) { }
            try { if (bin != null) bin.release(); } catch (Throwable ignored) { }
        }
    }

    /** 以「四边形与掩膜 IoU」为目标做四角坐标下降细化。
     *  全分辨率掩膜先降到长边 640 再优化，运算量降约 46 倍；
     *  实测真实 val 117 张 76.07% vs 全分辨率 75.21%，精度不降反升。
     *  v3.1：obj 非空且初始框内暗物体占比在 [0.3%,4%] 时，评分减去 γ·(框内暗物体/掩膜面积)（γ=2），
     *  用于修剪压在框边的深色异物；占比过大（暗背景/阴影纸）或过小（1~2 像素噪点）不加罚。 */
    static final double OBJ_GAMMA = 2.0;
    static final double OBJ_FRAC_MIN = 0.003;
    static final double OBJ_FRAC_MAX = 0.04;

    static double[] refineQuadToMask(Mat mask, double[] qin, int w, int h) {
        return refineQuadToMask(mask, null, qin, w, h);
    }

    static double[] refineQuadToMask(Mat mask, Mat obj, double[] qin, int w, int h) {
        double scale = Math.min(1.0, 640.0 / Math.max(w, h));
        if (scale >= 1.0) {
            double[] r = refineQuadAtScale(mask, obj, qin, w, h, 1.0);
            return r == null ? qin : r;
        }
        int dw = Math.max(1, (int) Math.round(w * scale));
        int dh = Math.max(1, (int) Math.round(h * scale));
        Mat small = new Mat(), sobj = null;
        try {
            Imgproc.resize(mask, small, new Size(dw, dh), 0, 0, Imgproc.INTER_NEAREST);
            if (obj != null) {
                sobj = new Mat();
                Imgproc.resize(obj, sobj, new Size(dw, dh), 0, 0, Imgproc.INTER_NEAREST);
            }
            double[] qs = new double[8];
            for (int i = 0; i < 8; i++) qs[i] = qin[i] * scale;
            double[] r = refineQuadAtScale(small, sobj, qs, dw, dh, scale);
            if (r == null) return qin;
            for (int i = 0; i < 8; i++) r[i] /= scale;
            return isQuad(r) ? orderD(r) : qin;
        } finally {
            try { small.release(); } catch (Throwable ignored) { }
            try { if (sobj != null) sobj.release(); } catch (Throwable ignored) { }
        }
    }

    private static double[] refineQuadAtScale(Mat mask, Mat obj, double[] qin, int w, int h, double scale) {
        double[] q = orderD(qin);
        Mat qm = new Mat(h, w, CvType.CV_8UC1, new Scalar(0));
        Mat inter = new Mat();
        try {
            double maskCount = Math.max(1.0, Core.countNonZero(mask));
            double gamma = 0.0;
            double best = quadMaskIou(q, mask, qm, inter);
            if (obj != null && obj.rows() == h && obj.cols() == w) {
                fillQ(q, qm);
                Core.bitwise_and(qm, obj, inter);
                double frac0 = Core.countNonZero(inter) / maskCount;
                if (frac0 >= OBJ_FRAC_MIN && frac0 <= OBJ_FRAC_MAX) gamma = OBJ_GAMMA;
            }
            if (gamma > 0) best = quadRefineScore(q, mask, qm, inter, obj, gamma, maskCount);
            int[] base = {8, 4, 2, 1};
            int[] steps = new int[4];
            for (int j = 0; j < 4; j++) steps[j] = Math.max(1, (int) Math.round(base[j] * scale));
            double lim = 0.035 * Math.max(w, h);
            for (int round = 0; round < 2; round++) {
                boolean improved = false;
                for (int i = 0; i < 4; i++) {
                    for (int st : steps) {
                        for (int k = 0; k < 4; k++) {
                            double dx = (k == 0) ? st : (k == 1) ? -st : 0;
                            double dy = (k == 2) ? st : (k == 3) ? -st : 0;
                            double[] q2 = q.clone();
                            q2[2 * i] += dx; q2[2 * i + 1] += dy;
                            if (Math.hypot(q2[2 * i] - qin[2 * i],
                                    q2[2 * i + 1] - qin[2 * i + 1]) > lim) continue;
                            double v = gamma > 0
                                    ? quadRefineScore(q2, mask, qm, inter, obj, gamma, maskCount)
                                    : quadMaskIou(q2, mask, qm, inter);
                            if (v > best + 1e-6) { best = v; q = q2; improved = true; }
                        }
                    }
                }
                if (!improved) break;
            }
            return isQuad(q) ? orderD(q) : null;
        } finally {
            try { qm.release(); } catch (Throwable ignored) { }
            try { inter.release(); } catch (Throwable ignored) { }
        }
    }

    private static void fillQ(double[] q, Mat qm) {
        qm.setTo(new Scalar(0));
        double[] o = orderD(q);
        MatOfPoint p = new MatOfPoint(new Point[]{
                new Point(Math.round(o[0]), Math.round(o[1])),
                new Point(Math.round(o[2]), Math.round(o[3])),
                new Point(Math.round(o[4]), Math.round(o[5])),
                new Point(Math.round(o[6]), Math.round(o[7]))});
        Imgproc.fillConvexPoly(qm, p, new Scalar(1));
        p.release();
    }

    /** 细化评分：IoU(框,掩膜) − γ·(框内暗物体像素 / 掩膜面积)。 */
    static double quadRefineScore(double[] q, Mat mask, Mat qm, Mat inter,
                                  Mat obj, double gamma, double maskCount) {
        fillQ(q, qm);
        Core.bitwise_and(qm, mask, inter);
        double a = Core.countNonZero(qm), b = Core.countNonZero(mask), c = Core.countNonZero(inter);
        double iou = c / (a + b - c + 1e-6);
        Core.bitwise_and(qm, obj, inter);
        return iou - gamma * Core.countNonZero(inter) / maskCount;
    }

    static double quadMaskIou(double[] q, Mat mask, Mat qm, Mat inter) {
        qm.setTo(new Scalar(0));
        double[] o = orderD(q);
        MatOfPoint p = new MatOfPoint(new Point[]{
                new Point(Math.round(o[0]), Math.round(o[1])),
                new Point(Math.round(o[2]), Math.round(o[3])),
                new Point(Math.round(o[4]), Math.round(o[5])),
                new Point(Math.round(o[6]), Math.round(o[7]))});
        Imgproc.fillConvexPoly(qm, p, new Scalar(1));
        p.release();
        Core.bitwise_and(qm, mask, inter);
        double a = Core.countNonZero(qm), b = Core.countNonZero(mask), c = Core.countNonZero(inter);
        return c / (a + b - c + 1e-6);
    }

    /** 掩膜最大轮廓 → 四边形：0.02*周长 approxPolyDP；>4 顶点取四极值方向；再直线拟合细化。 */
    static double[] quadApprox(MatOfPoint cnt, int w, int h) {
        MatOfPoint2f c2 = new MatOfPoint2f(cnt.toArray());
        double peri = Imgproc.arcLength(c2, true);
        MatOfPoint2f ap = new MatOfPoint2f();
        Imgproc.approxPolyDP(c2, ap, Math.max(1.0, 0.02 * peri), true);
        Point[] p = ap.toArray();
        ap.release();
        c2.release();
        double[] q = null;
        if (p.length == 4) {
            q = orderD(toD(p));
        } else if (p.length < 4) {
            q = quadMinArea(cnt);
        } else {
            int sMin = 0, sMax = 0, dMin = 0, dMax = 0;
            double vSMin = Double.MAX_VALUE, vSMax = -Double.MAX_VALUE;
            double vDMin = Double.MAX_VALUE, vDMax = -Double.MAX_VALUE;
            for (int i = 0; i < p.length; i++) {
                double s = p[i].x + p[i].y, d = p[i].y - p[i].x;
                if (s < vSMin) { vSMin = s; sMin = i; }
                if (s > vSMax) { vSMax = s; sMax = i; }
                if (d < vDMin) { vDMin = d; dMin = i; }
                if (d > vDMax) { vDMax = d; dMax = i; }
            }
            q = orderD(toD(new Point[]{p[sMin], p[dMin], p[sMax], p[dMax]}));
        }
        if (q == null || !isQuad(q)) return null;
        double[] refined = maskLineFitQuad(cnt, q, w, h);
        return refined != null ? refined : q;
    }

    /** 与 Python det._line_fit_quad 同构：沿四边挑近线轮廓点拟合直线，求相邻直线交点。
     *  真实照片 visIoU≥0.95 由 51% 提升到 61%（合成 81%→84%）；失败回退原 q。 */
    static double[] maskLineFitQuad(MatOfPoint cnt, double[] q, int w, int h) {
        Point[] pts = cnt.toArray();
        if (pts.length < 24) return q;
        double[] nx = new double[4], ny = new double[4], cc = new double[4];
        for (int i = 0; i < 4; i++) {
            double ax = q[2 * i], ay = q[2 * i + 1];
            double bx = q[2 * ((i + 1) % 4)], by = q[2 * ((i + 1) % 4) + 1];
            double dx = bx - ax, dy = by - ay;
            double L = Math.hypot(dx, dy) + 1e-6;
            double ux = dx / L, uy = dy / L;
            double vx = -uy, vy = ux;
            double tol = Math.max(2.5, 0.022 * L);
            List<double[]> sel = new ArrayList<>();
            for (Point p : pts) {
                double rx = p.x - ax, ry = p.y - ay;
                double t = rx * ux + ry * uy;
                double dist = Math.abs(rx * vx + ry * vy);
                if (dist < tol && t > -0.08 * L && t < 1.08 * L) {
                    sel.add(new double[]{p.x, p.y, dist});
                }
            }
            if (sel.size() < 12) return q;
            double[] dd = new double[sel.size()];
            for (int k = 0; k < sel.size(); k++) dd[k] = sel.get(k)[2];
            Arrays.sort(dd);
            double thr = dd[(int) (0.6 * (dd.length - 1))];
            float[] buf = new float[sel.size() * 2];
            int m = 0;
            for (double[] s : sel) {
                if (s[2] <= thr + 1e-6) { buf[2 * m] = (float) s[0]; buf[2 * m + 1] = (float) s[1]; m++; }
            }
            if (m < 8) return q;
            Mat sub = new Mat(m, 1, CvType.CV_32FC2);
            sub.put(0, 0, Arrays.copyOf(buf, m * 2));
            Mat line = new Mat(), line64 = new Mat();
            Imgproc.fitLine(sub, line, Imgproc.DIST_L2, 0, 0.01, 0.01);
            line.convertTo(line64, CvType.CV_64F);
            double[] v = new double[4];
            line64.get(0, 0, v);
            sub.release(); line.release(); line64.release();
            double n2x = -v[1], n2y = v[0];
            nx[i] = n2x; ny[i] = n2y;
            cc[i] = n2x * v[2] + n2y * v[3];
        }
        double[] out = new double[8];
        double maxSide = Math.max(w, h);
        for (int i = 0; i < 4; i++) {
            int pIdx = (i + 3) % 4;
            double det = nx[pIdx] * ny[i] - ny[pIdx] * nx[i];
            if (Math.abs(det) < 1e-6) return q;
            out[2 * i] = (cc[pIdx] * ny[i] - cc[i] * ny[pIdx]) / det;
            out[2 * i + 1] = (nx[pIdx] * cc[i] - nx[i] * cc[pIdx]) / det;
            if (Math.hypot(out[2 * i] - q[2 * i], out[2 * i + 1] - q[2 * i + 1]) > 0.06 * maxSide) return q;
        }
        if (!isQuad(out)) return q;
        return orderD(out);
    }

    static double[] quadMinArea(MatOfPoint cnt) {
        MatOfPoint2f c2 = new MatOfPoint2f(cnt.toArray());
        RotatedRect rr = Imgproc.minAreaRect(c2);
        c2.release();
        Point[] bp = new Point[4];
        rr.points(bp);
        double[] q = orderD(toD(bp));
        return isQuad(q) ? q : null;
    }

    // ================= 几何工具 =================

    static double[] toD(Point[] p) {
        double[] out = new double[8];
        for (int i = 0; i < 4; i++) { out[2 * i] = p[i].x; out[2 * i + 1] = p[i].y; }
        return out;
    }

    static PointF[] toPoints(double[] q) {
        PointF[] out = new PointF[4];
        for (int i = 0; i < 4; i++) out[i] = new PointF((float) q[2 * i], (float) q[2 * i + 1]);
        return out;
    }

    static double[] rectQuad(double x0, double y0, double x1, double y1) {
        return orderD(new double[]{x0, y0, x1, y0, x1, y1, x0, y1});
    }

    static double[] orderD(double[] p) {
        int tl = 0, tr = 0, br = 0, bl = 0;
        double minSum = Double.MAX_VALUE, maxSum = -Double.MAX_VALUE;
        double minDiff = Double.MAX_VALUE, maxDiff = -Double.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            double x = p[2 * i], y = p[2 * i + 1];
            double sum = x + y, diff = y - x;
            if (sum < minSum) { minSum = sum; tl = i; }
            if (sum > maxSum) { maxSum = sum; br = i; }
            if (diff < minDiff) { minDiff = diff; tr = i; }
            if (diff > maxDiff) { maxDiff = diff; bl = i; }
        }
        double[] q = new double[8];
        int[] idx = {tl, tr, br, bl};
        for (int i = 0; i < 4; i++) {
            q[2 * i] = p[2 * idx[i]];
            q[2 * i + 1] = p[2 * idx[i] + 1];
        }
        return q;
    }

    /** 四个叉积同号（且都不为 0）即凸四边形。 */
    static boolean isQuad(double[] q) {
        int sign = 0;
        for (int i = 0; i < 4; i++) {
            double ax = q[2 * i], ay = q[2 * i + 1];
            double bx = q[2 * ((i + 1) % 4)], by = q[2 * ((i + 1) % 4) + 1];
            double cx = q[2 * ((i + 2) % 4)], cy = q[2 * ((i + 2) % 4) + 1];
            double cr = (bx - ax) * (cy - by) - (by - ay) * (cx - bx);
            if (Math.abs(cr) < 1e-9) return false;
            int s = cr > 0 ? 1 : -1;
            if (sign == 0) sign = s;
            else if (s != sign) return false;
        }
        return true;
    }

    static double polyArea(double[] q) {
        double s = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            s += q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1];
        }
        return Math.abs(s) * 0.5;
    }

    static double areaOfPoly(double[] pts, int np) {
        if (np < 3) return 0;
        double s = 0;
        for (int i = 0; i < np; i++) {
            int j = (i + 1) % np;
            s += pts[2 * i] * pts[2 * j + 1] - pts[2 * j] * pts[2 * i + 1];
        }
        return Math.abs(s) * 0.5;
    }

    /** 凸多边形裁剪到矩形 [0,w]x[0,h]；返回 {np, x0,y0,...} 形式：长度 1+2*np。 */
    static double[] clipRect(double[] q, int w, int h) {
        double[] a = new double[16];
        System.arraycopy(q, 0, a, 0, 8);
        int np = 4;
        double[] buf = new double[16];
        double[][] rect = {{0, 0, 0}, {w, 0, 0}, {w, h, 1}, {0, h, 1}};
        for (int side = 0; side < 4; side++) {
            double bound = side <= 1 ? (side == 0 ? 0 : w) : (side == 2 ? 0 : h);
            boolean vertical = side <= 1;
            boolean greater = side == 0 || side == 2;
            int m = 0;
            for (int i = 0; i < np; i++) {
                int j = (i + 1) % np;
                double ax = a[2 * i], ay = a[2 * i + 1];
                double bx = a[2 * j], by = a[2 * j + 1];
                double va = vertical ? ax : ay;
                double vb = vertical ? bx : by;
                boolean ina = greater ? va >= bound : va <= bound;
                boolean inb = greater ? vb >= bound : vb <= bound;
                if (ina) { buf[m * 2] = ax; buf[m * 2 + 1] = ay; m++; }
                if (ina != inb) {
                    double t = (bound - va) / (vb - va);
                    double ix = ax + (bx - ax) * t, iy = ay + (by - ay) * t;
                    buf[m * 2] = ix; buf[m * 2 + 1] = iy; m++;
                }
            }
            np = m;
            System.arraycopy(buf, 0, a, 0, Math.min(16, np * 2));
            if (np < 3) return new double[]{0};
        }
        double[] out = new double[1 + 2 * np];
        out[0] = np;
        System.arraycopy(a, 0, out, 1, 2 * np);
        return out;
    }

    static double clipArea(double[] q, int w, int h) {
        double[] c = clipRect(q, w, h);
        int np = (int) c[0];
        if (np < 3) return 0;
        return areaOfPoly2(c, np);
    }

    static double areaOfPoly2(double[] arr, int np) {
        double s = 0;
        for (int i = 0; i < np; i++) {
            int j = (i + 1) % np;
            double x1 = arr[1 + 2 * i], y1 = arr[2 + 2 * i];
            double x2 = arr[1 + 2 * j], y2 = arr[2 + 2 * j];
            s += x1 * y2 - x2 * y1;
        }
        return Math.abs(s) * 0.5;
    }

    static double meanCornerDist(double[] a, double[] b) {
        double d = 0;
        for (int i = 0; i < 4; i++) {
            d += Math.hypot(a[2 * i] - b[2 * i], a[2 * i + 1] - b[2 * i + 1]);
        }
        return d / 4.0;
    }

    /** inner 被 outer 覆盖的面积比例（凸多边形裁剪）。 */
    static double overlapFrac(double[] inner, double[] outer) {
        double a = polyArea(inner);
        if (a <= 0) return 0;
        double cx = (outer[0] + outer[2] + outer[4] + outer[6]) / 4.0;
        double cy = (outer[1] + outer[3] + outer[5] + outer[7]) / 4.0;
        double[] a1 = new double[16];
        System.arraycopy(inner, 0, a1, 0, 8);
        int np = 4;
        double[] buf = new double[16];
        for (int e = 0; e < 4; e++) {
            double ex = outer[2 * e], ey = outer[2 * e + 1];
            double fx = outer[2 * ((e + 1) % 4)], fy = outer[2 * ((e + 1) % 4) + 1];
            double dx = fx - ex, dy = fy - ey;
            double sgn = (dx * (cy - ey) - dy * (cx - ex)) >= 0 ? 1 : -1;
            int m = 0;
            for (int i = 0; i < np; i++) {
                int j = (i + 1) % np;
                double ax = a1[2 * i], ay = a1[2 * i + 1];
                double bx = a1[2 * j], by = a1[2 * j + 1];
                double va = sgn * (dx * (ay - ey) - dy * (ax - ex));
                double vb = sgn * (dx * (by - ey) - dy * (bx - ex));
                boolean ina = va >= 0, inb = vb >= 0;
                if (ina) { buf[m * 2] = ax; buf[m * 2 + 1] = ay; m++; }
                if (ina != inb) {
                    double t = va / (va - vb);
                    buf[m * 2] = ax + (bx - ax) * t;
                    buf[m * 2 + 1] = ay + (by - ay) * t;
                    m++;
                }
            }
            np = m;
            System.arraycopy(buf, 0, a1, 0, Math.min(16, np * 2));
            if (np < 3) return 0;
        }
        return areaOfPoly(a1, np) / a;
    }

    /** inner 有几条边与 outer 的某条边几乎重合（同向、间距 < tol、区间重叠 ≥25%）。 */
    static int coincidentEdges(double[] inner, double[] outer, double tol) {
        int cnt = 0;
        for (int i = 0; i < 4; i++) {
            double ax = inner[2 * i], ay = inner[2 * i + 1];
            double bx = inner[2 * ((i + 1) % 4)], by = inner[2 * ((i + 1) % 4) + 1];
            double dx = bx - ax, dy = by - ay;
            double L = Math.hypot(dx, dy) + 1e-6;
            double ux = dx / L, uy = dy / L;
            double nx = -uy, ny = ux;
            boolean hit = false;
            for (int j = 0; j < 4; j++) {
                double qx = outer[2 * j], qy = outer[2 * j + 1];
                double rx = outer[2 * ((j + 1) % 4)], ry = outer[2 * ((j + 1) % 4) + 1];
                double ex = rx - qx, ey = ry - qy;
                double L2 = Math.hypot(ex, ey) + 1e-6;
                double u2x = ex / L2, u2y = ey / L2;
                if (Math.abs(ux * u2x + uy * u2y) < 0.995) continue;
                if (Math.abs((qx - ax) * nx + (qy - ay) * ny) > tol) continue;
                double t0 = (qx - ax) * ux + (qy - ay) * uy;
                double t1 = t0 + L2;
                if (Math.min(L, t1) - Math.max(0.0, t0) > 0.25 * L) { hit = true; break; }
            }
            if (hit) cnt++;
        }
        return cnt;
    }

    // ================= 形态学 / 其他工具 =================

    static Mat close5(Mat bin, int k, int iter) {
        Mat out = new Mat();
        Mat ker = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(k, k));
        Imgproc.morphologyEx(bin, out, Imgproc.MORPH_CLOSE, ker, new Point(-1, -1), iter);
        ker.release();
        return out;
    }

    static void morph(Mat src, Mat dst, int op, int k, int iter) {
        Mat ker = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(k, k));
        Imgproc.morphologyEx(src, dst, op, ker, new Point(-1, -1), iter);
        ker.release();
    }

    static int medianOf(Mat gray) {
        int[] hist = new int[256];
        byte[] data = new byte[gray.cols() * gray.rows()];
        gray.get(0, 0, data);
        for (byte b : data) hist[b & 0xff]++;
        long total = data.length, acc = 0;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (acc >= total / 2) return i;
        }
        return 128;
    }

    static int odd(int v) {
        return (v % 2 == 0) ? v + 1 : v;
    }

    /** 把 4 个点排成 [左上, 右上, 右下, 左下]。 */
    public static PointF[] order(PointF[] pts) {
        PointF tl = pts[0], br = pts[0], tr = pts[0], bl = pts[0];
        float minSum = Float.MAX_VALUE, maxSum = -Float.MAX_VALUE;
        float minDiff = Float.MAX_VALUE, maxDiff = -Float.MAX_VALUE;
        for (PointF p : pts) {
            float sum = p.x + p.y;
            float diff = p.y - p.x;
            if (sum < minSum) { minSum = sum; tl = p; }
            if (sum > maxSum) { maxSum = sum; br = p; }
            if (diff < minDiff) { minDiff = diff; tr = p; }
            if (diff > maxDiff) { maxDiff = diff; bl = p; }
        }
        return new PointF[]{tl, tr, br, bl};
    }

    /** 默认四角：图像内缩 inset 比例的矩形。 */
    public static PointF[] defaultQuad(int w, int h, float inset) {
        float dx = w * inset, dy = h * inset;
        return new PointF[]{
                new PointF(dx, dy),
                new PointF(w - dx, dy),
                new PointF(w - dx, h - dy),
                new PointF(dx, h - dy)
        };
    }
}
