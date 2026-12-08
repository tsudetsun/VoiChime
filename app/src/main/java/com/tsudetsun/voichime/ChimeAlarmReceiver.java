package com.tsudetsun.voichime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.core.content.ContextCompat;

/** ChimeScheduler が予約したアラームを受けて、サービスに時報再生を依頼する */
public class ChimeAlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (!prefs.getBoolean("signalEnabled", true)) {
            return;
        }
        Intent serviceIntent = new Intent(context, TimeSignalService.class);
        serviceIntent.setAction(TimeSignalService.ACTION_CHIME);
        serviceIntent.putExtra(TimeSignalService.EXTRA_TARGET_TIME,
                intent.getLongExtra(TimeSignalService.EXTRA_TARGET_TIME, 0L));
        try {
            ContextCompat.startForegroundService(context, serviceIntent);
        } catch (IllegalStateException e) {
            // 正確なアラームの権限が無い等でバックグラウンドからの FGS 起動が拒否された場合
            Log.e("ChimeAlarmReceiver", "時報サービスを起動できませんでした", e);
            ChimeScheduler.scheduleNext(context,
                    intent.getLongExtra(TimeSignalService.EXTRA_TARGET_TIME, 0L));
        }
    }
}
