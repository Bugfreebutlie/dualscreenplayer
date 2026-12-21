package com.gamma.dualscreenplayer;

import android.content.Context;
import android.os.BatteryManager;

/** v1.96：副屏电量百分比读数（下屏各页共用）。 */
final class Batt {
    private Batt() {
    }

    static int pct(Context c) {
        try {
            BatteryManager bm = (BatteryManager) c.getApplicationContext()
                    .getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int v = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (v >= 0 && v <= 100) return v;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 「电量 88%」/「电量 --」 */
    static String text(Context c) {
        int p = pct(c);
        return p < 0 ? L.t("电量 --") : L.t("电量 ") + p + "%";
    }
}
