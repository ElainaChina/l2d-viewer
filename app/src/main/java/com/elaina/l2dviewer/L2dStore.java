package com.elaina.l2dviewer;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 模型仓库：filesDir/l2d/<id>/。
 * 只做三件事——把 zip 里 runtime 需要的文件挑出来、记下入口 json、存三个显示参数。
 * 体积刻意压到最小：不引任何依赖，贴图瘦身在出图时按需做（见 Player）。
 */
public class L2dStore {

    public interface Opener { InputStream open() throws Exception; }

    public static class Model {
        public final String id;
        public final String name;
        public final File dir;
        public final File entry;

        Model(String id, String name, File dir, File entry) {
            this.id = id; this.name = name; this.dir = dir; this.entry = entry;
        }
    }

    private final Context ctx;
    private final File root;
    private final SharedPreferences prefs;

    L2dStore(Context c) {
        ctx = c.getApplicationContext();
        root = new File(ctx.getFilesDir(), "l2d");
        prefs = ctx.getSharedPreferences("viewer", Context.MODE_PRIVATE);
    }

    /* ---------------------------------------------------------------- 显示参数 */

    String activeId() { return prefs.getString("active", ""); }
    void activeId(String v) { prefs.edit().putString("active", v).apply(); }

    /** 贴图长边上限，0 = 原样不缩。 */
    int maxTex() { return prefs.getInt("maxTexV2", 0); }
    void maxTex(int v) { prefs.edit().putInt("maxTexV2", v).apply(); }

    /** 0 = 跟随屏幕（设备像素比），其余就是倍数。 */
    float resolution() { return prefs.getFloat("resV2", 0f); }
    void resolution(float v) { prefs.edit().putFloat("resV2", v).apply(); }

    boolean antialias() { return prefs.getBoolean("aa", false); }
    void antialias(boolean v) { prefs.edit().putBoolean("aa", v).apply(); }

    /** 清晰优先：不让模型放大到超过 1 模型像素 = 1 屏幕像素。 */
    boolean nativePixels() { return prefs.getBoolean("native", true); }
    void nativePixels(boolean v) { prefs.edit().putBoolean("native", v).apply(); }

    /** 内联加载：把贴图塞进 json 变 data URI，绕开一切按路径取图的问题。 */
    boolean inline() { return prefs.getBoolean("inline", true); }
    void inline(boolean v) { prefs.edit().putBoolean("inline", v).apply(); }

    /* ---------------------------------------------------------------- 列表 */

    List<Model> list() {
        root.mkdirs();
        List<Model> out = new ArrayList<>();
        File[] fs = root.listFiles();
        if (fs == null) return out;
        for (File d : fs) {
            if (!d.isDirectory()) continue;
            Model m = read(d);
            if (m != null) out.add(m);
        }
        Collections.sort(out, new Comparator<Model>() {
            @Override public int compare(Model a, Model b) { return a.name.compareToIgnoreCase(b.name); }
        });
        return out;
    }

    Model active() {
        String id = activeId();
        List<Model> all = list();
        for (Model m : all) if (m.id.equals(id)) return m;
        return all.isEmpty() ? null : all.get(0);
    }

    private Model read(File dir) {
        try {
            File meta = new File(dir, "meta.json");
            String entryRel = "";
            String name = dir.getName();
            if (meta.isFile()) {
                JSONObject o = new JSONObject(Text.read(meta));
                entryRel = o.optString("entry", "");
                name = o.optString("name", name);
            }
            File entry = entryRel.isEmpty() ? findEntry(dir) : new File(dir, entryRel);
            if (entry == null || !entry.isFile()) entry = findEntry(dir);
            if (entry == null || !entry.isFile()) return null;
            return new Model(dir.getName(), name.isEmpty() ? dir.getName() : name, dir, entry);
        } catch (Throwable t) {
            return null;
        }
    }

