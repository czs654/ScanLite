package com.czs.scanlite;

import android.graphics.Bitmap;
import android.graphics.PointF;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

/**
 * 文档透视矫正 + 本机滤镜（纯 OpenCV 本地运算）。
 * 滤镜思路参考“扫描类 App”的常见做法（见 README 对照表），代码为独立实现。
 */
public class Filters {

    static {
        try {
            System.loadLibrary("opencv_java4");
        } catch (Throwable ignored) { }
    }

    public enum Filter {
        ORIGINAL("原图"),
        SMART("智能"),
        ENHANCE("增强"),
        PRINT("打印"),
        BW("黑白"),
        INK("省墨"),
        BRIGHT("增亮"),
        TEXT("文字增强"),
        SPECKS("去杂质"),
        DESCREEN("去屏纹"),
        BLACKBOARD("黑板"),
        DEHAND("去手写"),
        COOL("冷色调"),
        WARM("暖色调"),
        SCENERY("风景"),
        FOOD("美食"),
        VIVID("色彩"),
        PORTRAIT("人像");

        public final String label;

        Filter(String label) {
            this.label = label;
        }
    }

    /** 透视裁切：返回 RGBA Mat。v3.1.3 导出前按文字/表格方向修正四角，避免文字拉扯歪斜。 */
    public static Mat warp(Bitmap src, PointF[] q) {
        Mat rgba = new Mat();
        Utils.bitmapToMat(src, rgba);
        q = OrientationRectifier.rectify(rgba, q);

        double wTop = dist(q[0], q[1]);
        double wBot = dist(q[3], q[2]);
        double hLeft = dist(q[0], q[3]);
        double hRight = dist(q[1], q[2]);
        int w = (int) Math.round(Math.max(wTop, wBot));
        int h = (int) Math.round(Math.max(hLeft, hRight));
        w = Math.max(8, Math.min(3200, w));
        h = Math.max(8, Math.min(3200, h));

        MatOfPoint2f srcPts = new MatOfPoint2f(
                new Point(q[0].x, q[0].y),
                new Point(q[1].x, q[1].y),
                new Point(q[2].x, q[2].y),
                new Point(q[3].x, q[3].y));
        MatOfPoint2f dstPts = new MatOfPoint2f(
                new Point(0, 0),
                new Point(w, 0),
                new Point(w, h),
                new Point(0, h));

        Mat m = Imgproc.getPerspectiveTransform(srcPts, dstPts);
        Mat out = new Mat();
        Imgproc.warpPerspective(rgba, out, m, new Size(w, h), Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE);

        rgba.release();
        srcPts.release();
        dstPts.release();
        m.release();
        return out;
    }

    private static double dist(PointF a, PointF b) {
        return Math.hypot(a.x - b.x, a.y - b.y);
    }

