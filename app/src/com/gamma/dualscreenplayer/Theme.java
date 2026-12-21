package com.gamma.dualscreenplayer;

/**
 * 统一主题色板：蓝灰提亮。
 *
 * 整套界面（含上屏待机碟片、下屏工作台、双源、帮助、儿童 PIN 等）颜色只从这里取，
 * 以后换肤只改本文件。Ui 的语义常量（BG/CARD/BTN...）也直接指向这里。
 */
final class Theme {

    private Theme() {
    }

    /* ---------------- 基底与层级 ---------------- */
    static final int BG = 0xFF1E2738;            // 页面底
    static final int STAGE = 0xFF19212F;         // 上屏待机/影院舞台底
    static final int BAR = 0xFF263145;           // 顶栏 / 底栏
    static final int CARD = 0xFF2C394F;          // 列表卡片
    static final int CARD_DIM = 0xFF263247;      // 置灰卡片
    static final int CARD_SEL = 0xFF3A5B92;      // 选中卡片
    static final int CARD_ALT = 0xFF323F55;      // 帮助页次级卡
    static final int LINE = 0xFF3B4A62;          // 分隔线 / 描边

    /* ---------------- 按钮 ---------------- */
    static final int BTN = 0xFF3E4F6B;           // 普通按钮
    static final int BTN_SOFT = 0xFF33405A;      // 更淡的按钮
    static final int BTN_PRIMARY = 0xFF3F6FB5;   // 主按钮（播放）
    static final int BTN_TEAL = 0xFF406178;      // 次级青按钮（选片）
    static final int BTN_DANGER = 0xFF5E2F3B;    // 危险按钮
    static final int DANGER_STROKE = 0xFF7A3E4C;
    static final int DANGER_STROKE_SOFT = 0xFF7E3A44;
    static final int QUIT = 0xFF9E3D4B;          // 退出按钮

    /* ---------------- 文字 ---------------- */
    static final int TXT = 0xFFFFFFFF;
    static final int TXT_SOFT = 0xFFF2F6FC;
    static final int TXT_MED = 0xFFC4CEDD;
    static final int TXT_SUB = 0xFFB4C0D3;
    static final int TXT_SUB_LT = 0xFFD3DBE6;
    static final int TXT_DIM = 0xFF9AA8BD;
    static final int TXT_MUTED = 0xFFA8B4C6;
    static final int TXT_PLACEHOLDER = 0xFFB7C2D2;

    /* ---------------- 强调色（青蓝） ---------------- */
    static final int ACCENT = 0xFF8AD6FF;        // 焦点/主强调
    static final int ACCENT_TXT = 0xFFA3DCFF;    // 强调文字
    static final int ACCENT_LT = 0xFFC6E6FF;     // 浅强调文字
    static final int ACCENT_SUB = 0xFFA6C4DE;    // 标签文字
    static final int ACCENT_BANNER = 0xFFAFD6F7; // 上屏 HUD 文字
    static final int BLUE = 0xFF5FA9F0;          // 进度条/次级蓝
    static final int BLUE_MID = 0xFF5C93DA;      // 中蓝
    static final int BLUE_STROKE = 0xFF6FA3D8;   // 按钮亮边

    /* ---------------- 行内小元件 ---------------- */
    static final int NOW_BAR_BG = 0xFF263A55;    // 正在播放条
    static final int NOW_BAR_STROKE = 0xFF426996;
    static final int ROW_BTN_BG = 0xFF33465F;
    static final int ROW_BTN_STROKE = 0xFF4A7BB5;
    static final int ROW_HOVER = 0xFF35455F;
    static final int ROW_HOVER_STROKE = 0xFF5C8FCC;
    static final int TAG_BG = 0xFF2E4058;        // 小标签底
    static final int TAG_BG_ALT = 0xFF35546F;
    static final int TAG_BG_CARD = 0xFF38527A;
    static final int KEYCAP_BG = 0xFF3A4860;     // 帮助页键帽
    static final int KID_KEY_STROKE = 0xFF4A5C74;

    /* ---------------- 语义色（绿/紫/琥珀/粉） ---------------- */
    static final int GREEN = 0xFF5FD08A;
    static final int GREEN_LT = 0xFF9FEDB2;
    static final int GREEN_LT2 = 0xFFA8E8AC;
    static final int GREEN_DARK = 0xFF2F6B5E;
    static final int GREEN_MID = 0xFF4FBF95;
    static final int GREEN_TXT = 0xFF9FE6C2;
    static final int GREEN_CARD = 0xFF2F6355;

    static final int PURPLE_DARK = 0xFF5A4A8A;
    static final int PURPLE_MID = 0xFF9278D6;
    static final int PURPLE_TXT = 0xFFCDBBF0;
    static final int PURPLE_CARD = 0xFF51457A;

    static final int AMBER_DARK = 0xFF7A5F33;
    static final int AMBER_MID = 0xFFD6A050;
    static final int AMBER_TXT = 0xFFFFD68C;

    static final int PINK_DARK = 0xFF7A3B55;
    static final int PINK_MID = 0xFFD67392;
    static final int PINK_TXT = 0xFFFFB0C9;

    static final int DANGER_TXT = 0xFFD67E7E;
    static final int DANGER_TXT_LT = 0xFFFFD2D2;
    static final int DANGER_TXT_LT2 = 0xFFFFC4C4;
    static final int DANGER_TXT_LT3 = 0xFFFFD0D0;
    static final int WARN = 0xFFFFC57F;

    /* ---------------- 双源相关 ---------------- */
    static final int DUAL_BTN = 0xFF33475C;
    static final int DUAL_LINE = 0xFF718CA3;
    static final int DUAL_TXT_DIM = 0xFF9EACBC;
    static final int DUAL_BLUE_TXT = 0xFFA6D3FA;

    /* ---------------- 带透明度的浮层 ---------------- */
    static final int HUD_BG = 0xE6222E42;
    static final int TOGGLE_BG = 0xCC2A3548;
    static final int BANNER_BG = 0xF0223048;
    static final int CARD_SEL_A = 0xF03A5B92;
    static final int GREEN_A = 0xF02F6B5E;
    static final int HOVER_STROKE_A = 0x405C8FCC;

    /* ---------------- 碟片（上屏待机） ---------------- */
    static final int DISC_SHADOW = 0xFF121927;
    static final int DISC_BODY = 0xFF27324A;
}