    private File findEntry(File dir) {
        File best = null;
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) {
            if (f.isDirectory()) {
                File sub = findEntry(f);
                if (sub != null && best == null) best = sub;
            } else if (f.getName().toLowerCase().endsWith(".model3.json")) {
                return f;
            }
        }
        return best;
    }

    void remove(String id) {
        delete(new File(root, id));
        if (id.equals(activeId())) activeId("");
    }

    private static void delete(File f) {
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) for (File c : fs) delete(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /* ---------------------------------------------------------------- 导入 */

    Model importZip(Opener opener, String rawName) throws Exception {
        String entryPath = findEntryPath(opener);
        if (entryPath == null) throw new IllegalStateException("压缩包里没找到 .model3.json");
        String prefix = entryPath.contains("/") ? entryPath.substring(0, entryPath.lastIndexOf('/')) : "";

        String id = modelId(rawName);
        File tmp = new File(root, id + ".tmp");
        delete(tmp);
        //noinspection ResultOfMethodCallIgnored
        tmp.mkdirs();

        boolean moc3 = false;
        InputStream first = opener.open();
        if (first == null) throw new IllegalStateException("打不开这个文件");
        try (ZipInputStream zip = new ZipInputStream(first)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (!e.isDirectory() && keep(name, prefix)) {
                    String rel = prefix.isEmpty() ? name : (name.startsWith(prefix + "/") ? name.substring(prefix.length() + 1) : null);
                    if (rel != null && !rel.isEmpty() && !rel.startsWith("..")) {
                        File out = new File(tmp, rel);
                        File parent = out.getParentFile();
                        if (parent != null) parent.mkdirs();
                        try (OutputStream os = new java.io.FileOutputStream(out)) {
                            byte[] buf = new byte[64 * 1024];
                            int n;
                            while ((n = zip.read(buf)) > 0) os.write(buf, 0, n);
                        }
                        if (rel.toLowerCase().endsWith(".moc3")) moc3 = true;
                    }
                }
                zip.closeEntry();
            }
        }
        if (!moc3) throw new IllegalStateException("压缩包里没找到 .moc3（大概只放了 PSD）");

        File entry = findEntry(tmp);
        if (entry == null) throw new IllegalStateException("解出来的文件里没有 .model3.json");

        File finalDir = new File(root, id);
        delete(finalDir);
        if (!tmp.renameTo(finalDir)) throw new IllegalStateException("存不下，检查剩余空间");

        String rel = entry.getAbsolutePath().substring(tmp.getAbsolutePath().length());
        if (rel.startsWith("/")) rel = rel.substring(1);
        File entryInFinal = new File(finalDir, rel);

        JSONObject meta = new JSONObject();
        meta.put("name", displayName(rawName));
        meta.put("entry", rel);
        Text.write(new File(finalDir, "meta.json"), meta.toString());

        return new Model(id, displayName(rawName), finalDir, entryInFinal);
    }

    private String findEntryPath(Opener opener) throws Exception {
        InputStream in = opener.open();
        if (in == null) return null;
        String best = null;
        try (ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String n = e.getName().replace('\\', '/');
                if (!e.isDirectory() && n.toLowerCase().endsWith(".model3.json") && !n.contains("__MACOSX")) {
                    if (best == null || depth(n) < depth(best)) best = n;
                }
                zip.closeEntry();
            }
        }
        return best;
    }

    private static int depth(String p) {
        int c = 0;
        for (int i = 0; i < p.length(); i++) if (p.charAt(i) == '/') c++;
        return c;
    }

    private static boolean keep(String name, String prefix) {
        if (!prefix.isEmpty() && !name.startsWith(prefix + "/")) return false;
        if (name.contains("__MACOSX")) return false;
        String lower = name.toLowerCase();
        if (lower.endsWith(".psd") || lower.endsWith(".psb") || lower.endsWith(".cmo3") || lower.endsWith(".can3")) return false;
        return lower.endsWith(".moc3") || lower.endsWith(".json") || lower.endsWith(".png")
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")
                || lower.endsWith(".mtn") || lower.endsWith(".wav") || lower.endsWith(".mp3");
    }

    private static String displayName(String raw) {
        String n = raw;
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        n = n.replace('_', ' ').trim();
        n = n.replaceAll("[（(\\[].*?[)）\\]]", "").trim();
        n = n.replaceAll("(?i)\\s*v?\\d+(\\.\\d+)*$", "").trim();
        if (n.isEmpty()) n = "Live2D 模型";
        return n.length() > 24 ? n.substring(0, 24) : n;
    }

    private static String modelId(String raw) {
        String base = raw.toLowerCase().replaceAll("[^a-z0-9]+", "-");
        if (base.length() > 20) base = base.substring(0, 20);
        base = trim(base, '-');
        if (base.isEmpty()) base = "l2d";
        String h = Integer.toHexString(raw.hashCode());
        return base + "-" + h.substring(Math.max(0, h.length() - 4));
    }

    private static String trim(String s, char c) {
        int a = 0, b = s.length();
        while (a < b && s.charAt(a) == c) a++;
        while (b > a && s.charAt(b - 1) == c) b--;
        return s.substring(a, b);
    }

    /** 校验 model3.json 里点名的文件在不在，返回缺失的相对路径（最多几条）。 */
    static List<String> missing(Model m) {
        List<String> out = new ArrayList<>();
        try {
            JSONObject json = new JSONObject(Text.read(m.entry));
            JSONObject fr = json.optJSONObject("FileReferences");
            if (fr == null) return out;
            List<String> refs = new ArrayList<>();
            String moc = fr.optString("Moc", "");
            if (!moc.isEmpty()) refs.add(moc);
            JSONArray tex = fr.optJSONArray("Textures");
            if (tex != null) for (int i = 0; i < tex.length(); i++) refs.add(tex.optString(i));
            String phy = fr.optString("Physics", "");
            if (!phy.isEmpty()) refs.add(phy);
            JSONObject motions = fr.optJSONObject("Motions");
            if (motions != null) {
                java.util.Iterator<String> it = motions.keys();
                while (it.hasNext()) {
                    JSONArray arr = motions.optJSONArray(it.next());
                    if (arr == null) continue;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        String f = o == null ? "" : o.optString("File", "");
                        if (!f.isEmpty()) refs.add(f);
                    }
                }
            }
            File base = m.entry.getParentFile();
            for (String r : refs) {
                String rel = r.replace('\\', '/');
                if (rel.contains("..")) continue;
                File f = new File(base, rel);
                if (!f.isFile()) out.add(rel);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
