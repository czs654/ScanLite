package com.czs.scanlite;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import org.json.JSONObject;

import java.util.concurrent.CopyOnWriteArrayList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 文档库：批量扫描的多页按“文档”归组管理（v2.9）。
 * 存储：应用私有目录 files/docs/&lt;文档id&gt;/（p_*.jpg + meta.json），纯本地、不上云、不联网。
 *  - 多页连拍/单页保存都写入“当前文档”；
 *  - 旧版平铺在 files/pages/ 的页图首次启动时自动迁移成一份文档。
 */
public class DocStore {

    public static class Doc {
        public String id;
        public String title;
        public long createdAt;
        public long updatedAt;
        /** 用户手动重命名过 → 自动 OCR 标题不再覆盖。 */
        public boolean manualTitle = false;
        public final List<File> pages = new ArrayList<>();

        public File cover() {
            return pages.isEmpty() ? null : pages.get(0);
        }

        public String dateLabel() {
            return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(updatedAt));
        }
    }

    /** 自动 OCR 标题完成后通知界面（主线程回调）。 */
    public interface TitleListener {
        void onTitleChanged(String docId, String title);
    }

    private static final List<TitleListener> TITLE_LISTENERS = new CopyOnWriteArrayList<>();

    public static void addTitleListener(TitleListener l) {
        if (l != null && !TITLE_LISTENERS.contains(l)) TITLE_LISTENERS.add(l);
    }

    public static void removeTitleListener(TitleListener l) {
        TITLE_LISTENERS.remove(l);
    }

    private static void notifyTitle(final String id, final String title) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            for (TitleListener l : TITLE_LISTENERS) {
                try { l.onTitleChanged(id, title); } catch (Throwable ignored) { }
            }
        });
    }

    private static final String PREFS = "sl_docs";
    private static final String KEY_CURRENT = "current";
    private static final String KEY_MIGRATED = "migrated_v29";

    private DocStore() { }

    private static File root(Context c) {
        File d = new File(c.getFilesDir(), "docs");
        if (!d.exists()) //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        return d;
    }

    private static File dirOf(Context c, String id) {
        return new File(root(c), id);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 旧版平铺页 files/pages/*.jpg → 一份名为“我的扫描”的文档（只做一次）。 */
    private static void migrateIfNeeded(Context c) {
        if (prefs(c).getBoolean(KEY_MIGRATED, false)) return;
        File old = new File(c.getFilesDir(), "pages");
        File[] fs = old.listFiles((d, n) -> n.endsWith(".jpg"));
        if (fs != null && fs.length > 0) {
            Arrays.sort(fs, Comparator.comparing(File::getName));
            String id = "d_legacy_" + fs[0].lastModified();
            File dir = dirOf(c, id);
            if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            for (File f : fs) {
                File to = new File(dir, f.getName());
                if (!to.exists()) //noinspection ResultOfMethodCallIgnored
                    f.renameTo(to);
            }
            long created = fs[0].lastModified() > 0 ? fs[0].lastModified() : System.currentTimeMillis();
            saveMeta(c, id, "我的扫描", created, System.currentTimeMillis(), true);
            prefs(c).edit().putString(KEY_CURRENT, id).apply();
        }
        prefs(c).edit().putBoolean(KEY_MIGRATED, true).apply();
    }

    /** 全部文档（按最近更新倒序；空文档不展示）。 */
    public static synchronized List<Doc> list(Context c) {
        migrateIfNeeded(c);
        List<Doc> out = new ArrayList<>();
        File[] ds = root(c).listFiles(File::isDirectory);
        if (ds != null) {
            for (File d : ds) {
                Doc doc = load(c, d.getName());
                if (doc != null && !doc.pages.isEmpty()) out.add(doc);
            }
        }
        out.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return out;
    }

    public static synchronized Doc get(Context c, String id) {
        migrateIfNeeded(c);
        return id == null ? null : load(c, id);
    }

    /** 指定文档的页图片列表（不存在返回空表）。 */
    public static synchronized List<File> pagesOf(Context c, String id) {
        Doc d = id == null ? null : load(c, id);
        return d == null ? new ArrayList<>() : new ArrayList<>(d.pages);
    }

    /** 当前正在拍的文档；没有则新建一份。 */
    public static synchronized Doc current(Context c) {
        migrateIfNeeded(c);
        String id = prefs(c).getString(KEY_CURRENT, null);
        Doc d = id == null ? null : load(c, id);
        if (d == null) d = newDoc(c);
        return d;
    }

    /** 新建一份文档并设为当前文档。 */
    public static synchronized Doc newDoc(Context c) {
        migrateIfNeeded(c);
        long now = System.currentTimeMillis();
        String id = "d_" + now;
        String title = "扫描 " + new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(now));
        saveMeta(c, id, title, now, now, false);
        prefs(c).edit().putString(KEY_CURRENT, id).apply();
        Doc d = new Doc();
        d.id = id;
        d.title = title;
        d.createdAt = now;
        d.updatedAt = now;
        return d;
    }

    public static synchronized void setCurrent(Context c, String id) {
        prefs(c).edit().putString(KEY_CURRENT, id).apply();
    }

    public static synchronized File addPage(Context c, Doc doc, Bitmap bmp) {
        File dir = dirOf(c, doc.id);
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        File f = new File(dir, "p_" + System.currentTimeMillis() + "_"
                + (int) (Math.random() * 1000) + ".jpg");
        ImageUtil.saveJpeg(bmp, f, 92);
        doc.pages.add(f);
        doc.updatedAt = System.currentTimeMillis();
        saveMeta(c, doc);
        maybeAutoTitle(c, doc, f);
        return f;
    }

    public static synchronized void deletePage(Context c, Doc doc, File f) {
        if (f != null && f.exists()) //noinspection ResultOfMethodCallIgnored
            f.delete();
        doc.pages.remove(f);
        doc.updatedAt = System.currentTimeMillis();
        saveMeta(c, doc);
    }

    public static synchronized void clearPages(Context c, Doc doc) {
        for (File f : new ArrayList<>(doc.pages)) {
            if (f.exists()) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
        doc.pages.clear();
        doc.updatedAt = System.currentTimeMillis();
        saveMeta(c, doc);
    }

    public static synchronized void rename(Context c, Doc doc, String title) {
        if (title == null) return;
        String t = title.trim();
        if (t.isEmpty()) return;
        doc.title = t;
        doc.manualTitle = true;   // 手动重命名后不再被自动标题覆盖
        doc.updatedAt = System.currentTimeMillis();
        saveMeta(c, doc);
    }

    public static synchronized void deleteDoc(Context c, String id) {
        if (id == null) return;
        File dir = dirOf(c, id);
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
        if (id.equals(prefs(c).getString(KEY_CURRENT, null))) {
            prefs(c).edit().remove(KEY_CURRENT).apply();
        }
    }

    public static synchronized int totalPages(Context c) {
        int n = 0;
        for (Doc d : list(c)) n += d.pages.size();
        return n;
    }

    private static Doc load(Context c, String id) {
        File dir = dirOf(c, id);
        if (!dir.exists()) return null;
        Doc d = new Doc();
        d.id = id;
        d.title = "扫描文档";
        d.createdAt = d.updatedAt = dir.lastModified();
        try {
            String s = readAll(new File(dir, "meta.json"));
            JSONObject o = new JSONObject(s);
            d.title = o.optString("title", d.title);
            d.createdAt = o.optLong("createdAt", d.createdAt);
            d.updatedAt = o.optLong("updatedAt", d.updatedAt);
            d.manualTitle = o.optBoolean("manual", false);
        } catch (Throwable ignored) { }
        File[] ps = dir.listFiles((x, n) -> n.endsWith(".jpg"));
        if (ps != null) {
            Arrays.sort(ps, Comparator.comparing(File::getName));
            d.pages.addAll(Arrays.asList(ps));
        }
        return d;
    }

    private static void saveMeta(Context c, Doc d) {
        saveMeta(c, d.id, d.title, d.createdAt, d.updatedAt, d.manualTitle);
    }

    private static synchronized void saveMeta(Context c, String id, String title, long created, long updated, boolean manual) {
        File dir = dirOf(c, id);
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        try {
            JSONObject o = new JSONObject();
            o.put("title", title);
            o.put("createdAt", created);
            o.put("updatedAt", updated);
            o.put("manual", manual);
            try (FileOutputStream fo = new FileOutputStream(new File(dir, "meta.json"))) {
                fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) { }
    }

    /**
     * v3.0 自动标题：新文档首次存页后，后台用离线 OCR 读首页标题填进文档名。
     * 只在标题仍是默认「扫描 MM-dd HH:mm」且用户没有手动改名时执行；失败静默保留默认名。
     */
    /** 是否仍是新建时的默认名「扫描 MM-dd HH:mm」（v2.9 之前手动改过的名字即使以“扫描”开头也不算）。 */
    static boolean isDefaultTitle(String t) {
        return t != null && t.matches("^扫描 \\d{2}-\\d{2} \\d{2}:\\d{2}$");
    }

    private static void maybeAutoTitle(final Context c, final Doc doc, final File page) {
        if (doc == null || page == null || doc.manualTitle) return;
        if (!isDefaultTitle(doc.title)) return;
        final Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                Bitmap bmp = ImageUtil.decodeFile(page.getAbsolutePath(), 1400);
                if (bmp == null) return;
                String title;
                try {
                    title = OcrEngine.recognizeTitle(bmp);
                } finally {
                    bmp.recycle();
                }
                if (title == null || title.length() < 2) return;
                Doc fresh = get(app, doc.id);
                if (fresh == null || fresh.manualTitle) return;
                if (!isDefaultTitle(fresh.title)) return;
                fresh.title = title;
                fresh.updatedAt = System.currentTimeMillis();
                saveMeta(app, fresh);
                notifyTitle(fresh.id, title);
            } catch (Throwable ignored) { }
        }, "sl-autotitle");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static String readAll(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
        }
        return new String(b, StandardCharsets.UTF_8);
    }
}