    /** 对已裁切（RGBA）图像应用滤镜，返回新的 Bitmap。 */
    public static Bitmap render(Mat warped, Filter f) {
        Mat out;
        switch (f) {
            case ORIGINAL:
                out = warped.clone();
                break;
            case BRIGHT: {
                Mat img = new Mat();
                warped.convertTo(img, CvType.CV_8U, 1.08, 10);
                out = lutMat(img, 0.72);
                img.release();
                break;
            }
            case ENHANCE: {
                Mat norm = normalizeColor(warped);
                Mat c = new Mat();
                norm.convertTo(c, CvType.CV_8U, 1.10, -6);
                out = claheBlend(c, 2.0, 0.25);
                norm.release();
                c.release();
                break;
            }
            case SMART: {
                out = scannerEnhance(warped);
                break;
            }
            case PRINT: {
                Mat g = grayOf(warped);
                Mat norm = normalizeGray(g);
                Mat lev = levels(norm, 20, 240);
                Mat sharp = sharpenGray(lev, 0.6);
                out = rgbaOfGray(sharp);
                g.release();
                norm.release();
                lev.release();
                sharp.release();
                break;
            }
            case BW: {
                Mat g = grayOf(warped);
                Mat norm = normalizeGray(g);
                Mat lev = levels(norm, 25, 235);
                int block = Math.max(25, Math.min(lev.cols(), lev.rows()) / 28);
                if (block % 2 == 0) block++;
                Mat bw = new Mat();
                Imgproc.adaptiveThreshold(lev, bw, 255, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C, Imgproc.THRESH_BINARY, block, 10);
                out = rgbaOfGray(bw);
                g.release();
                norm.release();
                lev.release();
                bw.release();
                break;
            }
            case INK: {
                Mat g = grayOf(warped);
                Mat norm = normalizeGray(g);
                Mat lev = levels(norm, 8, 250);
                Mat lift = lutMat(lev, 1.55);
                out = rgbaOfGray(lift);
                g.release();
                norm.release();
                lev.release();
                lift.release();
                break;
            }
            case SPECKS: {
                // 去杂质：归一化 + 中值滤波抹掉小污点 + 轻度对比
                Mat norm = normalizeColor(warped);
                Mat med = new Mat();
                Imgproc.medianBlur(norm, med, 5);
                Mat c = new Mat();
                med.convertTo(c, CvType.CV_8U, 1.12, -8);
                out = claheBlend(c, 2.0, 0.15);
                norm.release();
                med.release();
                c.release();
                break;
            }
            case DESCREEN: {
                // 去屏纹：双边滤波压摩尔纹 + CLAHE + 锐化
                Mat g = grayOf(warped);
                Mat norm = normalizeGray(g);
                Mat bl = new Mat();
                Imgproc.bilateralFilter(norm, bl, 9, 75, 75);
                Mat gc = new Mat();
                Imgproc.createCLAHE(2.2, new Size(8, 8)).apply(bl, gc);
                Mat sharp = sharpenGray(gc, 0.7);
                out = rgbaOfGray(sharp);
                g.release();
                norm.release();
                bl.release();
                gc.release();
                sharp.release();
                break;
            }
            case BLACKBOARD: {
                // 黑板：保留暗底亮字，局部对比 + 锐化
                Mat g = grayOf(warped);
                Mat gc = new Mat();
                Imgproc.createCLAHE(3.2, new Size(8, 8)).apply(g, gc);
                Mat c = new Mat();
                gc.convertTo(c, CvType.CV_8U, 1.15, 4);
                Mat sharp = sharpenGray(c, 0.8);
                out = rgbaOfGray(sharp);
                g.release();
                gc.release();
                c.release();
                sharp.release();
                break;
            }
            case DEHAND: {
                // 去手写：擦除彩色笔迹（红/蓝/绿批注），保留印刷文字
                Mat norm = normalizeColor(warped);
                List<Mat> ch = new ArrayList<>();
                Core.split(norm, ch);
                Mat mx = new Mat(), mn = new Mat(), chroma = new Mat();
                Core.max(ch.get(0), ch.get(1), mx);
                Core.max(mx, ch.get(2), mx);
                Core.min(ch.get(0), ch.get(1), mn);
                Core.min(mn, ch.get(2), mn);
                Core.subtract(mx, mn, chroma);
                Mat mask = new Mat();
                Imgproc.threshold(chroma, mask, 42, 255, Imgproc.THRESH_BINARY);
                Mat k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(5, 5));
                Imgproc.dilate(mask, mask, k);
                k.release();
                Mat white = new Mat(norm.size(), norm.type(), new Scalar(255, 255, 255, 255));
                white.copyTo(norm, mask);
                out = norm;
                white.release();
                mask.release();
                chroma.release();
                mx.release();
                mn.release();
                for (Mat m : ch) m.release();
                break;
            }
            case TEXT: {
                Mat g = grayOf(warped);
                Mat norm = normalizeGray(g);
                Mat gc = new Mat();
                Imgproc.createCLAHE(2.6, new Size(8, 8)).apply(norm, gc);
                Mat sharp = sharpenGray(gc, 0.9);
                out = rgbaOfGray(sharp);
                g.release();
                norm.release();
                gc.release();
                sharp.release();
                break;
            }
            case COOL:
                out = tone(warped, 0.94, 1.00, 1.10, 1.05, 1.04, 0);
                break;
            case WARM:
                out = tone(warped, 1.10, 1.00, 0.92, 1.05, 1.04, 0);
                break;
            case SCENERY:
                out = tone(warped, 1.00, 1.04, 0.98, 1.28, 1.08, 0);
                break;
            case FOOD:
                out = tone(warped, 1.08, 1.00, 0.94, 1.22, 1.06, 4);
                break;
            case VIVID:
                out = tone(warped, 1.00, 1.00, 1.00, 1.35, 1.10, 0);
                break;
            case PORTRAIT:
                out = tone(warped, 1.05, 1.00, 0.98, 0.95, 1.02, 8);
                break;
            default:
                out = warped.clone();
        }
        Bitmap bmp = Bitmap.createBitmap(out.cols(), out.rows(), Bitmap.Config.ARGB_8888);
        Utils.matToBitmap(out, bmp);
        out.release();
        return bmp;
    }

    // ---------------- 内部工具 ----------------

    private static Mat grayOf(Mat rgba) {
        Mat g = new Mat();
        Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY);
        return g;
    }

    private static Mat rgbaOfGray(Mat g) {
        Mat o = new Mat();
        Imgproc.cvtColor(g, o, Imgproc.COLOR_GRAY2RGBA);
        return o;
    }

    /** 阴影/光照不均消除（灰度）：除以大尺度高斯背景。 */
    private static Mat normalizeGray(Mat g) {
        Mat f = new Mat(), b = new Mat(), d = new Mat(), u = new Mat();
        g.convertTo(f, CvType.CV_32F);
        double sigma = Math.max(6.0, Math.min(g.cols(), g.rows()) / 22.0);
        Imgproc.GaussianBlur(f, b, new Size(0, 0), sigma);
        Core.divide(f, b, d, 255.0);
        d.convertTo(u, CvType.CV_8U);
        f.release();
        b.release();
        d.release();
        return u;
    }

    /** 彩色阴影消除：每个 RGB 通道各除以自己的大尺度背景。 */
    private static Mat normalizeColor(Mat rgba) {
        return normalizeColor(rgba, 22.0);
    }

    /** v3.2：sigmaDiv 越大，背景估计越不受笔画本身影响，浅色墨迹不被抬亮。 */
    private static Mat normalizeColor(Mat rgba, double sigmaDiv) {
        List<Mat> ch = new ArrayList<>();
        Core.split(rgba, ch);
        List<Mat> res = new ArrayList<>();
        double sigma = Math.max(6.0, Math.min(rgba.cols(), rgba.rows()) / sigmaDiv);
        for (int i = 0; i < 3; i++) {
            Mat f = new Mat(), b = new Mat(), d = new Mat(), u = new Mat();
            ch.get(i).convertTo(f, CvType.CV_32F);
            Imgproc.GaussianBlur(f, b, new Size(0, 0), sigma);
            Core.divide(f, b, d, 255.0);
            d.convertTo(u, CvType.CV_8U);
            res.add(u);
            f.release();
            b.release();
            d.release();
        }
        res.add(ch.get(3)); // alpha 原样保留（通常为 255）
        Mat out = new Mat();
        Core.merge(res, out);
        for (Mat m : ch) m.release();
        for (int i = 0; i < 3; i++) res.get(i).release();
        return out;
    }

    /** 在亮度上做 CLAHE，再按权重混回彩色图。 */
    private static Mat claheBlend(Mat rgba, double clip, double weight) {
        Mat g = grayOf(rgba);
        Mat gc = new Mat();
        Imgproc.createCLAHE(clip, new Size(8, 8)).apply(g, gc);
        Mat gRgba = rgbaOfGray(gc);
        Mat out = new Mat();
        Core.addWeighted(rgba, 1.0 - weight, gRgba, weight, 0, out);
        g.release();
        gc.release();
        gRgba.release();
        return out;
    }

    /**
     * v3.2 默认「智能」= 扫描仪式自适应增强（Python _model/scan_enhance.py:scanner_v3 同构）。
     * 关键点：
     *  1) 背景高斯 sigma=min/10（原 1/22 会把细笔画卷进背景，浅色字被抬亮发灰）；
     *  2) 按光照校正后灰度 2% 分位自适应推算黑场，浅色样本压深墨迹、高对比样本不再被压粗；
     *  3) 彩色区域（红章）减轻压暗并保色相，纸底拉到近纯白；
     *  4) 轻 CLAHE + USM 锐化，保留细线与手写笔迹。
     */
    private static Mat scannerEnhance(Mat rgba) {
        Mat norm = normalizeColor(rgba, 10.0);
        Mat g = grayOf(norm);
        double ink = percentileGray(g, 0.02);
        double white = 250.0, targetInk = 38.0;
        double black = ink - targetInk * (white - ink) / (255.0 - targetInk);
        black = Math.max(0.0, Math.min(200.0, black));

        // k[i] = clamp(clip((i-black)/(white-black),0,1)*255 / max(i,6), 0.18, 1.06)
        Mat kLut = new Mat(1, 256, CvType.CV_32FC1);
        float[] kv = new float[256];
        for (int i = 0; i < 256; i++) {
            double t = Math.max(0.0, Math.min(1.0, (i - black) / (white - black)));
            double k = (t * 255.0) / Math.max(i, 6.0);
            kv[i] = (float) Math.max(0.18, Math.min(1.06, k));
        }
        kLut.put(0, 0, kv);
        Mat k = new Mat();
        Core.LUT(g, kLut, k);

        // 色度掩膜：彩色印章区域把压暗系数向 0.78 抬回，避免红章变黑
        List<Mat> ch = new ArrayList<>();
        Core.split(norm, ch);
        Mat mx = new Mat(), mn = new Mat(), mx2 = new Mat(), mn2 = new Mat(), chroma = new Mat();
        Core.max(ch.get(0), ch.get(1), mx);
        Core.max(mx, ch.get(2), mx2);
        Core.min(ch.get(0), ch.get(1), mn);
        Core.min(mn, ch.get(2), mn2);
        Core.subtract(mx2, mn2, chroma);

        Mat cLut = new Mat(1, 256, CvType.CV_32FC1);
        float[] cv = new float[256];
        for (int i = 0; i < 256; i++) {
            cv[i] = (float) Math.max(0.0, Math.min(1.0, (i - 18.0) / 45.0));
        }
        cLut.put(0, 0, cv);
        Mat cmask = new Mat();
        Core.LUT(chroma, cLut, cmask);

        Mat kFloor = new Mat(k.size(), CvType.CV_32FC1, new Scalar(0.78));
        Mat diff = new Mat(), blendK = new Mat(), kk = new Mat();
        Core.max(k, kFloor, kFloor);
        Core.subtract(kFloor, k, diff);
        Core.multiply(cmask, diff, blendK);
        Core.add(k, blendK, kk);

        List<Mat> outCh = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Mat f = new Mat();
            ch.get(i).convertTo(f, CvType.CV_32F);
            if (i < 3) Core.multiply(f, kk, f);
            outCh.add(f);
        }
        Mat outF = new Mat();
        Core.merge(outCh, outF);
        for (Mat m : outCh) m.release();

        Mat u8 = new Mat();
        outF.convertTo(u8, CvType.CV_8U);
        Mat cl = claheBlend(u8, 1.5, 1.0);
        Mat clF = new Mat();
        cl.convertTo(clF, CvType.CV_32F);
        Mat blended = new Mat();
        Core.addWeighted(outF, 0.94, clF, 0.06, 0, blended);

        Mat blur = new Mat(), sharp = new Mat(), out = new Mat();
        Imgproc.GaussianBlur(blended, blur, new Size(0, 0), 1.0);
        Core.addWeighted(blended, 1.45, blur, -0.45, 0, sharp);
        sharp.convertTo(out, CvType.CV_8U);

        norm.release(); g.release(); kLut.release(); k.release();
        mx.release(); mn.release(); mx2.release(); mn2.release(); chroma.release();
        cLut.release(); cmask.release(); kFloor.release(); diff.release();
        blendK.release(); kk.release();
        outF.release(); u8.release(); cl.release(); clF.release();
        blended.release(); blur.release(); sharp.release();
        for (Mat m : ch) m.release();
        return out;
    }

    /** 单通道灰度直方图的 p 分位（p ∈ [0,1]）；先用 INTER_AREA 限到 900px 再统计，快且稳。 */
    private static double percentileGray(Mat g, double p) {
        Mat small = g;
        boolean owned = false;
        double scale = Math.min(1.0, 900.0 / Math.max(g.cols(), g.rows()));
        if (scale < 1.0) {
            small = new Mat();
            Imgproc.resize(g, small, new Size(), scale, scale, Imgproc.INTER_AREA);
            owned = true;
        }
        int[] hist = new int[256];
        byte[] row = new byte[small.cols()];
        for (int y = 0; y < small.rows(); y++) {
            small.get(y, 0, row);
            for (int x = 0; x < row.length; x++) hist[row[x] & 0xff]++;
        }
        double total = 0;
        for (int v : hist) total += v;
        double target = total * p, acc = 0;
        int val = 0;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (acc >= target) { val = i; break; }
        }
        if (owned) small.release();
        return val;
    }

    private static Mat sharpenGray(Mat g, double amount) {
        Mat b = new Mat(), o = new Mat();
        Imgproc.GaussianBlur(g, b, new Size(0, 0), 1.2);
        Core.addWeighted(g, 1.0 + amount, b, -amount, 0, o);
        b.release();
        return o;
    }

    /** 灰度色阶拉伸：[lo, hi] -> [0, 255]。 */
    private static Mat levels(Mat g, int lo, int hi) {
        Mat lut = new Mat(1, 256, CvType.CV_8UC1);
        byte[] data = new byte[256];
        for (int i = 0; i < 256; i++) {
            double v = (i - lo) * 255.0 / (hi - lo);
            data[i] = (byte) Math.max(0, Math.min(255, Math.round(v)));
        }
        lut.put(0, 0, data);
        Mat out = new Mat();
        Core.LUT(g, lut, out);
        lut.release();
        return out;
    }

    /** 色调/饱和度/对比度调整（拍图类滤镜）：分通道增益 + 饱和度 + 对比度 + 亮度。 */
    private static Mat tone(Mat rgba, double kr, double kg, double kb,
                            double sat, double contrast, double bright) {
        Mat f = new Mat();
        rgba.convertTo(f, CvType.CV_32F);
        List<Mat> ch = new ArrayList<>();
        Core.split(f, ch);
        ch.get(0).convertTo(ch.get(0), CvType.CV_32F, kr, 0);
        ch.get(1).convertTo(ch.get(1), CvType.CV_32F, kg, 0);
        ch.get(2).convertTo(ch.get(2), CvType.CV_32F, kb, 0);
        Core.merge(ch, f);
        if (Math.abs(sat - 1.0) > 0.005) {
            Mat g = new Mat(), g4 = new Mat(), d = new Mat();
            Imgproc.cvtColor(f, g, Imgproc.COLOR_RGBA2GRAY);
            Imgproc.cvtColor(g, g4, Imgproc.COLOR_GRAY2RGBA);
            Core.subtract(f, g4, d);
            Core.addWeighted(d, sat, g4, 1.0, 0, f);
            g.release();
            g4.release();
            d.release();
        }
        Mat out = new Mat();
        f.convertTo(out, CvType.CV_8U, contrast, bright);
        f.release();
        for (Mat m : ch) m.release();
        return out;
    }

    /** 伽马查找表（对多通道 Mat 同样适用，逐通道映射）。 */
    private static Mat lutMat(Mat src, double gamma) {
        Mat lut = new Mat(1, 256, CvType.CV_8UC1);
        byte[] data = new byte[256];
        for (int i = 0; i < 256; i++) {
            data[i] = (byte) Math.max(0, Math.min(255, Math.round(255 * Math.pow(i / 255.0, gamma))));
        }
        lut.put(0, 0, data);
        Mat out = new Mat();
        Core.LUT(src, lut, out);
        lut.release();
        return out;
    }
}
