package com.gamma.dualscreenplayer;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 自建片单：名字 + 视频路径。
 * 存储用「一个列表一组键」而不是拼成一整行，避免任何特殊分隔符：
 *   count / n0 / p0 / n1 / p1 ...
 * p 里多条路径用换行分隔（文件路径不会含换行）。
 */
public class Library {

    public static class Item {
        public String name;
        /** 这个列表的排序方式，见 {@link Sort}。默认按名称/集数升序。 */
        public int sort = Sort.BY_NAME_ASC;
        public final List<String> paths = new ArrayList<String>();

        public Item(String n) {
            name = n;
        }
    }

    private static final String PREF = "library";
    /** 上一次非空状态的备份，防止误清空后彻底丢数据。 */
    private static final String PREF_BAK = "library_backup";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static List<Item> load(Context c) {
        SharedPreferences p = sp(c);
        List<Item> out = read(p);
        if (!out.isEmpty()) {
            // read() 现在会 trim 掉老数据混进的空白路径；发现脏数据就写回一次清掉
            boolean dirty = false;
            int cnt = p.getInt("count", 0);
            for (int i = 0; i < cnt && !dirty; i++) {
                String raw = p.getString("p" + i, "");
                if (raw == null) continue;
                for (String s : raw.split("\n")) {
                    if (!s.equals(s.trim())) { dirty = true; break; }
                }
            }
            if (dirty) save(c, out);
            return out;
        }
        // 主库里已经有 count 键（哪怕是 0），说明这就是「用户把列表全删了」的正常状态。
        // 旧版这里无条件从备份恢复，于是「删掉最后一个列表 → 重启它又回来了」（用户报的 bug）。
        if (p.contains("count")) return out;
        List<Item> bak = read(c.getSharedPreferences(PREF_BAK, Context.MODE_PRIVATE));
        if (!bak.isEmpty()) {
            out = bak;
            write(sp(c), out);
        }
        return out;
    }

    private static List<Item> read(SharedPreferences p) {
        List<Item> out = new ArrayList<Item>();
        int n = p.getInt("count", 0);
        for (int i = 0; i < n; i++) {
            String name = p.getString("n" + i, null);
            if (name == null || name.length() == 0) continue;
            Item it = new Item(name);
            it.sort = p.getInt("s" + i, Sort.BY_NAME_ASC);
            String paths = p.getString("p" + i, "");
            if (paths != null) {
                for (String s : paths.split("\n")) {
                    // 老数据末尾是「路径 + 换行」，XML 序列化后 </string> 前会补缩进空格，
                    // 旧版只看 length()>0，就把那串空格当成一条路径 —— 每个片单最后多一行空白。
                    String t = s.trim();
                    if (t.length() > 0) it.paths.add(t);
                }
            }
            out.add(it);
        }
        return out;
    }

    public static void save(Context c, List<Item> items) {
        write(sp(c), items);
        SharedPreferences bak = c.getSharedPreferences(PREF_BAK, Context.MODE_PRIVATE);
        if (items.isEmpty()) {
            // 用户主动删到空：备份必须一起清掉，否则下次启动就会把它「复活」。
            bak.edit().clear().commit();
        } else {
            write(bak, items);
        }
    }

    private static void write(SharedPreferences sp, List<Item> items) {
        SharedPreferences.Editor e = sp.edit();
        e.clear();
        e.putInt("count", items.size());
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            e.putString("n" + i, it.name);
            e.putInt("s" + i, it.sort);
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < it.paths.size(); j++) {
                if (j > 0) sb.append('\n');       // 分隔符只在两条之间，末尾不留换行
                sb.append(it.paths.get(j));
            }
            e.putString("p" + i, sb.toString());
        }
        // 用 commit 而不是 apply：删到空之后用户可能马上强杀进程，
        // 异步写盘来不及落盘就会读到旧数据（「删掉最后一个列表，重启还在」的另一个成因）。
        e.commit();
    }

    public static Item find(List<Item> items, String name) {
        for (Item it : items) {
            if (it.name.equals(name)) return it;
        }
        return null;
    }

    /** 同名列表追加（不重复），否则新建。 */
    public static Item addOrAppend(Context c, List<Item> items, String name, List<String> paths) {
        Item it = find(items, name);
        if (it == null) {
            it = new Item(name);
            items.add(it);
        }
        for (String p : paths) {
            if (!it.paths.contains(p)) it.paths.add(p);
        }
        Sort.sortPaths(it.paths, it.sort);
        save(c, items);
        return it;
    }
}
