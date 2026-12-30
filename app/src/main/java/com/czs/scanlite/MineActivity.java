package com.czs.scanlite;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

/** 我的（底部第三 Tab）：把「使用说明 / 开源许可」降为二级入口，一级只留给扫描与文档。 */
public class MineActivity extends AppCompatActivity {

    private LinearLayout tabHome, tabDocs, tabMine;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mine);

        tabHome = findViewById(R.id.tabHome);
        tabDocs = findViewById(R.id.tabDocs);
        tabMine = findViewById(R.id.tabMine);

        View rowHelp = findViewById(R.id.rowHelp);
        View rowLicense = findViewById(R.id.rowLicense);
        View rowPrivacy = findViewById(R.id.rowPrivacy);
        View rowAbout = findViewById(R.id.rowAbout);

        Ui.press(rowHelp);
        Ui.press(rowLicense);
        Ui.press(rowPrivacy);
        Ui.press(rowAbout);
        Ui.tabPress(tabHome);
        Ui.tabPress(tabDocs);
        Ui.tabPress(tabMine);
        Ui.tint((ImageView) findViewById(R.id.ivHelp), Ui.color("#24211E"));

        rowHelp.setOnClickListener(v -> HelpUi.showHelp(this));
        rowLicense.setOnClickListener(v -> HelpUi.showFullLicense(this));
        rowPrivacy.setOnClickListener(v -> showPrivacy());
        rowAbout.setOnClickListener(v -> showAbout());

        tabHome.setOnClickListener(v -> {
            Intent i = new Intent(this, HomeActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
            finish();
        });
        tabDocs.setOnClickListener(v -> {
            startActivity(new Intent(this, DocsActivity.class));
            finish();
        });
        tabMine.setOnClickListener(v -> { /* 当前页 */ });

        selectTab(2);

        TextView tvStorage = findViewById(R.id.tvStorage);
        TextView tvVersion = findViewById(R.id.tvVersion);
        try {
            int docs = DocStore.list(this).size();
            int pages = DocStore.totalPages(this);
            tvStorage.setText("本机已有 " + docs + " 份文档 · " + pages + " 页，不联网不上传");
        } catch (Throwable ignored) { }
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (vn != null) tvVersion.setText("v" + vn + " · 纯离线扫描");
        } catch (Throwable ignored) { }
        Ui.stagger(findViewById(R.id.mineContent));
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

    private void showPrivacy() {
        new AlertDialog.Builder(this)
                .setTitle("存储与隐私")
                .setMessage("• 所有扫描页与文档只保存在手机本机（应用私有目录），不会上传，应用不申请网络权限。\n\n"
                        + "• 导出的 PDF / 图片由你主动操作写入「下载/ScanLite」或「相册/ScanLite」，分享时由系统应用选择器交给第三方应用。\n\n"
                        + "• 卸载应用会清空本机文档；需要保留请先导出。")
                .setPositiveButton("知道了", null)
                .show();
    }

    private void showAbout() {
        String vn = "2.9";
        try {
            String n = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (n != null) vn = n;
        } catch (Throwable ignored) { }
        new AlertDialog.Builder(this)
                .setTitle("关于轻扫")
                .setMessage("轻扫 v" + vn + "\n\n"
                        + "纯离线文档扫描：找边裁切、滤镜美化、多页文档管理、批量导出与分享 PDF、离线识字、扫描计数。\n\n"
                        + "四角检测与裁切基于本机 OpenCV，文档分割使用 FairScan（GPL-3.0，本地微调版）与 SmartDoc 数据（CC BY 4.0），详见「开源许可与致谢」。")
                .setPositiveButton("知道了", null)
                .show();
    }
}
