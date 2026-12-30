package com.czs.scanlite;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 文档详情：一个文档内的页面网格 + 继续扫描 / 导出图片 / 导出分享 PDF / 重命名 / 删除。 */
public class DocDetailActivity extends AppCompatActivity implements PageAdapter.Listener {

    private static final String TAG = "ScanLite";

    private RecyclerView recycler;
    private TextView tvTitle, tvCount, emptyHint, btnExportPdf, btnExportJpg;
    private LinearLayout tabHome, tabPages, tabMine;
    private String docId;
    private DocStore.Doc doc;
    private final List<File> pages = new ArrayList<>();
    private PageAdapter adapter;
    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_doc_detail);

        docId = getIntent().getStringExtra("docId");
        if (docId == null) docId = DocStore.current(this).id;
        doc = DocStore.get(this, docId);
        if (doc == null) {
            finish();
            return;
        }
        DocStore.setCurrent(this, doc.id);

        recycler = findViewById(R.id.recycler);
        tvTitle = findViewById(R.id.tvTitle);
        tvCount = findViewById(R.id.tvCount);
        emptyHint = findViewById(R.id.emptyHint);
        btnExportPdf = findViewById(R.id.btnExportPdf);
        btnExportJpg = findViewById(R.id.btnExportJpg);
        TextView btnAdd = findViewById(R.id.btnAdd);
        View btnBack = findViewById(R.id.btnBack);
        TextView btnMore = findViewById(R.id.btnMore);

        tabHome = findViewById(R.id.tabHome);
        tabPages = findViewById(R.id.tabPages);
        tabMine = findViewById(R.id.tabMine);

        executor = Executors.newSingleThreadExecutor();
        adapter = new PageAdapter(this);
        recycler.setLayoutManager(new GridLayoutManager(this, 2));
        recycler.setAdapter(adapter);

        Ui.press(btnBack);
        Ui.press(btnAdd);
        Ui.press(btnMore);
        Ui.press(btnExportPdf);
        Ui.press(btnExportJpg);
        Ui.tabPress(tabHome);
        Ui.tabPress(tabPages);
        Ui.tabPress(tabMine);
        Ui.tint((ImageView) btnBack, Ui.color("#24211E"));

        btnBack.setOnClickListener(v -> finish());
        btnAdd.setOnClickListener(v -> {
            // 继续往本文档追加页面（多页连拍）
            DocStore.setCurrent(this, doc.id);
            Intent i = new Intent(this, MainActivity.class);
            i.putExtra("mode", "doc");
            i.putExtra("scanMode", "multi");
            startActivity(i);
        });
        btnMore.setOnClickListener(v -> showMoreMenu());
        // v3.0：点标题直接改名（自动 OCR 起的名字不满意时可改）
        tvTitle.setOnClickListener(v -> renameDoc());
        btnExportPdf.setOnClickListener(v -> exportPdf());
        btnExportJpg.setOnClickListener(v -> exportJpgs());

        tabHome.setOnClickListener(v -> goHome());
        tabPages.setOnClickListener(v -> {
            Intent i = new Intent(this, DocsActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
            finish();
        });
        tabMine.setOnClickListener(v -> {
            startActivity(new Intent(this, MineActivity.class));
            finish();
        });
        selectTab(1);
    }

    private void goHome() {
        Intent i = new Intent(this, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    private void selectTab(int idx) {
        LinearLayout[] tabs = {tabHome, tabPages, tabMine};
        for (int i = 0; i < tabs.length; i++) {
            LinearLayout t = tabs[i];
            boolean active = i == idx;
            t.setBackgroundResource(active ? R.drawable.bg_tab_pill : 0);
            int color = active ? Ui.color("#24211E") : Ui.color("#7A736C");
            for (int k = 0; k < t.getChildCount(); k++) {
                View c = t.getChildAt(k);
                if (c instanceof ImageView) Ui.tint((ImageView) c, color);
                else if (c instanceof TextView) ((TextView) c).setTextColor(color);
            }
        }
    }

    private final DocStore.TitleListener titleListener = (id, title) -> {
        if (id != null && id.equals(docId) && !isFinishing() && !isDestroyed()) reload();
    };

    @Override
    protected void onResume() {
        super.onResume();
        selectTab(1);
        DocStore.addTitleListener(titleListener);
        reload();
    }

    @Override
    protected void onPause() {
        super.onPause();
        DocStore.removeTitleListener(titleListener);
    }

    private void reload() {
        doc = DocStore.get(this, docId);
        if (doc == null) {
            finish();
            return;
        }
        pages.clear();
        pages.addAll(doc.pages);
        adapter.submit(pages);
        tvTitle.setText(doc.title);
        tvCount.setText("共 " + pages.size() + " 页 · " + doc.dateLabel());
        emptyHint.setVisibility(pages.isEmpty() ? View.VISIBLE : View.GONE);
        recycler.setVisibility(pages.isEmpty() ? View.GONE : View.VISIBLE);
        boolean empty = pages.isEmpty();
        btnExportPdf.setEnabled(!empty);
        btnExportJpg.setEnabled(!empty);
        btnExportPdf.setAlpha(empty ? 0.5f : 1f);
        btnExportJpg.setAlpha(empty ? 0.5f : 1f);
    }

    @Override
    public void onDelete(int position) {
        if (position < 0 || position >= pages.size()) return;
        DocStore.deletePage(this, doc, pages.get(position));
        reload();
    }

    @Override
    public void onOpen(int position) {
        if (position < 0 || position >= pages.size()) return;
        Intent i = new Intent(this, PageViewActivity.class);
        i.putExtra("path", pages.get(position).getAbsolutePath());
        startActivity(i);
    }

    private void showMoreMenu() {
        String[] items = {"重命名文档", "分享 PDF", "删除文档"};
        new AlertDialog.Builder(this)
                .setTitle(doc.title)
                .setItems(items, (d, which) -> {
                    if (which == 0) renameDoc();
                    else if (which == 1) exportPdf();
                    else confirmDeleteDoc();
                })
                .show();
    }

    private void renameDoc() {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setText(doc.title);
        et.setSelection(et.getText().length());
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        et.setPadding(pad, pad / 2, pad, pad / 2);
        new AlertDialog.Builder(this)
                .setTitle("重命名文档")
                .setView(et)
                .setPositiveButton("确定", (d, w) -> {
                    DocStore.rename(this, doc, et.getText().toString());
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteDoc() {
        new AlertDialog.Builder(this)
                .setTitle("删除文档？")
                .setMessage("「" + doc.title + "」的 " + docsPageCount() + " 页会被删除（已导出的文件不受影响）。")
                .setPositiveButton("删除", (d, w) -> {
                    DocStore.deleteDoc(this, doc.id);
                    Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                    finish();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int docsPageCount() {
        List<File> ps = DocStore.pagesOf(this, doc.id);
        return ps.isEmpty() ? pages.size() : ps.size();
    }

    // ---------------- 导出 PDF / 分享 ----------------

    private void exportPdf() {
        if (pages.isEmpty()) return;
        btnExportPdf.setEnabled(false);
        final List<File> snapshot = new ArrayList<>(pages);
        final String title = doc.title;
        executor.execute(() -> {
            try {
                String name = sanitize(title) + "_"
                        + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".pdf";
                File dir = new File(getCacheDir(), "export");
                if (!dir.exists()) dir.mkdirs();
                File pdf = new File(dir, name);
                ExportUtil.buildPdfFromFiles(getApplicationContext(), snapshot, pdf);
                String savedPath = ExportUtil.savePdfToDownloads(getApplicationContext(), pdf, name);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    btnExportPdf.setEnabled(true);
                    showExportDialog(pdf, savedPath);
                });
            } catch (Throwable t) {
                Log.e(TAG, "export pdf failed", t);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    btnExportPdf.setEnabled(true);
                    Toast.makeText(DocDetailActivity.this, "导出失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private static String sanitize(String s) {
        if (s == null) return "ScanLite";
        String t = s.replaceAll("[\\\\/:*?\"<>|\\s]+", "_").trim();
        if (t.isEmpty()) return "ScanLite";
        return t.length() > 24 ? t.substring(0, 24) : t;
    }

    private void showExportDialog(File pdf, String savedPath) {
        String msg = savedPath != null
                ? "已保存到 " + savedPath + "\n\n也可以直接分享到微信、QQ 等应用。"
                : "文件已生成（未写入下载目录）：\n" + pdf.getAbsolutePath();
        new AlertDialog.Builder(this)
                .setTitle("导出成功")
                .setMessage(msg)
                .setPositiveButton("分享给好友", (d, w) -> ExportUtil.shareFile(this, pdf, "application/pdf", "分享 PDF"))
                .setNeutralButton("打开", (d, w) -> {
                    try {
                        ExportUtil.openFile(DocDetailActivity.this, pdf, "application/pdf");
                    } catch (Throwable t) {
                        Toast.makeText(DocDetailActivity.this, "没有可打开 PDF 的应用", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    // ---------------- 导出图片 ----------------

    private void exportJpgs() {
        if (pages.isEmpty()) return;
        btnExportJpg.setEnabled(false);
        final List<File> snapshot = new ArrayList<>(pages);
        executor.execute(() -> {
            int ok = 0;
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            for (int i = 0; i < snapshot.size(); i++) {
                String saved = ExportUtil.saveImageToPictures(getApplicationContext(), snapshot.get(i),
                        "Scan_" + ts + "_" + (i + 1) + ".jpg");
                if (saved != null) ok++;
            }
            final int count = ok;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                btnExportJpg.setEnabled(true);
                Toast.makeText(DocDetailActivity.this,
                        "已保存 " + count + " 张图片到 相册/ScanLite", Toast.LENGTH_LONG).show();
            });
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) executor.shutdownNow();
    }
}
