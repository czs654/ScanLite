package com.czs.scanlite;

import android.content.ContentValues;
import android.content.Context;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** 导出 / 分享 / 打开 的公共工具。 */
public class ExportUtil {
    private static final String TAG = "ScanLite";

    /** 将多张图片合成 A4 PDF 文件（写入 outPdf）。 */
    public static void buildPdfFromFiles(Context ctx, java.util.List<File> files, File outPdf) throws Exception {
        File parent = outPdf.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        PdfDocument doc = new PdfDocument();
        final int pw = 595, ph = 842, margin = 22;
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        try {
            for (int i = 0; i < files.size(); i++) {
                Bitmap bmp = BitmapFactory.decodeFile(files.get(i).getAbsolutePath());
                if (bmp == null) continue;
                PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pw, ph, i + 1).create();
                PdfDocument.Page page = doc.startPage(info);
                Canvas c = page.getCanvas();
                c.drawColor(Color.WHITE);
                float scale = Math.min((pw - 2f * margin) / bmp.getWidth(), (ph - 2f * margin) / bmp.getHeight());
                float dw = bmp.getWidth() * scale, dh = bmp.getHeight() * scale;
                float left = (pw - dw) / 2f, top = (ph - dh) / 2f;
                c.drawBitmap(bmp, null, new RectF(left, top, left + dw, top + dh), paint);
                doc.finishPage(page);
                bmp.recycle();
            }
            try (FileOutputStream fos = new FileOutputStream(outPdf)) {
                doc.writeTo(fos);
            }
        } finally {
            doc.close();
        }
    }

    /** 把文件复制到 MediaStore 公共目录；返回可展示的路径，失败返回 null。 */
    public static String copyToPublic(Context ctx, File src, String displayName, String mime, String relDir, Uri collection) {
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, relDir);
            Uri uri = ctx.getContentResolver().insert(collection, v);
            if (uri == null) return null;
            try (OutputStream os = ctx.getContentResolver().openOutputStream(uri);
                 InputStream is = new FileInputStream(src)) {
                if (os == null) return null;
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            }
            return relDir + "/" + displayName;
        } catch (Throwable t) {
            Log.e(TAG, "copyToPublic failed", t);
            return null;
        }
    }

    public static String savePdfToDownloads(Context ctx, File pdf, String name) {
        return copyToPublic(ctx, pdf, name, "application/pdf",
                Environment.DIRECTORY_DOWNLOADS + "/ScanLite", MediaStore.Downloads.EXTERNAL_CONTENT_URI);
    }

    public static String saveImageToPictures(Context ctx, File jpg, String name) {
        return copyToPublic(ctx, jpg, name, "image/jpeg",
                Environment.DIRECTORY_PICTURES + "/ScanLite", MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
    }

    public static String saveTextToDownloads(Context ctx, File f, String name, String mime) {
        return copyToPublic(ctx, f, name, mime,
                Environment.DIRECTORY_DOWNLOADS + "/ScanLite", MediaStore.Downloads.EXTERNAL_CONTENT_URI);
    }

    /**
     * 分享文件到第三方应用（微信 / QQ / 钉钉 / 邮件 / 网盘等，v2.9 增强）。
     * 关键点：
     *  1) ClipData 带上 Uri（部分接收方只看 ClipData 才取得到文件）；
     *  2) 逐包 grantUriPermission（Android 4.4~9 的微信/QQ 需要显式按包授权）；
     *  3) FLAG_GRANT_READ_URI_PERMISSION 同时挂到 ACTION_SEND 与 chooser；
     *  4) 同时提供 ACTION_SEND_MULTIPLE 不作为默认，仅单个文件走 SEND。
     */
    public static void shareFile(Context ctx, File f, String mime, String title) {
        Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", f);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(mime);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newUri(ctx.getContentResolver(), f.getName(), uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            java.util.List<android.content.pm.ResolveInfo> res = ctx.getPackageManager()
                    .queryIntentActivities(send, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            for (android.content.pm.ResolveInfo ri : res) {
                String pkg = ri.activityInfo.packageName;
                if (pkg != null && !pkg.equals(ctx.getPackageName())) {
                    ctx.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }
            }
        } catch (Throwable ignored) { }
        Intent chooser = Intent.createChooser(send, title);
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ctx.startActivity(chooser);
        } catch (Throwable t) {
            // 兼容极少数没有 chooser 的环境
            try {
                ctx.startActivity(send);
            } catch (Throwable t2) {
                android.widget.Toast.makeText(ctx, "没有可用于分享的应用", android.widget.Toast.LENGTH_SHORT).show();
            }
        }
    }

    public static void openFile(Context ctx, File f, String mime) {
        Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", f);
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, mime);
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(view);
    }
}
