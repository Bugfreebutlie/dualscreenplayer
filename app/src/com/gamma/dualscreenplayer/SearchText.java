package com.gamma.dualscreenplayer;

import java.util.HashMap;
import java.util.Locale;

/**
 * 片单内搜索的文字匹配（v1.88）。
 *
 * 每条片名建一份「原文 + 全拼 + 首字母」索引：
 *   - 原文：小写原样，中文直接搜「安全」
 *   - 全拼：Transliterator 转成拼音后只留 a-z0-9，「anquan」
 *   - 首字母：每个音节取首字母 + 数字，「aqjz」
 * 三个串拼成一个 blob（用换行分隔），查 q 时只要 contains 就命中；
 * 去掉换行再 contains 一次，方便「anquan」跨词连写也能搜到。
 * Android 10+ 自带 ICU 转写器；万一某机型不支持就退化成只搜原文。
 */
public final class SearchText {

    private static final HashMap<String, String> CACHE = new HashMap<String, String>();
    private static android.icu.text.Transliterator PY;

    private SearchText() {}

    /** 查询串归一：去首尾空白 + 小写。 */
    public static String norm(String q) {
        return q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
    }

    /** 为片名建立搜索索引 blob。 */
    public static String index(String name) {
        if (name == null) name = "";
        synchronized (CACHE) {
            String hit = CACHE.get(name);
            if (hit != null) return hit;
        }
        StringBuilder full = new StringBuilder();
        StringBuilder init = new StringBuilder();
        String py = "";
        try {
            if (PY == null) {
                PY = android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower");
            }
            py = PY.transliterate(name);
        } catch (Throwable t) {
            py = "";
        }
        boolean inLetter = false;
        if (py != null) {
            for (int i = 0; i < py.length(); i++) {
                char c = py.charAt(i);
                if (c >= 'a' && c <= 'z') {
                    full.append(c);
                    if (!inLetter) {
                        init.append(c);
                        inLetter = true;
                    }
                } else if (c >= '0' && c <= '9') {
                    full.append(c);
                    init.append(c);
                    inLetter = false;
                } else {
                    inLetter = false;
                }
            }
        }
        String raw = name.toLowerCase(Locale.ROOT);
        if (full.length() == 0) full.append(raw);
        String blob = raw + "\n" + full + "\n" + init;
        synchronized (CACHE) {
            if (CACHE.size() > 3000) CACHE.clear();
            CACHE.put(name, blob);
        }
        return blob;
    }

    /** 片名是否匹配查询串 q（q 需已 norm；空串一律命中）。 */
    public static boolean match(String name, String q) {
        if (q == null || q.length() == 0) return true;
        String blob = index(name);
        return blob.contains(q) || blob.replace("\n", "").contains(q);
    }
}
