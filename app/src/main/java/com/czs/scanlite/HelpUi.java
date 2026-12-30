package com.czs.scanlite;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 统一的使用说明与 GPL-3.0 许可证入口（首页 / 页面页共用，保证合规文案不漂移）。 */
public final class HelpUi {
    private HelpUi() { }

    public static final String HELP_TEXT =
            "• 找边、透视矫正、滤镜、计数均在本机完成，不联网，照片不上传。\n\n"
            + "• 扫描文件：单页拍完可拖角微调；多页连拍会自动裁切入页，同一个文档的页面统一收在底部「文档」里，"
            + "可继续追加页面、重命名、导出图片、导出 PDF 并直接分享到微信 / QQ 等应用。"
            + "新文档会自动识别首页标题当文档名，不满意可点文档详情里的标题或菜单里的「重命名」改。\n\n"
            + "• 相机里的「自动拍」打开后边框稳定会自动按下快门；识别框已做平滑与防跳处理，短暂遮挡不会闪断。\n\n"
            + "• 扫描计数支持数签子、数钢管、数人；结果可手点增删，灵敏度可调。\n\n"
            + "• 文字识别使用系统内置离线中文模型（首次稍慢），结果可复制、导出 TXT / Word。\n\n"
            + "• 需要云端大模型的能力（拍照翻译、提取表格、去水印、老照片修复、证件照换底、屏幕录制等）"
            + "不包含在本机版本中。";

    public static void showHelp(Activity act) {
        new AlertDialog.Builder(act)
                .setTitle("使用说明")
                .setMessage(HELP_TEXT + act.getString(R.string.license_short))
                .setNegativeButton("查看开源许可", (d, w) -> showFullLicense(act))
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 展示随包附带的 GPL-3.0 许可证全文（§4：每份副本须附许可证全文）。 */
    public static void showFullLicense(Activity act) {
        String text = "";
        try (InputStream in = act.getResources().openRawResource(R.raw.gpl_3_0)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            text = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception ignored) { }
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTextColor(Ui.color("#24211E"));
        int pad = (int) (16 * act.getResources().getDisplayMetrics().density);
        ScrollView sv = new ScrollView(act);
        sv.setPadding(pad, pad, pad, pad);
        sv.addView(tv);
        new AlertDialog.Builder(act)
                .setTitle("GNU GPL v3.0 许可证全文")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }
}
