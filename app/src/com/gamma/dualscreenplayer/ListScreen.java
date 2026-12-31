package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 下屏通用列表页：顶栏（返回 / 标题 / 最多两个动作按钮）+「正在播放」条 + 列表 + 底部工具按钮。
 * 首页（我的列表）、文件夹浏览、单个片单三种页面都用它，只是内容不同。
 */
public class ListScreen extends LinearLayout {

    public static class Row {
        public String icon = "";
        public String label = "";
        public String sub = "";
        public boolean dir;
        public boolean dim;
        /** 行右侧的小按钮文字（如 "⋯" / "✕" / "↑" / "↓"），null 或空表示不放按钮。 */
        public String[] actions;
        /** 多选模式下这一行是否被勾上（行首会画 ☑ / ☐）。 */
        public boolean checked;
        /** File / String 路径 / Integer 等，由 MainActivity 解释。 */
        public Object tag;
        /** 首页片单卡片样式：左侧色块图标 + 大字片名 + 集数胶囊（替代表单行）。 */
        public boolean card;

        public Row(String icon, String label, String sub, Object tag) {
            this.icon = icon;
            this.label = label;
            this.sub = sub;
            this.tag = tag;
        }
    }

    public interface Listener {
        void onBack();

        /** 顶栏动作按钮，which = 0 / 1（顺序与 render 传入的数组一致）。 */
        void onAction(int which);

        /** 底部大按钮。 */
        void onTool();

        /** 底部第二个按钮（多选时是「🗑 删除选中的 N 项」）。 */
        void onTool2();

        void onPick(Row row);

        void onLongPick(Row row);

        /** 行右侧小按钮，which = 下标。 */
        void onRowAction(Row row, int which);

        void onNowPlaying();
    }

    private final Listener listener;
    private final List<Row> rows = new ArrayList<Row>();
    private final Adapter adapter = new Adapter();

    private Button backBtn;
    private final Button[] actBtns = new Button[4];
    private TextView titleView;
    private String lastSub = "";   // v1.96：副屏电量：原始小字，电量变化时重拼
    private String lastBatt = "";
    private TextView subView;
    private LinearLayout nowBar;
    private TextView nowText;
    private ListView list;
    private LinearLayout toolBar;
    private Button toolBtn;
    private Button toolBtn2;
    private int toolIndex;
    private boolean selectMode;
    private int selected = -1;

    /* ---- 手柄落点：0=顶栏按钮  1=列表行  2=底部大按钮 ----
       用户的用法是「方向键把高亮移到那个位置，再按 A」。以前 ListView 不接焦点、
       按钮又全部禁了焦点，结果方向键只能动列表，顶栏的「返回 / 来源 / 完成」
       永远选不上（只能拿手点），而且左右键被拿去做「直接换片源」，
       跟「移过去再确认」的直觉完全不一样。现在改成三段式落点。 */
    public static final int AREA_BAR = 0;
    public static final int AREA_LIST = 1;
    public static final int AREA_TOOL = 2;
    private int area = AREA_LIST;
    private int barIndex;

    public ListScreen(Context c, Listener l) {
        super(c);
        this.listener = l;
        setOrientation(VERTICAL);
        setBackgroundColor(Theme.BG);
        build();
    }

