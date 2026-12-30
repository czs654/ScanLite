package com.czs.scanlite;

import android.content.Context;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * FairScan 文档分割模型（微调版）的 ONNX Runtime 端上推理引擎。
 *
 * 输入：BGR Mat（任意尺寸）→ resize 256×256、BGR→RGB、/255、ImageNet 归一化、NHWC→NCHW
 * 输出：单通道 8U 文档掩膜，尺寸与输入一致（prob > 0.5）
 *
 * 线程安全：init 与推理均 synchronized；模型只加载一次。
 */
public final class FairScanEngine {
    private static final String ASSET = "fairscan_ft.onnx";
    private static final int S = 256;
    private static final float[] MEAN = {0.485f, 0.456f, 0.406f};
    private static final float[] STD = {0.229f, 0.224f, 0.225f};

    private static volatile FairScanEngine instance;
    private OrtEnvironment env;
    private OrtSession session;

    private FairScanEngine() { }

    public static FairScanEngine get() {
        if (instance == null) {
            synchronized (FairScanEngine.class) {
                if (instance == null) instance = new FairScanEngine();
            }
        }
        return instance;
    }

    public static boolean isReady() {
        FairScanEngine e = instance;
        return e != null && e.session != null;
    }

    /** 从 APK assets 加载模型（懒加载到 cache，避免每次启动重新解压）。 */
    public synchronized boolean init(Context ctx) {
        if (session != null || ctx == null) return session != null;
        try {
            File dst = new File(ctx.getCacheDir(), ASSET);
            if (!dst.exists() || dst.length() < 1000000) {
                InputStream in = ctx.getAssets().open(ASSET);
                try {
                    byte[] buf = new byte[65536];
                    java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.close();
                } finally {
                    in.close();
                }
            }
            return initFile(dst.getAbsolutePath());
        } catch (Throwable t) {
            try { android.util.Log.e("FairScan", "init from assets failed", t); } catch (Throwable ignored) { }
            return false;
        }
    }

    /** 从绝对路径加载（供真机 CLI 基准使用）。 */
    public synchronized boolean initFile(String path) {
        if (session != null) return true;
        try {
            byte[] model = new byte[(int) new File(path).length()];
            FileInputStream in = new FileInputStream(path);
            int off = 0;
            while (off < model.length) {
                int n = in.read(model, off, model.length - off);
                if (n <= 0) break;
                off += n;
            }
            in.close();
            env = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opt = new OrtSession.SessionOptions();
            opt.setIntraOpNumThreads(4);
            opt.setInterOpNumThreads(1);
            opt.addCPU(true);
            session = env.createSession(model, opt);
            try { android.util.Log.i("FairScan", "ORT session ready, in=" + session.getInputNames()
                    + " out=" + session.getOutputNames()); } catch (Throwable ignored) { }
            return true;
        } catch (Throwable t) {
            try { android.util.Log.e("FairScan", "init file failed: " + path, t); } catch (Throwable ignored) { }
            return false;
        }
    }

    /** 返回与输入同尺寸的 8UC1 二值掩膜（纸=255）；失败返回 null。 */
    public synchronized Mat predictMask(Mat bgr) {
        if (session == null || bgr == null || bgr.empty()) return null;
        Mat small = new Mat();
        Mat rgb = new Mat();
        Mat probS = new Mat(S, S, CvType.CV_32F);
        Mat probF = new Mat();
        OnnxTensor tensor = null;
        OrtSession.Result res = null;
        try {
            Imgproc.resize(bgr, small, new Size(S, S), 0, 0, Imgproc.INTER_LINEAR);
            Imgproc.cvtColor(small, rgb, Imgproc.COLOR_BGR2RGB);
            byte[] px = new byte[S * S * 3];
            rgb.get(0, 0, px);
            float[] x = new float[3 * S * S];
            for (int y = 0; y < S; y++) {
                for (int xx = 0; xx < S; xx++) {
                    int i3 = (y * S + xx) * 3;
                    int hw = y * S + xx;
                    x[hw] = ((px[i3] & 0xff) / 255.0f - MEAN[0]) / STD[0];
                    x[S * S + hw] = ((px[i3 + 1] & 0xff) / 255.0f - MEAN[1]) / STD[1];
                    x[2 * S * S + hw] = ((px[i3 + 2] & 0xff) / 255.0f - MEAN[2]) / STD[2];
                }
            }
            tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), new long[]{1, 3, S, S});
            res = session.run(Collections.singletonMap("input", tensor));
            Object raw = res.get(0).getValue();
            float[] logits;
            if (raw instanceof float[][][][]) {
                float[][] plane = ((float[][][][]) raw)[0][0];
                logits = new float[S * S];
                for (int y = 0; y < S; y++) System.arraycopy(plane[y], 0, logits, y * S, S);
            } else if (raw instanceof float[]) {
                logits = (float[]) raw;
            } else {
                FloatBuffer fb = ((OnnxTensor) res.get(0)).getFloatBuffer();
                logits = new float[fb.remaining()];
                fb.get(logits);
            }
            float[] prob = new float[S * S];
            for (int i = 0; i < prob.length; i++) {
                float z = logits[i];
                prob[i] = z >= 0 ? 1.0f / (1.0f + (float) Math.exp(-z))
                        : (float) Math.exp(z) / (1.0f + (float) Math.exp(z));
            }
            probS.put(0, 0, prob);
            Imgproc.resize(probS, probF, new Size(bgr.cols(), bgr.rows()), 0, 0, Imgproc.INTER_LINEAR);
            float[] pf = new float[bgr.cols() * bgr.rows()];
            probF.get(0, 0, pf);
            byte[] mb = new byte[pf.length];
            for (int i = 0; i < pf.length; i++) mb[i] = (pf[i] > 0.5f) ? (byte) 255 : 0;
            Mat mask = new Mat(bgr.rows(), bgr.cols(), CvType.CV_8UC1);
            mask.put(0, 0, mb);
            return mask;
        } catch (Throwable t) {
            try { android.util.Log.e("FairScan", "predict failed", t); } catch (Throwable ignored) { }
            return null;
        } finally {
            if (res != null) try { res.close(); } catch (Throwable ignored) { }
            if (tensor != null) try { tensor.close(); } catch (Throwable ignored) { }
            try { small.release(); rgb.release(); probS.release(); probF.release(); } catch (Throwable ignored) { }
        }
    }
}
