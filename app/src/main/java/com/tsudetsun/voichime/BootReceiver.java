package com.tsudetsun.voichime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 再起動・アプリ更新・時刻/タイムゾーン変更時に時報アラームを組み直す。
 * （Android 15 以降は BOOT_COMPLETED から mediaPlayback の FGS を起動できないため、ここではアラーム予約のみ行う）
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        ChimeScheduler.refresh(context);
    }
}
