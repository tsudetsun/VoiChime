package com.tsudetsun.voichime;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import java.util.Calendar;

/**
 * AlarmManager で次回の時報を予約する。
 * Handler の毎秒ポーリングと違い、端末スリープ中/Doze中でも発火する。
 */
public final class ChimeScheduler {
    private static final String TAG = "ChimeScheduler";
    private static final int REQUEST_CODE = 2001;

    /** ビープ有効時、アラームは正時の何ms前に発火させるか（ビープ開始タイミング） */
    static final long BEEP_LEAD_MS = 4_000L;
    /** ビープ有効時、音声は正時の何ms後に鳴らすか */
    static final long VOICE_DELAY_WITH_BEEP_MS = 1_000L;

    private ChimeScheduler() {}

    /**
     * 現在の設定に合わせてアラームと「時報作動中」通知を更新する。
     * 設定変更時・起動時・再起動時に呼ぶ。
     */
    public static void refresh(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (prefs.getBoolean("signalEnabled", true)) {
            scheduleNext(context, 0L);
            ChimeNotifications.show(context);
        } else {
            cancel(context);
            ChimeNotifications.cancel(context);
        }
    }

    public static void scheduleNext(Context context) {
        scheduleNext(context, 0L);
    }

    /**
     * @param handledTarget 直前に処理した時報の正時。アラームが早めに届いた場合に同じ時刻を再予約しないためのもの（0 なら無視）
     */
    public static void scheduleNext(Context context, long handledTarget) {
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        int interval = prefs.getInt("intervalMinutes", 30);
        boolean beep = prefs.getBoolean("beepEnabled", true);
        long lead = beep ? BEEP_LEAD_MS : 0L;

        long now = Math.max(System.currentTimeMillis(), handledTarget);
        long target = nextTargetTime(now, interval, lead);
        long triggerAt = target - lead;

        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = buildPendingIntent(context, target);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            Log.w(TAG, "正確なアラームが許可されていないため、非正確アラームで予約します");
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
        } else {
            am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi);
        }
        Log.d(TAG, "次回の時報を予約: target=" + target + " triggerAt=" + triggerAt);
    }

    public static void cancel(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        am.cancel(buildPendingIntent(context, 0L));
    }

    /** now より後に発火（target - lead > now）する、interval 分区切りの次の正時を返す */
    static long nextTargetTime(long now, int intervalMinutes, long lead) {
        if (intervalMinutes <= 0) intervalMinutes = 30;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        int minute = cal.get(Calendar.MINUTE);
        cal.set(Calendar.MINUTE, (minute / intervalMinutes) * intervalMinutes);
        while (cal.getTimeInMillis() - lead <= now) {
            cal.add(Calendar.MINUTE, intervalMinutes);
        }
        return cal.getTimeInMillis();
    }

    private static PendingIntent buildPendingIntent(Context context, long target) {
        Intent intent = new Intent(context, ChimeAlarmReceiver.class);
        intent.putExtra(TimeSignalService.EXTRA_TARGET_TIME, target);
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
