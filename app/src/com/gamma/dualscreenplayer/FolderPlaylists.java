package com.gamma.dualscreenplayer;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 文件夹片单：名字 + 文件夹绝对路径。
 *
 * 和 {@link Library}（手动片单）分开存：手动片单存的是视频列表，这里存的是文件夹，
 * 内容实时扫描文件夹（含子文件夹）得到——往文件夹里加一个视频，片单自动多一集。
 * 普通模式用 "folder_lists" 这份；儿童模式的多个文件夹片单存在 KidMode 自己的 pref 里。
 */
public final class FolderPlaylists {

    public static class Item {
        public String name;
        public String path;

        public Item(String name, String path) {
            this.name = name == null ? "" : name;
            this.path = path == null ? "" : path;
        }
    }

    private static final String PREF = "folder_lists";

    private FolderPlaylists() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static List<Item> load(Context c) {
        return read(sp(c), "count", "n", "p");
    }

    /** 读写通用（KidMode 的多文件夹片单也用这一套键格式，只是前缀不同）。 */
    static List<Item> read(SharedPreferences p, String kCount, String kName, String kPath) {
        List<Item> out = new ArrayList<Item>();
        int n = p.getInt(kCount, 0);
        for (int i = 0; i < n; i++) {
            String path = p.getString(kPath + i, "");
            String name = p.getString(kName + i, "");
            if (path == null || path.length() == 0) continue;
            if (name == null || name.length() == 0) name = new File(path).getName();
            out.add(new Item(name, path));
        }
        return out;
    }

    static void write(SharedPreferences.Editor e, List<Item> items,
                      String kCount, String kName, String kPath) {
        e.putInt(kCount, items.size());
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            e.putString(kName + i, it.name);
            e.putString(kPath + i, it.path);
        }
    }

    public static void save(Context c, List<Item> items) {
        SharedPreferences.Editor e = sp(c).edit();
        e.clear();
        write(e, items, "count", "n", "p");
        e.commit();
    }

    public static Item find(List<Item> items, String path) {
        for (Item it : items) {
            if (it.path.equals(path)) return it;
        }
        return null;
    }

    /** 加一个文件夹片单（同一路径不重复）；返回它的下标。 */
    public static int add(Context c, String path) {
        List<Item> items = load(c);
        Item old = find(items, path);
        if (old != null) return items.indexOf(old);
        File f = new File(path);
        items.add(new Item(f.getName(), path));
        save(c, items);
        return items.size() - 1;
    }

    public static void remove(Context c, String path) {
        List<Item> items = load(c);
        Item old = find(items, path);
        if (old != null) {
            items.remove(old);
            save(c, items);
        }
    }

    public static void rename(Context c, String path, String name) {
        List<Item> items = load(c);
        Item old = find(items, path);
        if (old != null && name != null && name.trim().length() > 0) {
            old.name = name.trim();
            save(c, items);
        }
    }

    /** 递归扫描文件夹里的视频（含子文件夹，最多 6 层 / 400 部，自然排序）。 */
    public static List<File> scan(File dir) {
        List<File> out = new ArrayList<File>();
        if (dir == null || !dir.isDirectory()) return out;
        collect(dir, out, 0);
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                return Sort.natural(a.getAbsolutePath(), b.getAbsolutePath());
            }
        });
        return out;
    }

    /** 只要部数（和 scan 同一套深度/上限/隐藏文件规则，不排序、不建列表，快点）。 */
    public static int count(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        int[] n = {0};
        countRec(dir, n, 0);
        return n[0];
    }

    private static void countRec(File dir, int[] n, int depth) {
        if (dir == null || depth > 6 || n[0] >= 400) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (n[0] >= 400) return;
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) countRec(f, n, depth + 1);
            else if (isVideo(f)) n[0]++;
        }
    }

    public static void collect(File dir, List<File> out, int depth) {
        if (dir == null || depth > 6 || out.size() >= 400) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        List<File> dirs = new ArrayList<File>();
        List<File> files = new ArrayList<File>();
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) dirs.add(f);
            else if (isVideo(f)) files.add(f);
        }
        Collections.sort(dirs, new Comparator<File>() {
            public int compare(File a, File b) {
                return Sort.natural(a.getName(), b.getName());
            }
        });
        Sort.sortFiles(files, Sort.BY_NAME_ASC);
        out.addAll(files);
        for (File sub : dirs) {
            if (out.size() >= 400) return;
            collect(sub, out, depth + 1);
        }
    }

    private static boolean isVideo(File f) {
        String n = f.getName().toLowerCase();
        String[] exts = {".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".ts", ".m4v", ".webm", ".3gp", ".rmvb", ".mpg", ".mpeg"};
        for (String e : exts) if (n.endsWith(e)) return true;
        return false;
    }
}
