package com.tsudetsun.voichime;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.core.app.NotificationCompat;

import java.io.File;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;
import android.util.Log;

public class TimeSignalService extends Service {
    public static final String ACTION_CHIME = "com.tsudetsun.voichime.ACTION_CHIME";
    public static final String EXTRA_TARGET_TIME = "targetTime";

    /** アラームが大きく遅延した場合は鳴らさない（ms） */
    private static final long MAX_LATENESS_MS = 30_000L;
    private static final long WAKE_LOCK_TIMEOUT_MS = 60_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private static final String TAG = "ChimeService";
    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = focusChange -> {};
    private RandomVoicePreset randomVoicePreset;
    private static final String CHANNEL_ID = "timesignal_channel";
    private static final int NOTIFICATION_ID = 1;

    private PowerManager.WakeLock wakeLock;
    private SharedPreferences prefs;
    private Runnable pendingVoice;
    /** 再生中の MediaPlayer を強参照で保持する（GC で回収されて再生が途中で止まるのを防ぐ） */
    private final Set<MediaPlayer> activePlayers = new HashSet<>();

    // 設定変更（間隔・ビープ・ON/OFF）時にアラームを組み直す
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (p, key) -> {
        if ("intervalMinutes".equals(key) || "beepEnabled".equals(key) || "signalEnabled".equals(key)) {
            if (p.getBoolean("signalEnabled", true)) {
                ChimeScheduler.scheduleNext(this);
            } else {
                ChimeScheduler.cancel(this);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(prefListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("isPreview", false)) {
            // 試聴はフォアグラウンド化しない（常駐通知を残さない）
            startAudioFocus();

            String voiceId = intent.getStringExtra("selectedVoice");
            if ("random".equals(voiceId)) {
                voiceId = getRandomVoicePreset().getRandomVoiceId();
            }

            float volume = intent.getFloatExtra("volume", 1.0f);
            playChime(voiceId, 0, 0, volume, () -> {
                // 時報がOFFなら試聴後にサービスを終了する
                if (!prefs.getBoolean("signalEnabled", true) && activePlayers.isEmpty()) {
                    stopSelf();
                }
            });
            return START_NOT_STICKY;
        }

        showForegroundNotification();

        boolean isSignalEnabled = prefs.getBoolean("signalEnabled", true);
        if (!isSignalEnabled) {
            ChimeScheduler.cancel(this);
            abandonAudioFocus();
            stopSelf();
            return START_NOT_STICKY;
        }

        long handledTarget = 0L;
        if (intent != null && ACTION_CHIME.equals(intent.getAction())) {
            handledTarget = intent.getLongExtra(EXTRA_TARGET_TIME, 0L);
            handleChime(handledTarget);
        }

        // 次回の時報を予約
        ChimeScheduler.scheduleNext(this, handledTarget);
        return START_STICKY;
    }

    /**
     * アラーム発火時の処理。targetTime は時報の正時（秒0）。
     * ビープ有効時はアラームが targetTime - 4秒 に来るので、ビープを鳴らしてから targetTime + 1秒 に音声を鳴らす。
     */
    private void handleChime(long targetTime) {
        if (targetTime <= 0) return;

        boolean isBeepEnabled = prefs.getBoolean("beepEnabled", true);
        long voiceTime = targetTime + (isBeepEnabled ? ChimeScheduler.VOICE_DELAY_WITH_BEEP_MS : 0L);
        long now = System.currentTimeMillis();

        if (now - voiceTime > MAX_LATENESS_MS) {
            Log.w(TAG, "アラームが遅延したため時報をスキップ: " + (now - voiceTime) + "ms");
            return;
        }

        acquireWakeLock();
        startAudioFocus();

        if (isBeepEnabled && now < targetTime) {
            playBeepChime();
        }

        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(targetTime);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int minute = cal.get(Calendar.MINUTE);

        if (pendingVoice != null) {
            handler.removeCallbacks(pendingVoice);
        }
        pendingVoice = () -> {
            pendingVoice = null;
            String voiceId = getVoiceType();
            float volume = prefs.getInt("volume_" + voiceId, 100) / 100f;
            playChime(voiceId, hour, minute, volume, this::releaseWakeLock);
        };
        long delay = Math.max(0L, voiceTime - System.currentTimeMillis());
        handler.postAtTime(pendingVoice, SystemClock.uptimeMillis() + delay);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.d("TimeSignalService", "サービスが停止されました");
        if (pendingVoice != null) {
            handler.removeCallbacks(pendingVoice);
            pendingVoice = null;
        }
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener);
        if (!prefs.getBoolean("signalEnabled", true)) {
            ChimeScheduler.cancel(this);
        }
        releaseAll(activePlayers.toArray(new MediaPlayer[0]));
        releaseWakeLock();
        stopForeground(true);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void acquireWakeLock() {
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiChime:chime");
            wakeLock.setReferenceCounted(false);
        }
        wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "時報通知",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("時報アプリがバックグラウンドで動作中です");
            channel.setSound(null, null);
            channel.enableVibration(false);

            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private void showForegroundNotification() {
        createNotificationChannel();

        Intent notificationIntent = new Intent(this, MainActivity.class);
        notificationIntent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        PendingIntent pendingIntent = PendingIntent.getActivity(
                this,
                0,
                notificationIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, StopServiceReceiver.class);
        PendingIntent stopPendingIntent = PendingIntent.getBroadcast(this, 0, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("VoiChime")
                .setContentText("時報作動中")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(pendingIntent)
                .setOngoing(false)
                .setAutoCancel(false)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setSound(null)
                .setVibrate(null)
                .addAction(R.drawable.ic_stop, "停止", stopPendingIntent);

        startForeground(NOTIFICATION_ID, builder.build());
    }

    private void playBeepChime() {
        MediaPlayer beepPlayer = MediaPlayer.create(this, R.raw.time_signal_beep);
        if (beepPlayer == null) {
            Log.e(TAG, "ビープ音の MediaPlayer 生成に失敗しました");
            return;
        }
        beepPlayer.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        activePlayers.add(beepPlayer);
        beepPlayer.setOnCompletionListener(mp -> releaseAll(mp));
        beepPlayer.setOnErrorListener((mp, what, extra) -> {
            releaseAll(mp);
            return true;
        });
        beepPlayer.start();
    }

    /**
     * 音声時報を再生する。onFinished は再生完了・失敗のいずれでも1回呼ばれる。
     */
    public void playChime(String selectedVoice, int hour, int minute, float volume, Runnable onFinished) {
        MediaPlayer introPlayer = null;
        MediaPlayer hourPlayer = null;
        MediaPlayer minutePlayer = null;
        MediaPlayer outroPlayer = null;

        File presetFolder = new File(getExternalFilesDir("voice_presets").getAbsolutePath(), selectedVoice);
        File introFile = new File(presetFolder, selectedVoice + "_intro.wav");
        File hourFile = new File(presetFolder, selectedVoice + "_hour" + hour + ".wav");
        File minuteFile = new File(presetFolder, selectedVoice + "_minute" + minute + ".wav");
        File outroFile = new File(presetFolder, selectedVoice + "_outro.wav");

        boolean useExternalFiles = introFile.exists() && hourFile.exists() && minuteFile.exists() && outroFile.exists();

        try {
            if (useExternalFiles) {
                introPlayer = new MediaPlayer();
                hourPlayer = new MediaPlayer();
                minutePlayer = new MediaPlayer();
                outroPlayer = new MediaPlayer();

                introPlayer.setDataSource(introFile.getAbsolutePath());
                hourPlayer.setDataSource(hourFile.getAbsolutePath());
                minutePlayer.setDataSource(minuteFile.getAbsolutePath());
                outroPlayer.setDataSource(outroFile.getAbsolutePath());

                introPlayer.prepare();
                hourPlayer.prepare();
                minutePlayer.prepare();
                outroPlayer.prepare();
            } else {
                int introResId = getResources().getIdentifier(selectedVoice + "_intro", "raw", getPackageName());
                int hourResId = getResources().getIdentifier(selectedVoice + "_hour" + hour, "raw", getPackageName());
                int minuteResId = getResources().getIdentifier(selectedVoice + "_minute" + minute, "raw", getPackageName());
                int outroResId = getResources().getIdentifier(selectedVoice + "_outro", "raw", getPackageName());

                if (introResId == 0 || hourResId == 0 || minuteResId == 0 || outroResId == 0) {
                    Log.w(TAG, "音声ファイルが見つかりません: intro=" + introResId + ", hour=" + hourResId + ", minute=" + minuteResId + ", outro=" + outroResId);
                    finishPlayback(onFinished);
                    return;
                }

                introPlayer = MediaPlayer.create(this, introResId);
                hourPlayer = MediaPlayer.create(this, hourResId);
                minutePlayer = MediaPlayer.create(this, minuteResId);
                outroPlayer = MediaPlayer.create(this, outroResId);
            }

            if (introPlayer == null || hourPlayer == null || minutePlayer == null || outroPlayer == null) {
                throw new IllegalStateException("MediaPlayer の生成に失敗しました");
            }

            introPlayer.setVolume(volume, volume);
            hourPlayer.setVolume(volume, volume);
            minutePlayer.setVolume(volume, volume);
            outroPlayer.setVolume(volume, volume);
        } catch (Exception e) {
            Log.e(TAG, "音声ファイルの読み込みに失敗", e);
            releaseAll(introPlayer, hourPlayer, minutePlayer, outroPlayer);
            finishPlayback(onFinished);
            return;
        }

        final MediaPlayer intro = introPlayer;
        final MediaPlayer hourP = hourPlayer;
        final MediaPlayer minuteP = minutePlayer;
        final MediaPlayer outro = outroPlayer;
        for (MediaPlayer p : new MediaPlayer[]{intro, hourP, minuteP, outro}) {
            // パート切り替え中に CPU がスリープしないようにする
            p.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            activePlayers.add(p);
        }
        final boolean[] finished = {false};
        final Runnable cleanup = () -> {
            if (finished[0]) return;
            finished[0] = true;
            releaseAll(intro, hourP, minuteP, outro);
            finishPlayback(onFinished);
        };

        MediaPlayer.OnErrorListener errorListener = (mp, what, extra) -> {
            Log.e(TAG, "再生エラー what=" + what + " extra=" + extra);
            cleanup.run();
            return true;
        };
        intro.setOnErrorListener(errorListener);
        hourP.setOnErrorListener(errorListener);
        minuteP.setOnErrorListener(errorListener);
        outro.setOnErrorListener(errorListener);

        intro.setOnCompletionListener(mp -> hourP.start());
        hourP.setOnCompletionListener(mp -> minuteP.start());
        minuteP.setOnCompletionListener(mp -> outro.start());
        outro.setOnCompletionListener(mp -> cleanup.run());

        try {
            intro.start();
        } catch (Exception e) {
            Log.e(TAG, "introPlayer の再生中に例外", e);
            cleanup.run();
        }
    }

    private void finishPlayback(Runnable onFinished) {
        abandonAudioFocus();
        if (onFinished != null) {
            onFinished.run();
        }
    }

    private void releaseAll(MediaPlayer... players) {
        for (MediaPlayer p : players) {
            if (p != null) {
                activePlayers.remove(p);
                try {
                    p.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private RandomVoicePreset getRandomVoicePreset() {
        if (randomVoicePreset == null) {
            randomVoicePreset = new RandomVoicePreset(this);
        }
        return randomVoicePreset;
    }

    private String getVoiceType() {
        String selectedVoiceId = prefs.getString("voiceType", "tsukuyomichan");
        if ("random".equals(selectedVoiceId)) {
            return getRandomVoicePreset().getRandomVoiceId();
        }
        return selectedVoiceId;
    }

    private void startAudioFocus() {
        AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        int result = audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        );
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.w(TAG, "Audio focus not granted.");
        }
    }

    private void abandonAudioFocus() {
        AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        audioManager.abandonAudioFocus(focusChangeListener);
    }
}
