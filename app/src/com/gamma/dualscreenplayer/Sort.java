package com.gamma.dualscreenplayer;

import java.io.File;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 排序：片单和文件夹浏览共用。
 *
 * 关键点是「自然排序」——把文件名里的数字按数值比，而不是按字符比，
 * 这样 E02 排在 E10 前面、第2集排在 第10集 前面。
 */
public class Sort {

    public static final int BY_NAME_ASC = 0;
    public static final int BY_NAME_DESC = 1;
    public static final int BY_TIME_DESC = 2;
    public static final int BY_TIME_ASC = 3;
    public static final int BY_SIZE_DESC = 4;
    public static final int BY_SIZE_ASC = 5;
    public static final int MANUAL = 6;

    /** 文件夹浏览可选（没有「手动」）。 */
    public static final String[] NAMES_DIR = {
            L.t("名称 / 集数 ↑"), L.t("名称 / 集数 ↓"), L.t("时间 新→旧"), L.t("时间 旧→新"), L.t("大小 大→小"), L.t("大小 小→大")
    };

    /** 片单可选。 */
    public static final String[] NAMES_LIST = {
            L.t("名称 / 集数 ↑"), L.t("名称 / 集数 ↓"), L.t("时间 新→旧"), L.t("时间 旧→新"),
            L.t("大小 大→小"), L.t("大小 小→大"), L.t("手动顺序（编辑里 ↑↓ 调）")
    };

    public static String nameOf(int mode, boolean list) {
        String[] a = list ? NAMES_LIST : NAMES_DIR;
        if (mode < 0 || mode >= a.length) return a[0];
        return a[mode];
    }

    /** 自然比较：数字块按数值，其余按小写字符。 */
    public static int natural(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (isDigit(ca) && isDigit(cb)) {
                int si = i, sj = j;
                while (i < a.length() && isDigit(a.charAt(i))) i++;
                while (j < b.length() && isDigit(b.charAt(j))) j++;
                String na = trimZero(a.substring(si, i));
                String nb = trimZero(b.substring(sj, j));
                if (na.length() != nb.length()) return na.length() - nb.length();
                int c = na.compareTo(nb);
                if (c != 0) return c;
            } else if (cnDigit(ca) >= 0 && cnDigit(cb) >= 0) {
                // 中文数字：第一季 / 第二季 / 第十季 要按 1 2 10 排
                int c = cnDigit(ca) - cnDigit(cb);
                if (c != 0) return c;
                i++;
                j++;
            } else {
                char la = Character.toLowerCase(ca), lb = Character.toLowerCase(cb);
                if (la != lb) return la - lb;
                i++;
                j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    /** 中文数字（含「十」）转数值，不是则 -1。 */
    private static int cnDigit(char c) {
        switch (c) {
            case '零': return 0;
            case '一': return 1;
            case '二': return 2;
            case '两': return 2;
            case '三': return 3;
            case '四': return 4;
            case '五': return 5;
            case '六': return 6;
            case '七': return 7;
            case '八': return 8;
            case '九': return 9;
            case '十': return 10;
        }
        return -1;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static String trimZero(String s) {
        int k = 0;
        while (k < s.length() - 1 && s.charAt(k) == '0') k++;
        return s.substring(k);
    }

    public static Comparator<File> fileComparator(final int mode) {
        return new Comparator<File>() {
            public int compare(File x, File y) {
                int c;
                switch (mode) {
                    case BY_NAME_DESC:
                        return natural(y.getName(), x.getName());
                    case BY_TIME_DESC:
                        c = Long.compare(y.lastModified(), x.lastModified());
                        break;
                    case BY_TIME_ASC:
                        c = Long.compare(x.lastModified(), y.lastModified());
                        break;
                    case BY_SIZE_DESC:
                        c = Long.compare(y.length(), x.length());
                        break;
                    case BY_SIZE_ASC:
                        c = Long.compare(x.length(), y.length());
                        break;
                    default:
                        return natural(x.getName(), y.getName());
                }
                return c != 0 ? c : natural(x.getName(), y.getName());
            }
        };
    }

    public static void sortFiles(List<File> files, int mode) {
        if (mode == MANUAL) return;
        Collections.sort(files, fileComparator(mode));
    }

    /** 按 mode 重排路径列表（就地修改）。文件名参与比较，不看目录。 */
    public static void sortPaths(List<String> paths, int mode) {
        if (mode == MANUAL || paths == null || paths.size() < 2) return;
        Collections.sort(paths, new Comparator<String>() {
            public int compare(String x, String y) {
                return fileComparator(mode).compare(new File(x), new File(y));
            }
        });
    }
}
