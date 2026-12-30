package com.czs.scanlite;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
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

/** 文档列表（底部「文档」Tab）：按文档管理批量扫描结果。 */
public class DocsActivity extends AppCompatActivity implements DocAdapter.Listener {

    private RecyclerView recycler;
    private TextView tvSub;
    private View emptyBox;
    private LinearLayout tabHome, tabDocs, tabMine;
    private final List<DocStore.Doc> docs = new ArrayList<>();
    private DocAdapter adapter;
    private ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_docs);

        recycler = findViewById(R.id.recycler);
        tvSub = findViewById(R.id.tvSub);
        emptyBox = findViewById(R.id.emptyBox);
        View btnNew = findViewById(R.id.btnNew);
        tabHome = findViewById(R.id.tabHome);
        tabDocs = findViewById(R.id.tabDocs);
        tabMine = findViewById(R.id.tabMine);

        executor = Executors.newSingleThreadExecutor();
        adapter = new DocAdapter(this);
        recycler.setLayoutManager(new GridLayoutManager(this, 2));
        recycler.setAdapter(adapter);

        Ui.press(btnNew);
        Ui.tabPress(tabHome);
        Ui.tabPress(tabDocs);
        Ui.tabPress(tabMine);

        btnNew.setOnClickListener(v -> newDocument());
        tabHome.setOnClickListener(v -> goHome());
        tabDocs.setOnClickListener(v -> { /* 当前页 */ });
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
        LinearLayout[] tabs = {tabHome, tabDocs, tabMine};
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
        if (!isFinishing() && !isDestroyed()) reload();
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
        docs.clear();
        docs.addAll(DocStore.list(this));
        adapter.submit(docs);
        int pages = 0;
        for (DocStore.Doc d : docs) pages += d.pages.size();
        tvSub.setText("共 " + docs.size() + " 份 · " + pages + " 页");
        boolean empty = docs.isEmpty();
        emptyBox.setVisibility(empty ? View.VISIBLE : View.GONE);
        recycler.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /** 新建文档并直接进入多页连拍。 */
    private void newDocument() {
        DocStore.newDoc(this);
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("mode", "doc");
        i.putExtra("scanMode", "multi");
        startActivity(i);
    }

    @Override
    public void onOpen(DocStore.Doc doc) {
        DocStore.setCurrent(this, doc.id);
        Intent i = new Intent(this, DocDetailActivity.class);
        i.putExtra("docId", doc.id);
        startActivity(i);
    }

    @Override
    public void onMenu(DocStore.Doc doc) {
        String[] items = {"打开", "重命名", "分享 PDF", "删除文档"};
        new AlertDialog.Builder(this)
                .setTitle(doc.title)
                .setItems(items, (d, which) -> {
                    if (which == 0) onOpen(doc);
                    else if (which == 1) rename(doc);
                    else if (which == 2) sharePdf(doc);
                    else confirmDelete(doc);
                })
                .show();
    }

    private void rename(DocStore.Doc doc) {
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

    private void confirmDelete(DocStore.Doc doc) {
        new AlertDialog.Builder(this)
                .setTitle("删除文档？")
                .setMessage("「" + doc.title + "」的 " + doc.pages.size() + " 页会被删除（已导出的文件不受影响）。")
                .setPositiveButton("删除", (d, w) -> {
                    DocStore.deleteDoc(this, doc.id);
                    Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 列表页直接生成 PDF 并分享到微信等第三方应用。 */
    private void sharePdf(DocStore.Doc doc) {
        final List<File> pages = DocStore.pagesOf(this, doc.id);
        if (pages.isEmpty()) return;
        final String title = doc.title;
        Toast.makeText(this, "正在生成 PDF…", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try {
                String name = title.replaceAll("[\\\\/:*?\"<>|\\s]+", "_")
                        + "_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".pdf";
                if (name.startsWith("_")) name = "ScanLite" + name;
                if (name.length() > 64) name = name.substring(name.length() - 64);
                File dir = new File(getCacheDir(), "export");
                if (!dir.exists()) dir.mkdirs();
                File pdf = new File(dir, name);
                ExportUtil.buildPdfFromFiles(getApplicationContext(), pages, pdf);
                int written = ExportUtil.savePdfToDownloads(getApplicationContext(), pdf, name) != null ? 1 : 0;
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    ExportUtil.shareFile(DocsActivity.this, pdf, "application/pdf", "分享 PDF 到…");
                });
            } catch (Throwable t) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(DocsActivity.this, "生成 PDF 失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) executor.shutdownNow();
    }
}
