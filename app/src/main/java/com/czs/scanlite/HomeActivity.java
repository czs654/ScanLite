package com.czs.scanlite;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.util.List;

/** 首页：底部常驻三 Tab + 主扫描卡 + 6 宫格功能 + 最近扫描。 */
public class HomeActivity extends AppCompatActivity {

    public static final String MODE_DOC = "doc";
    public static final String MODE_OCR = "ocr";
    public static final String MODE_ID = "id";

    private LinearLayout tabHome, tabDocs, tabMine;
    private TextView tabDocsBadge;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        tabHome = findViewById(R.id.tabHome);
        tabDocs = findViewById(R.id.tabDocs);
        tabMine = findViewById(R.id.tabMine);
        tabDocsBadge = findViewById(R.id.tabPagesBadge);

        View btnScan = findViewById(R.id.btnScan);
        Ui.press(btnScan);
        btnScan.setOnClickListener(v -> startCapture(MODE_DOC, "single", null));

        View btnMultiQuick = findViewById(R.id.btnMultiQuick);
        Ui.press(btnMultiQuick);
        btnMultiQuick.setOnClickListener(v -> startCapture(MODE_DOC, "multi", null));

        // 统一 6 宫格：线性图标 + 暖纸底，去掉彩色单字块
        GridLayout grid = findViewById(R.id.gridCommon);
        addTool(grid, R.drawable.ic_text, "提取文字", v -> startCapture(MODE_OCR, null, null));
        addTool(grid, R.drawable.ic_count, "扫描计数", v ->
                startActivity(new Intent(this, CountActivity.class)));
        addTool(grid, R.drawable.ic_id, "扫描证件", v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.putExtra("mode", MODE_ID).putExtra("side", "front");
            startActivity(i);
        });
        addTool(grid, R.drawable.ic_pdf, "图片转PDF", v -> {
            Intent i = new Intent(this, LongImageActivity.class);
            i.putExtra("type", "pdf");
            startActivity(i);
        });
        addTool(grid, R.drawable.ic_long, "合并长图", v -> {
            Intent i = new Intent(this, LongImageActivity.class);
            i.putExtra("type", "long");
            startActivity(i);
        });
        addTool(grid, R.drawable.ic_clean, "去手写", v ->
                startCapture(MODE_DOC, "single", "DEHAND"));

        View recentMore = findViewById(R.id.recentMore);
        Ui.press(recentMore);
        recentMore.setOnClickListener(v -> startActivity(new Intent(this, DocsActivity.class)));

        Ui.tabPress(tabHome);
        Ui.tabPress(tabDocs);
        Ui.tabPress(tabMine);
        tabHome.setOnClickListener(v -> { /* 当前页 */ });
        tabDocs.setOnClickListener(v -> startActivity(new Intent(this, DocsActivity.class)));
        tabMine.setOnClickListener(v -> startActivity(new Intent(this, MineActivity.class)));

        selectTab(0);
        Ui.stagger(findViewById(R.id.homeContent));

        // 首页空闲时后台预热分割模型，避免首次静态图检测多等约 1 秒
        new Thread(() -> DocDetector.warmUp(getApplicationContext()), "sl-model-warmup").start();
    }

    private void startCapture(String mode, String scanMode, String filter) {
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("mode", mode);
        if (scanMode != null) i.putExtra("scanMode", scanMode);
        if (filter != null) i.putExtra("filter", filter);
        startActivity(i);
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
                if (c.getId() == R.id.tabPagesBadge) continue;
                if (c instanceof ImageView) Ui.tint((ImageView) c, color);
                else if (c instanceof TextView) ((TextView) c).setTextColor(color);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        selectTab(0);
        refreshRecents();
    }

    /** 最近文档：取最近 8 份文档的封面做缩略图，空态显示提示。 */
    private void refreshRecents() {
        TextView empty = findViewById(R.id.recentEmpty);
        HorizontalScrollView scroll = findViewById(R.id.recentScroll);
        LinearLayout list = findViewById(R.id.recentList);
        final List<DocStore.Doc> docs = DocStore.list(this);

        int n = Math.min(docs.size(), 8);
        String badgeText = String.valueOf(docs.size());
        boolean changed = !badgeText.equals(tabDocsBadge.getText().toString());
        tabDocsBadge.setVisibility(docs.isEmpty() ? View.GONE : View.VISIBLE);
        tabDocsBadge.setText(badgeText);
        if (changed && !docs.isEmpty()) Ui.pulse(tabDocsBadge);

        list.removeAllViews();
        if (docs.isEmpty()) {
            empty.setVisibility(View.VISIBLE);
            scroll.setVisibility(View.GONE);
            return;
        }
        empty.setVisibility(View.GONE);
        scroll.setVisibility(View.VISIBLE);
        float d = getResources().getDisplayMetrics().density;
        for (int k = 0; k < n; k++) {
            final DocStore.Doc doc = docs.get(k);
            ImageView iv = new ImageView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (72 * d), (int) (94 * d));
            lp.setMargins((int) (4 * d), (int) (4 * d), (int) (4 * d), (int) (4 * d));
            iv.setLayoutParams(lp);
            iv.setBackgroundResource(R.drawable.bg_btn_light);
            int pad = (int) (3 * d);
            iv.setPadding(pad, pad, pad, pad);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            File cover = doc.cover();
            if (cover != null) {
                Bitmap b = ImageUtil.decodeFile(cover.getAbsolutePath(), 240);
                if (b != null) iv.setImageBitmap(b);
            }
            Ui.press(iv);
            iv.setOnClickListener(v -> {
                Intent i = new Intent(this, DocDetailActivity.class);
                i.putExtra("docId", doc.id);
                startActivity(i);
            });
            list.addView(iv);
        }
        if (docs.size() > n) {
            TextView tv = new TextView(this);
            tv.setText("+" + (docs.size() - n));
            tv.setTextColor(Ui.color("#7A736C"));
            tv.setTextSize(15);
            tv.setGravity(Gravity.CENTER);
            tv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (int) (94 * d)));
            tv.setPadding((int) (8 * d), 0, (int) (8 * d), 0);
            Ui.press(tv);
            tv.setOnClickListener(v -> startActivity(new Intent(this, DocsActivity.class)));
            list.addView(tv);
        }
    }

    private void addTool(GridLayout grid, int iconRes, String label, View.OnClickListener click) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(0, (int) (10 * d), 0, (int) (12 * d));
        Ui.press(cell);

        FrameLayout iconBox = new FrameLayout(this);
        int size = (int) (48 * d);
        iconBox.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        iconBox.setBackgroundResource(R.drawable.bg_icon_tile);
        ImageView icon = new ImageView(this);
        int is = (int) (22 * d);
        icon.setLayoutParams(new FrameLayout.LayoutParams(is, is, Gravity.CENTER));
        icon.setImageResource(iconRes);
        Ui.tint(icon, Ui.color("#24211E"));
        iconBox.addView(icon);
        cell.addView(iconBox);

        TextView tv = new TextView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (8 * d);
        tv.setLayoutParams(lp);
        tv.setText(label);
        tv.setTextColor(Ui.color("#24211E"));
        tv.setTextSize(13);
        tv.setSingleLine(true);
        cell.addView(tv);

        cell.setOnClickListener(click);

        GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
        gp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        gp.width = 0;
        gp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
        cell.setLayoutParams(gp);
        grid.addView(cell);
    }
}
