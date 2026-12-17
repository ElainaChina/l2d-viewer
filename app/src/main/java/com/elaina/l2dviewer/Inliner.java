package com.elaina.l2dviewer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.Iterator;
import java.util.Locale;

/**
 * 把 model3.json 里点名的贴图和子 json 直接塞进 json 本身（data: URI），
 * 这样模型加载时不需要再按相对路径去取任何一张图——路径解析、跨域、流读取全都绕过去了。
 *
 * 这个思路来自 ImDuck42/Live2D-Viewer（MIT）：它在浏览器里用 JSZip 解压后把每个文件转成 data URI，
 * 再整体喂给 Live2DModel.from()。我们在原生侧把 zip 解好了，所以只用做「拼 json」这一步。
 *
 * .moc3 / 音频不内联：它们体积大，而且从网络流读取是正常的（能建模说明 moc3 已读到）。
 */
final class Inliner {

    private static final String TAG = "L2dInliner";
    private static final int MAX_INLINE = 24 * 1024 * 1024;

    private Inliner() {}

    /** 生成（或复用）内联版 model3.json，返回文件；失败返回 null。 */
    static File get(L2dStore.Model m, int maxTex) {
        File hit = build(m, maxTex);
        if (hit != null) return hit;
        // 原图内联失败（多半是内存不够），退到 2048 / 1024 再试，保证有图可看
        int[] fallback = {2048, 1024};
        for (int cap : fallback) {
            if (maxTex != 0 && cap >= maxTex) continue;
            File f = build(m, cap);
            if (f != null) {
                Log.w(TAG, "fallback to " + cap);
                return f;
            }
        }
        return null;
    }

    private static File build(L2dStore.Model m, int maxTex) {
        File out = new File(m.dir, ".inline-" + maxTex + ".json");
        if (out.isFile() && out.length() > 0 && out.lastModified() >= m.entry.lastModified()) return out;
        try {
            JSONObject json = new JSONObject(Text.read(m.entry));
            File base = m.entry.getParentFile();
            walk(json, base, maxTex);
            String s = json.toString();
            Text.write(out, s);
            Log.i(TAG, "inline " + out.getName() + " " + (out.length() / 1024) + "KB");
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "inline failed: " + t);
            return null;
        }
    }

    private static void walk(Object node, File base, int maxTex) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = o.opt(k);
                if (v instanceof String) {
                    String uri = asUri((String) v, base, maxTex);
                    if (uri != null) {
                        try {
                            o.put(k, uri);
                        } catch (Throwable ignored) {
                        }
                    }
                } else {
                    walk(v, base, maxTex);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                Object v = a.opt(i);
                if (v instanceof String) {
                    String uri = asUri((String) v, base, maxTex);
                    if (uri != null) {
                        try {
                            a.put(i, uri);
                        } catch (Throwable ignored) {
                        }
                    }
                } else {
                    walk(v, base, maxTex);
                }
            }
        }
    }

    private static String asUri(String value, File base, int maxTex) {
        if (value == null || value.isEmpty()) return null;
        if (value.startsWith("data:") || value.startsWith("http://") || value.startsWith("https://")) return null;
        String rel = value.replace('\\', '/');
        if (rel.contains("..")) return null;
        File f = new File(base, rel);
        if (!f.isFile()) return null;
        String lower = rel.toLowerCase(Locale.US);
        if (lower.endsWith(".moc3") || lower.endsWith(".wav") || lower.endsWith(".mp3")) return null;
        try {
            byte[] raw;
            String mime;
            if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")) {
                if (f.length() > MAX_INLINE) return null;
                raw = maxTex > 0 ? shrink(f, maxTex) : null;
                if (raw == null) raw = bytes(f);
                mime = "image/png";
            } else if (lower.endsWith(".json")) {
                if (f.length() > 4 * 1024 * 1024) return null;
                raw = bytes(f);
                mime = "application/json";
            } else {
                return null;
            }
            return "data:" + mime + ";base64," + Base64.encodeToString(raw, Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] shrink(File f, int cap) {
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), b);
            int max = Math.max(b.outWidth, b.outHeight);
            if (max <= 0 || max <= cap) return null;
            int sample = 1;
            while (max / sample > cap) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (bm == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, bos);
            int w = bm.getWidth(), h = bm.getHeight();
            bm.recycle();
            Log.i(TAG, "tex " + f.getName() + " " + max + " -> " + w);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] bytes(File f) throws Exception {
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(1024, f.length()));
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }
}
