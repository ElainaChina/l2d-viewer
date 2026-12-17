package com.elaina.l2dviewer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.List;

/**
 * 一个页面只干一件事：把 Live2D 模型显示出来，并把关键参数摆在屏幕上。
 * 顶部那排按钮就是调试开关——改一个参数立刻重载，用来定位黑剪影。
 */
public class MainActivity extends Activity implements Player.Listener {

    private static final int REQ_ZIP = 1001;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private L2dStore store;
    private Player player;
    private TextView title;
    private TextView status;
    private LinearLayout bar;

    private List<L2dStore.Model> models;
    private L2dStore.Model current;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new L2dStore(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#F2F3F5"));

        player = new Player(this, store);
        player.setListener(this);
        root.addView(player, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bar = buildBar();
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP;
        root.addView(bar, blp);

        setContentView(root);
        refreshModels();
    }

    private LinearLayout buildBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(Color.parseColor("#D9000000"));
        wrap.setPadding(dp(10), dp(10), dp(10), dp(8));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setTextSize(14f);
        title.setText("未导入模型");
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button hide = smallButton("收起");
        hide.setOnClickListener(v -> bar.setVisibility(View.GONE));
        head.addView(hide);
        wrap.addView(head);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);

        row.addView(button("导入 ZIP", v -> pickZip()));
        row.addView(button("切换", v -> cycleModel()));
        row.addView(button("重载", v -> player.reload()));
        row.addView(button("删除", v -> deleteCurrent()));
        row.addView(button("分辨率", v -> cycleResolution()));
        row.addView(button("抗锯齿", v -> toggleAA()));
        row.addView(button("贴图", v -> cycleTex()));
        row.addView(button("内联", v -> toggleInline()));
        row.addView(button("清晰", v -> toggleNative()));
        row.addView(button("复位", v -> player.resetView()));

        hs.addView(row);
        wrap.addView(hs);

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#B3FFFFFF"));
        status.setTextSize(10f);
        status.setPadding(0, dp(6), 0, 0);
        status.setText("舞台自检：—");
        wrap.addView(status);
        return wrap;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12f);
        b.setAllCaps(false);
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(6), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private Button smallButton(String text) {
        Button b = button(text, v -> { });
        b.setTextSize(11f);
        return b;
    }

    /* ---------------------------------------------------------------- 列表与加载 */

    private void refreshModels() {
        models = store.list();
        if (models.isEmpty()) {
            current = null;
            title.setText("未导入模型 · 点「导入 ZIP」选一个含 .model3.json 的压缩包");
            player.load(null);
            return;
        }
        current = store.active();
        if (current == null) current = models.get(0);
        store.activeId(current.id);
        showCurrent();
    }

    private void showCurrent() {
        if (current == null) return;
        title.setText(current.name + "　(" + (models.indexOf(current) + 1) + "/" + models.size() + ")");
        player.load(current);
        List<String> gone = L2dStore.missing(current);
        if (!gone.isEmpty()) {
            status.setText("模型缺文件：" + android.text.TextUtils.join("、", gone.subList(0, Math.min(3, gone.size())))
                    + (gone.size() > 3 ? " 等 " + gone.size() + " 个" : ""));
        } else {
            status.setText("舞台自检：加载中…");
        }
    }

    private void cycleModel() {
        if (models == null || models.size() < 2) {
            toast("只有一个模型");
            return;
        }
        int i = models.indexOf(current);
        current = models.get((i + 1) % models.size());
        store.activeId(current.id);
        showCurrent();
    }

    private void deleteCurrent() {
        if (current == null) {
            toast("没有可删的模型");
            return;
        }
        final String name = current.name;
        store.remove(current.id);
        toast("已删除「" + name + "」");
        refreshModels();
        if (current == null) player.load(null);
    }

    /* ---------------------------------------------------------------- 开关 */

    private void cycleResolution() {
        float r = store.resolution();
        // 顺序：跟随屏幕 → 2x → 1.5x → 1x
        float next = r <= 0 ? 2f : (r == 2f ? 1.5f : (r == 1.5f ? 1f : 0f));
        store.resolution(next);
        toast(next <= 0
                ? "渲染分辨率 跟随屏幕（" + fmt(getResources().getDisplayMetrics().density) + "x）"
                : "渲染分辨率 " + next + "x");
        player.reload();
    }

    private void toggleNative() {
        boolean next = !store.nativePixels();
        store.nativePixels(next);
        toast(next ? "清晰优先：模型最多 1:1，不再放大" : "铺满优先：放大到填满屏幕");
        L2dStore.Model m = store.active();
        if (m != null) player.load(m);
    }

    private String fmt(float v) {
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    private void toggleAA() {
        boolean next = !store.antialias();
        store.antialias(next);
        toast("抗锯齿 " + (next ? "开" : "关"));
        player.reload();
    }

    private void toggleInline() {
        boolean next = !store.inline();
        store.inline(next);
        toast(next ? "内联加载（贴图塞进 json）" : "直连加载（按路径取图）");
        L2dStore.Model m = store.active();
        if (m != null) player.load(m);
    }

    private void cycleTex() {
        int t = store.maxTex();
        int next = t == 0 ? 2048 : (t == 2048 ? 1024 : (t == 1024 ? 512 : 0));
        store.maxTex(next);
        toast("贴图上限 " + (next == 0 ? "原始尺寸" : next + "px"));
        player.reload();
    }

    /* ---------------------------------------------------------------- 导入 */

    private void pickZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_ZIP);
        } catch (Throwable t) {
            toast("没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_ZIP || resultCode != RESULT_OK || data == null) return;
        final Uri uri = data.getData();
        if (uri == null) return;
        final String name = displayName(uri);
        toast("开始导入…");
        new Thread(() -> {
            try {
                L2dStore.Model m = store.importZip(() -> {
                    try {
                        return getContentResolver().openInputStream(uri);
                    } catch (Exception e) {
                        return null;
                    }
                }, name);
                store.activeId(m.id);
                ui.post(() -> {
                    toast("导入成功：" + m.name);
                    refreshModels();
                });
            } catch (Throwable t) {
                ui.post(() -> toast("导入失败：" + (t.getMessage() == null ? t.toString() : t.getMessage())));
            }
        }).start();
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String s = c.getString(i);
                    if (s != null && !s.isEmpty()) return s;
                }
            }
        } catch (Throwable ignored) {
        }
        return "model.zip";
    }

    /* ---------------------------------------------------------------- 回调 */

    @Override
    public void onStat(String line) {
        runOnUiThread(() -> status.setText("舞台自检：" + line));
    }

    @Override
    public void onWarn(String line) {
        runOnUiThread(() -> {
            status.setText("⚠ " + line);
            toast(line);
        });
    }

    @Override
    public void onBackPressed() {
        if (bar != null && bar.getVisibility() != View.VISIBLE) {
            bar.setVisibility(View.VISIBLE);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        player.release();
        super.onDestroy();
    }

    /* ---------------------------------------------------------------- 小工具 */

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
