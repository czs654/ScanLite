package com.czs.scanlite;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 兼容层（v2.9）：旧代码里的“当前页面暂存”现在等价于 DocStore 的“当前文档”。
 * 新代码请直接用 DocStore。
 */
public class SessionStore {

    public static File addPage(Context c, Bitmap bmp) {
        return DocStore.addPage(c, DocStore.current(c), bmp);
    }

    public static List<File> pages(Context c) {
        return new ArrayList<>(DocStore.current(c).pages);
    }

    public static void delete(Context c, File f) {
        DocStore.deletePage(c, DocStore.current(c), f);
    }

    public static void clear(Context c) {
        DocStore.clearPages(c, DocStore.current(c));
    }
}