    private void build() {
        setBackgroundColor(Ui.BG);

        LinearLayout bar = new LinearLayout(getContext());
        bar.setOrientation(HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.BAR);
        bar.setPadding(dp(14), dp(10), dp(14), dp(10));

        backBtn = makeButton(L.t("⬆ 上级"), 16);
        backBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onBack();
            }
        });
        bar.addView(backBtn, new LayoutParams(dp(112), dp(56)));

        LinearLayout mid = new LinearLayout(getContext());
        mid.setOrientation(VERTICAL);
        mid.setPadding(dp(14), 0, dp(10), 0);

        titleView = new TextView(getContext());
        titleView.setTextColor(Theme.TXT_SOFT);
        titleView.setTextSize(17);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        mid.addView(titleView);

        subView = new TextView(getContext());
        subView.setTextColor(Theme.TXT_SUB);
        subView.setTextSize(12);
        subView.setSingleLine(true);
        subView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        mid.addView(subView);

        bar.addView(mid, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        for (int i = 0; i < actBtns.length; i++) {
            final int which = i;
            Button b = makeButton("", 15);
            b.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (listener != null) listener.onAction(which);
                }
            });
            LayoutParams lp = new LayoutParams(dp(110), dp(56));
            lp.leftMargin = dp(6);
            actBtns[i] = b;
            bar.addView(b, lp);
        }

        addView(bar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 上屏在播、下屏在浏览时，顶部这条让用户能一眼看到在播什么、也能回到控制台
        nowBar = new LinearLayout(getContext());
        nowBar.setOrientation(HORIZONTAL);
        nowBar.setGravity(Gravity.CENTER_VERTICAL);
        nowBar.setBackground(Ui.press(Theme.NOW_BAR_BG, Theme.NOW_BAR_STROKE, dp(1.2f), dp(16)));
        nowBar.setPadding(dp(20), dp(12), dp(20), dp(12));
        nowBar.setVisibility(View.GONE);
        noFocus(nowBar);
        nowBar.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onNowPlaying();
            }
        });

        nowText = new TextView(getContext());
        nowText.setTextColor(Theme.ACCENT_TXT);
        nowText.setTextSize(14);
        nowText.setSingleLine(true);
        nowText.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        nowBar.addView(nowText, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView toCtl = new TextView(getContext());
        toCtl.setText(L.t("控制台 ›"));
        toCtl.setTextColor(Theme.ACCENT);
        toCtl.setTextSize(14);
        nowBar.addView(toCtl, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LayoutParams nowLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        nowLp.setMargins(dp(14), dp(10), dp(14), dp(4));
        addView(nowBar, nowLp);

        View line = new View(getContext());
        line.setBackgroundColor(Theme.LINE);
        addView(line, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        list = new ListView(getContext());
        list.setBackgroundColor(Ui.BG);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setVerticalScrollBarEnabled(false);
        // ListView 默认可聚焦，会把方向键/CENTER 吃掉，导致 handleKey 收不到、
        // 选中行不跟着动（表现就是「按键选片有时候无效」）。全部交给 handleKey。
        list.setFocusable(false);
        list.setFocusableInTouchMode(false);
        list.setItemsCanFocus(false);
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            public void onItemClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= rows.size()) return;
                selected = pos;
                adapter.notifyDataSetChanged();
                Row r = rows.get(pos);
                if (listener != null) listener.onPick(r);
            }
        });
        list.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= rows.size()) return false;
                Row r = rows.get(pos);
                if (listener != null) listener.onLongPick(r);
                return true;
            }
        });
        addView(list, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 底部工具按钮（编辑片单时是「＋ 添加视频」）
        toolBar = new LinearLayout(getContext());
        toolBar.setOrientation(HORIZONTAL);
        toolBar.setBackgroundColor(Ui.BAR);
        toolBar.setPadding(dp(14), dp(10), dp(14), dp(14));
        toolBar.setVisibility(View.GONE);

        toolBtn = new Button(getContext());
        toolBtn.setTextSize(17);
        toolBtn.setTextColor(Theme.ACCENT_LT);
        toolBtn.setGravity(Gravity.CENTER);
        Ui.button(toolBtn, Theme.ROW_BTN_BG, Theme.ROW_BTN_STROKE, 22f);
        noFocus(toolBtn);
        toolBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onTool();
            }
        });
        toolBar.addView(toolBtn, new LinearLayout.LayoutParams(0, dp(64), 1f));

        // 第二个按钮：多选时用来「🗑 删除选中的 N 项」，平时隐藏
        toolBtn2 = new Button(getContext());
        toolBtn2.setTextSize(17);
        toolBtn2.setTextColor(Theme.DANGER_TXT_LT2);
        toolBtn2.setGravity(Gravity.CENTER);
        Ui.button(toolBtn2, Theme.BTN_DANGER, Theme.DANGER_STROKE_SOFT, 22f);
        noFocus(toolBtn2);
        toolBtn2.setVisibility(View.GONE);
        toolBtn2.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onTool2();
            }
        });
        LinearLayout.LayoutParams t2 = new LinearLayout.LayoutParams(0, dp(64), 1f);
        t2.leftMargin = dp(10);
        toolBar.addView(toolBtn2, t2);
        addView(toolBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 一次性渲染整个页面。top 为顶栏按钮文字（最多 3 个），toolText/toolText2 为底部按钮（null 隐藏）。 */
    public void render(String title, String sub, String backText, String[] top,
                       String toolText, String toolText2, int sel, String playingTitle) {
        if (titleView != null) titleView.setText(title);
        lastSub = sub == null ? "" : sub;
        applySub();
        if (backText == null || backText.length() == 0) {
            backBtn.setVisibility(View.GONE);
        } else {
            backBtn.setVisibility(View.VISIBLE);
            backBtn.setText(backText);
        }
        for (int i = 0; i < actBtns.length; i++) {
            setupAction(actBtns[i], top != null && i < top.length ? top[i] : null, i);
        }
        boolean has1 = toolText != null && toolText.length() > 0;
        boolean has2 = toolText2 != null && toolText2.length() > 0;
        if (toolBar != null) {
            if (!has1 && !has2) {
                toolBar.setVisibility(View.GONE);
            } else {
                toolBar.setVisibility(View.VISIBLE);
                toolBtn.setText(has1 ? toolText : "");
                toolBtn.setVisibility(has1 ? View.VISIBLE : View.GONE);
                toolBtn2.setText(has2 ? toolText2 : "");
                toolBtn2.setVisibility(has2 ? View.VISIBLE : View.GONE);
            }
        }
        selected = sel;
        setNowPlaying(playingTitle);
        // 换页后落点回到列表：一进来按 A 就是「播这一集」，不会莫名点到顶栏按钮
        area = AREA_LIST;
        barIndex = 0;
        toolIndex = 0;
        paintNav();
    }

    /** v1.96：副屏标题下的小字末尾带电量百分比（ESP 中部省略也留得住结尾的电量）。 */
    private void applySub() {
        if (subView == null) return;
        String b = Batt.text(getContext());
        lastBatt = b;
        subView.setText(lastSub == null || lastSub.isEmpty() ? b : lastSub + " · " + b);
    }

    /** v1.96：电量变化时刷新（watchTicker 每 5 秒调一次）。 */
    public void refreshBattery() {
        String b = Batt.text(getContext());
        if (b.equals(lastBatt)) return;
        applySub();
    }

    /** 多选模式：每行前面画一个 ☐ / ☑，点行就是勾选（具体行为由 MainActivity 决定）。 */
    public void setSelectMode(boolean on) {
        selectMode = on;
        adapter.notifyDataSetChanged();
    }

    /** 顶栏动作按钮：文字短（≤2 字）的就做成窄按钮，省出标题宽度。 */
    private void setupAction(Button b, String text, int index) {
        if (text == null || text.length() == 0) {
            b.setVisibility(View.GONE);
            return;
        }
        b.setVisibility(View.VISIBLE);
        b.setText(text);
        LayoutParams lp = new LayoutParams(dp(text.length() <= 2 ? 64 : 110), dp(56));
        lp.leftMargin = dp(6);
        b.setLayoutParams(lp);
    }

    public void setNowPlaying(String title) {
        if (nowBar == null) return;
        if (title == null || title.length() == 0) {
            nowBar.setVisibility(View.GONE);
        } else {
            nowBar.setVisibility(View.VISIBLE);
            nowText.setText(L.t("▶ 正在播放：") + title);
        }
    }

    public void setRows(List<Row> newRows) {
        rows.clear();
        rows.addAll(newRows);
        adapter.notifyDataSetChanged();
    }

    /** v2.12：行内容在外部被改了（如后台统计完目录视频数回填 Row.sub）后局部刷新，不动选中。 */
    public void refreshRows() {
        adapter.notifyDataSetChanged();
    }

    public void setSelected(int pos) {
        if (pos < 0 || pos >= rows.size()) return;
        selected = pos;
        adapter.notifyDataSetChanged();
        scrollToSelected();
    }

    /** 当前落点：AREA_BAR / AREA_LIST / AREA_TOOL（调试日志用）。 */
    public int area() {
        return area;
    }

    /**
     * 肩键翻页：把列表选中行整块挪 delta 行（L1/R1 = ±10，L2/R2 = 到头/到尾传大值）。
     * 落点自动回到列表（否则 A 会去点顶栏按钮）。
     * 特例：delta <= -9999（L2「到头」）不是停在第一行，而是直接一步落到顶栏第一颗按钮
     * （列表同时滚回最顶）—— 片单几百集时想回到顶栏的「⬆ 上级 / 来源 / 完成」不用再按几百下 ↑。
     * 返回新的选中行。
     */
    public int jump(int delta) {
        if (rows.isEmpty()) return selected;
        if (delta <= -9999) {
            selected = 0;
            List<Button> chain = barChain();
            area = chain.isEmpty() ? AREA_LIST : AREA_BAR;
            barIndex = 0;
            paintNav();
            paintList();
            scrollToSelected();
            return selected;
        }
        int p = selected + delta;
        if (p < 0) p = 0;
        if (p > rows.size() - 1) p = rows.size() - 1;
        selected = p;
        area = AREA_LIST;
        barIndex = 0;
        paintNav();
        paintList();
        scrollToSelected();
        return selected;
    }

    /** 列表总行数（肩键翻页时判断是否已经到头）。 */
    public int rowCount() {
        return rows.size();
    }

    /** 列表里当前选中的行（-1 表示没有）。 */
    public int selectedPos() {
        return selected;
    }

    /**
     * 手柄导航。方向键只负责「把落点移过去」，A（DPAD_CENTER / ENTER）才执行。
     * 返回 true 表示这次按键被列表页吃掉了，调用方不要再往下传。
     */
    public boolean nav(int keyCode) {
        List<Button> chain = barChain();
        if (barIndex >= chain.size()) barIndex = chain.isEmpty() ? 0 : Math.min(barIndex, chain.size() - 1);
        if (barIndex < 0) barIndex = 0;
        if (toolIndex < 0) toolIndex = 0;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (area == AREA_TOOL) {                 // 底栏 → 列表
                    area = AREA_LIST;
                    paintNav();
                    return true;
                }
                if (area == AREA_BAR) {
                    // 顶栏再往上 = 回滚到最底（底栏大按钮，或列表最后一行）
                    if (toolShown()) {
                        area = AREA_TOOL;
                        toolIndex = Math.max(0, toolChain().size() - 1);
                        paintNav();
                    } else if (!rows.isEmpty()) {
                        area = AREA_LIST;
                        selected = rows.size() - 1;
                        paintList();
                        scrollToSelected();
                        paintNav();
                    }
                    return true;
                }
                if (selected > 0) {                      // 列表内往上
                    selected--;
                    paintList();
                    scrollToSelected();
                    return true;
                }
                if (!chain.isEmpty()) {                  // 第一行 ↑ → 顶栏
                    area = AREA_BAR;
                    paintNav();
                    paintList();
                    return true;
                }
                if (toolShown()) {                       // 没顶栏：第一行 ↑ 回滚去底栏
                    area = AREA_TOOL;
                    toolIndex = 0;
                    paintNav();
                    return true;
                }
                if (!rows.isEmpty()) {                   // 只有列表：第一行 ↑ 回滚到最后一行
                    selected = rows.size() - 1;
                    paintList();
                    scrollToSelected();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (area == AREA_BAR) {                  // 顶栏 → 列表
                    area = AREA_LIST;
                    if (selected < 0 && !rows.isEmpty()) selected = 0;
                    paintNav();
                    paintList();
                    scrollToSelected();
                    return true;
                }
                if (area == AREA_LIST) {
                    if (selected < rows.size() - 1) {
                        selected++;
                        paintList();
                        scrollToSelected();
                        return true;
                    }
                    if (toolShown()) {                   // 最后一行 → 底部大按钮
                        area = AREA_TOOL;
                        toolIndex = 0;
                        paintNav();
                        return true;
                    }
                    if (!chain.isEmpty()) {              // 没底栏：最后一行 ↓ 回滚到顶栏
                        area = AREA_BAR;
                        barIndex = 0;
                        paintNav();
                        paintList();
                        return true;
                    }
                    if (!rows.isEmpty()) {               // 只有列表：最后一行 ↓ 回滚到第一行
                        selected = 0;
                        paintList();
                        scrollToSelected();
                    }
                    return true;
                }
                // 底栏 ↓ → 回滚到顶栏（没有顶栏就回列表第一行）
                if (!chain.isEmpty()) {
                    area = AREA_BAR;
                    barIndex = 0;
                    paintNav();
                } else if (!rows.isEmpty()) {
                    area = AREA_LIST;
                    selected = 0;
                    paintNav();
                    paintList();
                    scrollToSelected();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (area == AREA_BAR && chain.size() > 1) {   // 顶栏内左右换按钮
                    barIndex = (barIndex + chain.size() - 1) % chain.size();
                    paintNav();
                    return true;
                }
                if (area == AREA_TOOL && toolChain().size() > 1) {   // 底栏两个按钮之间换
                    toolIndex = (toolIndex + toolChain().size() - 1) % toolChain().size();
                    paintNav();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (area == AREA_BAR && chain.size() > 1) {
                    barIndex = (barIndex + 1) % chain.size();
                    paintNav();
                    return true;
                }
                if (area == AREA_TOOL && toolChain().size() > 1) {
                    toolIndex = (toolIndex + 1) % toolChain().size();
                    paintNav();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_SPACE:
                if (area == AREA_BAR) {
                    if (barIndex < chain.size()) chain.get(barIndex).performClick();
                    return true;
                }
                if (area == AREA_TOOL) {
                    List<Button> tc = toolChain();
                    if (!tc.isEmpty()) {
                        int i = Math.max(0, Math.min(toolIndex, tc.size() - 1));
                        tc.get(i).performClick();
                    }
                    return true;
                }
                if (selected >= 0 && selected < rows.size() && listener != null) {
                    listener.onPick(rows.get(selected));
                }
                return true;
        }
        return false;
    }

    /** 底部当前真的显示着的按钮（1 个或 2 个），顺序 = 屏幕上的左右顺序。 */
    private List<Button> toolChain() {
        List<Button> out = new ArrayList<Button>();
        if (toolBar != null && toolBar.getVisibility() == View.VISIBLE) {
            if (toolBtn != null && toolBtn.getVisibility() == View.VISIBLE) out.add(toolBtn);
            if (toolBtn2 != null && toolBtn2.getVisibility() == View.VISIBLE) out.add(toolBtn2);
        }
        return out;
    }

    private boolean toolShown() {
        return !toolChain().isEmpty();
    }

    /** 顶栏当前真的显示着的按钮，顺序 = 屏幕上的左右顺序。 */
    private List<Button> barChain() {
        List<Button> out = new ArrayList<Button>();
        if (backBtn != null && backBtn.getVisibility() == View.VISIBLE) out.add(backBtn);
        for (int i = 0; i < actBtns.length; i++) {
            Button b = actBtns[i];
            if (b != null && b.getVisibility() == View.VISIBLE) out.add(b);
        }
        return out;
    }

    /** 重画落点高亮：顶栏/底栏按钮亮描边，列表选中行变实心。 */
    private void paintNav() {
        List<Button> chain = barChain();
        Button hot = barIndex < chain.size() ? chain.get(barIndex) : null;
        styleBar(backBtn, area == AREA_BAR && backBtn == hot);
        for (int i = 0; i < actBtns.length; i++) {
            styleBar(actBtns[i], area == AREA_BAR && actBtns[i] == hot);
        }
        List<Button> tc = toolChain();
        for (int i = 0; i < tc.size(); i++) {
            styleToolBtn(tc.get(i), area == AREA_TOOL && i == Math.min(toolIndex, tc.size() - 1));
        }
        paintList();
    }

    private void styleBar(Button b, boolean on) {
        if (b == null) return;
        // 用纯圆角（Ui.round）而不是水波：paintNav 每次按键都会重设背景，
        // 每次 new RippleDrawable 都会让系统刷 4 行 "LayerDrawable: Invalid drawable added" 警告，把日志淹掉
        b.setBackground(on
                ? Ui.round(Theme.ROW_BTN_STROKE, Theme.ACCENT_TXT, dp(2.6f), dp(20))
                : Ui.round(Ui.BTN, dp(20)));
        b.setTextColor(Theme.TXT);
    }

    private void styleToolBtn(Button b, boolean on) {
        if (b == null) return;
        boolean danger = b == toolBtn2;
        int fill = danger ? Theme.BTN_DANGER : Theme.ROW_BTN_BG;
        int line = danger ? Theme.DANGER_TXT : Theme.ACCENT_TXT;
        b.setBackground(on ? Ui.round(fill, line, dp(2.6f), dp(22)) : Ui.round(fill, dp(22)));
    }

    private void paintList() {
        adapter.notifyDataSetChanged();
    }

    public void scrollToSelected() {
        if (list != null && selected >= 0) list.setSelection(selected);
    }

    private Button makeButton(String text, int sp) {
        Button b = new Button(getContext());
        b.setText(text);
        b.setTextSize(sp);
        b.setTextColor(Ui.TXT);
        b.setGravity(Gravity.CENTER);
        Ui.button(b, Ui.BTN, 20f);
        // 关键：按钮不能抢焦点。
        // 一用按键设备就退出触摸模式，Button 在非触摸模式下默认可聚焦，
        // 焦点会落到顶栏「＋ 新建」上，按 A 就变成了新建列表（用户踩到的坑）。
        // 列表页的方向/确认键统一由 MainActivity.handleKey() 驱动。
        noFocus(b);
        return b;
    }

    /** 统一关掉焦点能力（触摸点击照样有效）。 */
    private void noFocus(View v) {
        if (v == null) return;
        v.setFocusable(false);
        v.setFocusableInTouchMode(false);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private class Adapter extends BaseAdapter {
        public int getCount() {
            return rows.size();
        }

        public Object getItem(int p) {
            return rows.get(p);
        }

        public long getItemId(int p) {
            return p;
        }

        /** 首页片单卡片：色块图标 + 大字片名 + 集数胶囊，替代扁平表单行。 */
        private View cardView(Row r, int pos) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(14), dp(14), dp(14));
            boolean hot = pos == selected && area == AREA_LIST;
            int fill = hot ? Ui.CARD_SEL : Ui.CARD;
            row.setBackground(hot
                    ? Ui.press(fill, Theme.ACCENT_TXT, dp(2.2f), dp(18))
                    : Ui.press(fill, dp(18)));

            // 多选模式：勾选框
            if (selectMode) {
                TextView box = new TextView(getContext());
                box.setText(r.checked ? "☑" : "☐");
                box.setTextSize(24);
                box.setTextColor(r.checked ? Theme.ACCENT : Theme.TXT_DIM);
                box.setGravity(Gravity.CENTER);
                LayoutParams boxLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                boxLp.rightMargin = dp(10);
                row.addView(box, boxLp);
            }

            // 左侧色块图标：片名首字，按 hash 取色
            int[] pairs = {
                    Theme.BTN_PRIMARY, Theme.BLUE_MID, Theme.GREEN_DARK, Theme.GREEN_MID,
                    Theme.PURPLE_DARK, Theme.PURPLE_MID, Theme.AMBER_DARK, Theme.AMBER_MID,
                    Theme.PINK_DARK, Theme.PINK_MID
            };
            int h = r.label.hashCode();
            int bg = pairs[(h & 0x7fffffff) % pairs.length];
            TextView tile = new TextView(getContext());
            String first = r.label.isEmpty() ? "▶" : r.label.substring(0, 1);
            tile.setText(first);
            tile.setTextSize(30);
            tile.setTextColor(Theme.TXT);
            tile.setGravity(Gravity.CENTER);
            tile.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
            tile.setBackground(Ui.round(bg, dp(14)));
            row.addView(tile, new LinearLayout.LayoutParams(dp(84), dp(84)));

            // 中间：片名（大字）+ 集数胶囊
            LinearLayout mid = new LinearLayout(getContext());
            mid.setOrientation(VERTICAL);
            mid.setGravity(Gravity.LEFT);
            LayoutParams midLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            midLp.leftMargin = dp(18);
            row.addView(mid, midLp);

            TextView name = new TextView(getContext());
            name.setText(r.label);
            name.setTextSize(21);
            name.setTextColor(r.dim ? Ui.TXT_SUB : Ui.TXT);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            mid.addView(name, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (r.sub != null && r.sub.length() > 0) {
                TextView tag = new TextView(getContext());
                tag.setText("  " + r.sub + "  ");
                tag.setTextSize(13);
                tag.setTextColor(Theme.ACCENT_TXT);
                tag.setBackground(Ui.round(Theme.TAG_BG_CARD, dp(10)));
                LayoutParams tagLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tagLp.topMargin = dp(8);
                mid.addView(tag, tagLp);
            }

            // 右侧操作按钮（⋯）
            if (r.actions != null) {
                for (int i = 0; i < r.actions.length; i++) {
                    final Row fr = r;
                    final int which = i;
                    TextView b = new TextView(getContext());
                    b.setText(r.actions[i]);
                    b.setTextSize(19);
                    b.setTextColor(Theme.TXT_SOFT);
                    b.setGravity(Gravity.CENTER);
                    Ui.chip(b, Ui.BTN_SOFT, 14f);
                    b.setOnClickListener(new OnClickListener() {
                        public void onClick(View v) {
                            if (listener != null) listener.onRowAction(fr, which);
                        }
                    });
                    LayoutParams blp = new LayoutParams(dp(56), dp(52));
                    blp.leftMargin = dp(10);
                    row.addView(b, blp);
                }
            }
            return row;
        }

        public View getView(int pos, View convert, ViewGroup parent) {
            Row r = rows.get(pos);

            // 外层只负责间距，内层才是圆角卡片（ListView 会吃掉 item 的 margin，所以用 padding 垫）
            android.widget.FrameLayout shell = new android.widget.FrameLayout(getContext());
            shell.setPadding(dp(14), dp(5), dp(14), dp(5));

            if (r.card) {
                shell.addView(cardView(r, pos), new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return shell;
            }

            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(12), dp(14), dp(12));
            int fill = pos == selected ? Ui.CARD_SEL : (r.dim ? Ui.CARD_DIM : Ui.CARD);
            // 多选模式：勾上的行给一块淡蓝底，扫一眼就知道选了哪些
            if (selectMode && r.checked && pos != selected) fill = Theme.CARD_SEL;
            // 落点在顶栏/底栏时，列表里的「选中行」只留淡底，别跟高亮的按钮抢视线
            boolean hot = pos == selected && area == AREA_LIST;
            if (!hot && pos == selected) fill = Theme.ROW_HOVER;
            row.setBackground(hot
                    ? Ui.press(fill, Theme.ROW_HOVER_STROKE, dp(1.2f), dp(16))
                    : Ui.press(fill, dp(16)));
            shell.addView(row, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (selectMode) {
                TextView box = new TextView(getContext());
                box.setText(r.checked ? "☑" : "☐");
                box.setTextSize(21);
                box.setTextColor(r.checked ? Theme.ACCENT : Theme.TXT_DIM);
                box.setGravity(Gravity.CENTER);
                box.setPadding(0, 0, dp(2), 0);
                row.addView(box);
            }

            if (r.icon != null && r.icon.length() > 0) {
                TextView icon = new TextView(getContext());
                icon.setText(r.icon);
                icon.setTextSize(20);
                row.addView(icon);
            }

            TextView name = new TextView(getContext());
            name.setText(r.label);
            name.setTextSize(18);
            name.setTextColor(r.dim ? Theme.TXT_SUB : (r.dir ? Theme.TXT_SOFT : Theme.ACCENT_TXT));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LayoutParams lp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = dp(14);
            row.addView(name, lp);

            if (r.sub != null && r.sub.length() > 0) {
                TextView size = new TextView(getContext());
                size.setText(r.sub);
                size.setTextSize(13);
                size.setTextColor(Theme.TXT_DIM);
                row.addView(size);
            }

            // 行右侧操作按钮：可视化的删除 / 排序 / 更多
            if (r.actions != null) {
                for (int i = 0; i < r.actions.length; i++) {
                    String t = r.actions[i];
                    if (t == null || t.length() == 0) continue;
                    final Row fr = r;
                    final int which = i;
                    TextView b = new TextView(getContext());
                    b.setText(t);
                    b.setTextSize(17);
                    b.setGravity(Gravity.CENTER);
                    boolean del = "✕".equals(t);
                    b.setTextColor(del ? Theme.DANGER_TXT_LT2 : Theme.TXT_SOFT);
                    Ui.chip(b, del ? Ui.BTN_DANGER : Ui.BTN_SOFT, 14f);
                    b.setOnClickListener(new OnClickListener() {
                        public void onClick(View v) {
                            if (listener != null) listener.onRowAction(fr, which);
                        }
                    });
                    LayoutParams blp = new LayoutParams(dp(52), dp(46));
                    blp.leftMargin = dp(10);
                    row.addView(b, blp);
                }
            }
            return shell;
        }
    }
}
