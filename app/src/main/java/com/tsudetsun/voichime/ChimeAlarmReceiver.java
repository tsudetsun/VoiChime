package com.tsudetsun.voichime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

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
        ContextCompat.startForegroundService(context, serviceIntent);
    }
}
