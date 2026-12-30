package com.czs.scanlite;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.RectF;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

public class ImageUtil {

    /** 解码图片（按 EXIF 旋正），并限制最长边。 */
    public static Bitmap decodeFile(String path, int maxSide) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        int w = bounds.outWidth, h = bounds.outHeight;
        int sample = 1;
        while (Math.max(w, h) / sample > maxSide * 2) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp = BitmapFactory.decodeFile(path, opts);
        if (bmp == null) return null;

        int exifDeg = 0;
        try {
            ExifInterface exif = new ExifInterface(path);
            int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (o == ExifInterface.ORIENTATION_ROTATE_90) exifDeg = 90;
            else if (o == ExifInterface.ORIENTATION_ROTATE_180) exifDeg = 180;
            else if (o == ExifInterface.ORIENTATION_ROTATE_270) exifDeg = 270;
        } catch (Throwable ignored) { }

        if (exifDeg != 0) {
            Matrix m = new Matrix();
            m.postRotate(exifDeg);
            Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) bmp.recycle();
            bmp = rotated;
        }

        int longSide = Math.max(bmp.getWidth(), bmp.getHeight());
        if (longSide > maxSide) {
            float s = maxSide / (float) longSide;
            int nw = Math.max(1, Math.round(bmp.getWidth() * s));
            int nh = Math.max(1, Math.round(bmp.getHeight() * s));
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
            if (scaled != bmp) bmp.recycle();
            bmp = scaled;
        }
        return bmp;
    }

    public static Bitmap rotate90(Bitmap src) {
        Matrix m = new Matrix();
        m.postRotate(90);
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }

    /**
     * 把已保存的页面图原地顺时针旋转 90°（先按 EXIF 旋正再旋转，写出时不再带 EXIF 方向），
     * 使预览、导出 PDF/JPG、OCR 与分享都遵循旋转后的方向。
     */
    public static boolean rotateSavedPage90(File f) {
        if (f == null || !f.exists()) return false;
        Bitmap bmp = decodeFile(f.getAbsolutePath(), 6000);
        if (bmp == null) return false;
        Bitmap rot = rotate90(bmp);
        bmp.recycle();
        File tmp = new File(f.getParentFile(), f.getName() + ".rot_tmp");
        boolean ok = saveJpeg(rot, tmp, 92);
        rot.recycle();
        if (!ok) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        File bak = new File(f.getParentFile(), f.getName() + ".rot_bak");
        if (!f.renameTo(bak)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            bak.renameTo(f);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        //noinspection ResultOfMethodCallIgnored
        bak.delete();
        return true;
    }

    public static PointF[] rotateQuad90(PointF[] q, int oldHeight) {
        // 顺时针旋转 90°：(x, y) -> (oldHeight - y, x)
        PointF[] out = new PointF[q.length];
        for (int i = 0; i < q.length; i++) {
            out[i] = new PointF(oldHeight - q[i].y, q[i].x);
        }
        return DocDetector.order(out);
    }

    public static boolean saveJpeg(Bitmap bmp, File out, int quality) {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(out)) {
            return bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos);
        } catch (IOException e) {
            return false;
        }
    }

    /** 把相册选中的 Bitmap 暂存为缓存 jpg，供编辑页读取。 */
    public static String saveCacheJpeg(Context ctx, Bitmap bmp) {
        File dir = new File(ctx.getCacheDir(), "raw");
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, "raw_" + System.currentTimeMillis() + ".jpg");
        saveJpeg(bmp, f, 100);
        return f.getAbsolutePath();
    }

    public static RectF fitRect(int srcW, int srcH, float viewW, float viewH, boolean fillCenter) {
        if (srcW <= 0 || srcH <= 0) return new RectF(0, 0, viewW, viewH);
        float sx = viewW / srcW, sy = viewH / srcH;
        float scale = fillCenter ? Math.max(sx, sy) : Math.min(sx, sy);
        float dw = srcW * scale, dh = srcH * scale;
        float left = (viewW - dw) / 2f, top = (viewH - dh) / 2f;
        return new RectF(left, top, left + dw, top + dh);
    }
}
