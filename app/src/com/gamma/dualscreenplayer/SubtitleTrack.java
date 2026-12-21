package com.gamma.dualscreenplayer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外挂字幕（v1.88）：和视频同目录同名的 .srt / .vtt 自动加载。
 * 编码自动识别：UTF-8（含 BOM）/ UTF-16 LE/BE（含 BOM）/ GBK 兜底。
 */
public final class SubtitleTrack {

    public static final class Cue {
        public long start;
        public long end;
        public String text;
    }

    private static final Pattern TIME = Pattern.compile(
            "(\\d{1,2}):(\\d{2})(?::(\\d{2}))?[,\\.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?[,\\.](\\d{1,3})");

    private final List<Cue> cues = new ArrayList<Cue>();
    private String label = "";
    private int lastIdx = 0;

    private SubtitleTrack() {
    }

    public String label() {
        return label;
    }

    public int size() {
        return cues.size();
    }

    /**
     * 找视频同目录的外挂字幕；没有或解析为空返回 null。
     *
     * 支持两类命名（v1.89 起都自动认，大小写不敏感）：
     *   1) 完全同名：第1集.mp4 → 第1集.srt / 第1集.vtt（最优）
     *   2) 带语言后缀：第1集.zh.srt / 第1集.chs.srt / 第1集.zh-Hans.vtt / 第1集.eng.srt
     *      中文/简中后缀优先，其次 .srt 优先于 .vtt，名字更短的优先。
     */
    public static SubtitleTrack load(File video) {
        if (video == null || !video.isFile()) return null;
        String name = video.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        File dir = video.getParentFile();
        if (dir == null) return null;
        File[] files = dir.listFiles();
        if (files == null) return null;
        String lbase = base.toLowerCase(java.util.Locale.ROOT);
        File found = null;
        int bestScore = Integer.MIN_VALUE;
        for (File f : files) {
            if (f == null || !f.isFile() || !f.canRead()) continue;
            long len = f.length();
            if (len <= 0 || len >= 8L * 1024 * 1024) continue;
            String fn = f.getName();
            String lfn = fn.toLowerCase(java.util.Locale.ROOT);
            boolean srt;
            if (lfn.endsWith(".srt")) srt = true;
            else if (lfn.endsWith(".vtt")) srt = false;
            else continue;
            String fbase = fn.substring(0, fn.length() - 4);
            String lf = fbase.toLowerCase(java.util.Locale.ROOT);
            int score;
            if (lf.equals(lbase)) {
                score = 100;                              // 完全同名
            } else if (lf.startsWith(lbase + ".") || lf.startsWith(lbase + "_")) {
                score = 55;                               // 语言后缀候选
                String tail = lf.substring(lbase.length() + 1);
                if (tail.contains("zh") || tail.contains("chs") || tail.contains("chi")
                        || tail.contains("zho") || tail.contains("cn") || tail.contains("sc")
                        || tail.contains("简") || tail.contains("中")) score += 16;
                else if (tail.contains("en") || tail.contains("eng")) score += 4;
            } else {
                continue;
            }
            if (srt) score += 3;
            score -= Math.min(8, Math.max(0, fbase.length() - base.length()));
            if (score > bestScore) {
                bestScore = score;
                found = f;
            }
        }
        if (found == null) return null;
        try {
            byte[] data = readAll(found);
            String text = decode(data);
            SubtitleTrack t = new SubtitleTrack();
            t.label = found.getName();
            t.parse(text);
            if (t.cues.isEmpty()) return null;
            return t;
        } catch (Throwable e) {
            return null;
        }
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.min(f.length(), 1024 * 1024));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String decode(byte[] b) {
        if (b == null || b.length == 0) return "";
        // BOM
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return decodeWith(b, 3, Charset.forName("UTF-8"));
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return decodeWith(b, 2, Charset.forName("UTF-16LE"));
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return decodeWith(b, 2, Charset.forName("UTF-16BE"));
        }
        // 无 BOM：先严格 UTF-8，不行再 GBK / GB18030
        String s = strictDecode(b, 0, Charset.forName("UTF-8"));
        if (s != null) return s;
        s = strictDecode(b, 0, Charset.forName("GB18030"));
        if (s != null) return s;
        return new String(b, Charset.forName("UTF-8"));
    }

    private static String decodeWith(byte[] b, int off, Charset cs) {
        return new String(b, off, b.length - off, cs);
    }

    private static String strictDecode(byte[] b, int off, Charset cs) {
        try {
            CharsetDecoder d = cs.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return d.decode(ByteBuffer.wrap(b, off, b.length - off)).toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static long toMs(String h, String m, String s, String frac) {
        long hh = h == null ? 0 : Long.parseLong(h);
        long mm = Long.parseLong(m);
        long ss = s == null ? 0 : Long.parseLong(s);
        String fr = frac;
        while (fr.length() < 3) fr = fr + "0";
        if (fr.length() > 3) fr = fr.substring(0, 3);
        return ((hh * 60 + mm) * 60 + ss) * 1000L + Long.parseLong(fr);
    }

    private void parse(String raw) {
        if (raw == null) return;
        String text = raw.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = text.split("\n", -1);
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            Matcher m = TIME.matcher(line);
            if (!m.find()) {
                i++;
                continue;
            }
            long st = toMs(m.group(1), m.group(2), m.group(3), m.group(4));
            long en = toMs(m.group(5), m.group(6), m.group(7), m.group(8));
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < lines.length) {
                String l = lines[i];
                String tr = l.trim();
                if (tr.isEmpty()) {
                    i++;
                    break;
                }
                if (TIME.matcher(l).find()) break;   // 下一段时间轴（缺空行）
                String clean = l.replaceAll("\\{\\\\[^}]*\\}", "")
                        .replaceAll("</?[a-zA-Z][^>]*>", "")
                        .replace("&nbsp;", " ")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .trim();
                if (!clean.isEmpty()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(clean);
                }
                i++;
            }
            if (en > st && sb.length() > 0) {
                Cue c = new Cue();
                c.start = st;
                c.end = en;
                c.text = sb.toString();
                cues.add(c);
            }
        }
        // 按开始时间排序（有些字幕文件块乱序）
        java.util.Collections.sort(cues, new java.util.Comparator<Cue>() {
            public int compare(Cue a, Cue b) {
                return a.start < b.start ? -1 : (a.start > b.start ? 1 : 0);
            }
        });
    }

    /** 某个播放位置（毫秒）应显示的字幕；没有返回 null。 */
    public String textAt(long posMs) {
        int n = cues.size();
        if (n == 0) return null;
        // 多数情况顺序前进，先用游标局部搜索
        int idx = Math.max(0, Math.min(lastIdx, n - 1));
        if (posMs < cues.get(idx).start || posMs > cues.get(idx).end) {
            if (!(idx + 1 < n && posMs >= cues.get(idx + 1).start && posMs <= cues.get(idx + 1).end)) {
                // 二分查找
                int lo = 0, hi = n - 1;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    Cue c = cues.get(mid);
                    if (posMs < c.start) hi = mid - 1;
                    else if (posMs > c.end) lo = mid + 1;
                    else {
                        idx = mid;
                        break;
                    }
                }
                if (lo > hi) return null;
            } else {
                idx = idx + 1;
            }
        }
        lastIdx = idx;
        Cue c = cues.get(idx);
        if (c.start <= posMs && posMs <= c.end) return c.text;
        return null;
    }
}
