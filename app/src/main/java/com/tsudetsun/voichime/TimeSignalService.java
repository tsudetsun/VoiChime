package com.tsudetsun.voichime;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 時報・試聴の再生を行うサービス。
 * 常駐はせず、ChimeAlarmReceiver からの時報要求（フォアグラウンド）または
 * 設定画面からの試聴要求で起動し、再生が終わると自分で停止する。
 */
public class TimeSignalService extends Service {
    public static final String ACTION_CHIME = "com.tsudetsun.voichime.ACTION_CHIME";
    public static final String EXTRA_TARGET_TIME = "targetTime";

    private static final String TAG = "ChimeService";
    /** アラームが大きく遅延した場合は鳴らさない（ms） */
    private static final long MAX_LATENESS_MS = 30_000L;
    private static final long WAKE_LOCK_TIMEOUT_MS = 60_000L;

    private static final AudioAttributes AUDIO_ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService prepareExecutor = Executors.newSingleThreadExecutor();
    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = focusChange -> {};
    private AudioFocusRequest focusRequest;
    private boolean hasAudioFocus = false;

    private RandomVoicePreset randomVoicePreset;
    private PowerManager.WakeLock wakeLock;
    private SharedPreferences prefs;
    private boolean isForeground = false;

    /** 正時に鳴らす音声の待機タスク */
    private Runnable pendingVoice;
    /** 準備中・再生中のチェーン（強参照で保持し、GC による再生中断を防ぐ） */
    private final Set<Chain> activeChains = new HashSet<>();
    /** 再生中のビープ音 */
    private final Set<MediaPlayer> beepPlayers = new HashSet<>();
    /** 現在の試聴（連打時は前の試聴を止める） */
    private Chain currentPreview;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CHIME.equals(intent.getAction())) {
            // startForegroundService で起動されているので必ずフォアグラウンド化する
            startForegroundCompat();

            if (!prefs.getBoolean("signalEnabled", true)) {
                stopIfIdle();
                return START_NOT_STICKY;
            }

            long targetTime = intent.getLongExtra(EXTRA_TARGET_TIME, 0L);
            ChimeScheduler.scheduleNext(this, targetTime);
            handleChime(targetTime);
            stopIfIdle();
            return START_NOT_STICKY;
        }

        if (intent != null && intent.getBooleanExtra("isPreview", false)) {
            String voiceId = intent.getStringExtra("selectedVoice");
            if ("random".equals(voiceId)) {
                voiceId = getRandomVoicePreset().getRandomVoiceId();
            }
            float volume = intent.getFloatExtra("volume", 1.0f);

            if (currentPreview != null) {
                // onFinished（stopIfIdle）を呼ぶと新しい試聴の前にサービスが止まるので黙って止める
                currentPreview.cancelSilently();
            }
            requestAudioFocus();
            currentPreview = playChime(voiceId, 0, 0, volume, this::stopIfIdle);
            return START_NOT_STICKY;
        }

        stopIfIdle();
        return START_NOT_STICKY;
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

        if (!requestAudioFocus()) {
            // 通話中などでフォーカスが取れない場合は鳴らさない
            Log.w(TAG, "オーディオフォーカスを取得できないため時報をスキップ");
            return;
        }

        acquireWakeLock();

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
            playChime(voiceId, hour, minute, volume, () -> {
                releaseWakeLock();
                stopIfIdle();
            });
        };
        long delay = Math.max(0L, voiceTime - System.currentTimeMillis());
        handler.postAtTime(pendingVoice, SystemClock.uptimeMillis() + delay);
    }

    /** 再生中・待機中のものが無ければサービスを終了する */
    private void stopIfIdle() {
        if (!activeChains.isEmpty() || !beepPlayers.isEmpty() || pendingVoice != null) {
            return;
        }
        abandonAudioFocus();
        releaseWakeLock();
        if (isForeground) {
            // 時報が有効なら「時報作動中」通知は残す
            boolean keepNotification = prefs.getBoolean("signalEnabled", true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(keepNotification ? STOP_FOREGROUND_DETACH : STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(!keepNotification);
            }
            isForeground = false;
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.d(TAG, "サービスが停止されました");
        if (pendingVoice != null) {
            handler.removeCallbacks(pendingVoice);
            pendingVoice = null;
        }
        for (Chain chain : new ArrayList<>(activeChains)) {
            chain.cancelSilently();
        }
        for (MediaPlayer p : new ArrayList<>(beepPlayers)) {
            safeRelease(p);
        }
        beepPlayers.clear();
        prepareExecutor.shutdownNow();
        abandonAudioFocus();
        releaseWakeLock();
        if (!prefs.getBoolean("signalEnabled", true)) {
            ChimeNotifications.cancel(this);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ChimeNotifications.NOTIFICATION_ID, ChimeNotifications.build(this),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(ChimeNotifications.NOTIFICATION_ID, ChimeNotifications.build(this));
        }
        isForeground = true;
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

    private void playBeepChime() {
        MediaPlayer beepPlayer = MediaPlayer.create(this, R.raw.time_signal_beep, AUDIO_ATTRIBUTES,
                getAudioSessionId());
        if (beepPlayer == null) {
            Log.e(TAG, "ビープ音の MediaPlayer 生成に失敗しました");
            return;
        }
        beepPlayer.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        beepPlayers.add(beepPlayer);
        beepPlayer.setOnCompletionListener(this::onBeepFinished);
        beepPlayer.setOnErrorListener((mp, what, extra) -> {
            onBeepFinished(mp);
            return true;
        });
        beepPlayer.start();
    }

    private void onBeepFinished(MediaPlayer mp) {
        beepPlayers.remove(mp);
        safeRelease(mp);
        stopIfIdle();
    }

    private int getAudioSessionId() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        return am.generateAudioSessionId();
    }

    /**
     * 音声時報（intro → 時 → 分 → outro）を再生する。
     * ファイルの準備はバックグラウンドスレッドで行い、再生はメインスレッドで行う。
     * onFinished は再生完了・失敗・中断のいずれでも1回だけメインスレッドで呼ばれる。
     */
    private Chain playChime(String selectedVoice, int hour, int minute, float volume, Runnable onFinished) {
        Chain chain = new Chain(onFinished);
        activeChains.add(chain);

        File presetRoot = getExternalFilesDir("voice_presets");
        prepareExecutor.execute(() -> {
            MediaPlayer[] players;
            try {
                players = preparePlayers(presetRoot, selectedVoice, hour, minute, volume);
            } catch (Exception e) {
                Log.e(TAG, "音声ファイルの読み込みに失敗", e);
                players = null;
            }
            final MediaPlayer[] prepared = players;
            handler.post(() -> chain.start(prepared));
        });
        return chain;
    }

    /** バックグラウンドスレッドで呼ばれる。失敗時は生成済みのものを解放して null を返す。 */
    private MediaPlayer[] preparePlayers(File presetRoot, String voice, int hour, int minute, float volume)
            throws Exception {
        String[] parts = {"_intro", "_hour" + hour, "_minute" + minute, "_outro"};
        MediaPlayer[] players = new MediaPlayer[parts.length];

        File presetFolder = presetRoot != null ? new File(presetRoot, voice) : null;
        boolean useExternalFiles = presetFolder != null;
        if (useExternalFiles) {
            for (String part : parts) {
                if (!new File(presetFolder, voice + part + ".wav").exists()) {
                    useExternalFiles = false;
                    break;
                }
            }
        }

        try {
            for (int i = 0; i < parts.length; i++) {
                if (useExternalFiles) {
                    MediaPlayer p = new MediaPlayer();
                    players[i] = p;
                    p.setAudioAttributes(AUDIO_ATTRIBUTES);
                    p.setDataSource(new File(presetFolder, voice + parts[i] + ".wav").getAbsolutePath());
                    p.prepare();
                } else {
                    int resId = getResources().getIdentifier(voice + parts[i], "raw", getPackageName());
                    if (resId == 0) {
                        throw new IllegalStateException("音声ファイルが見つかりません: " + voice + parts[i]);
                    }
                    players[i] = MediaPlayer.create(this, resId, AUDIO_ATTRIBUTES, getAudioSessionId());
                    if (players[i] == null) {
                        throw new IllegalStateException("MediaPlayer の生成に失敗しました: " + voice + parts[i]);
                    }
                }
                players[i].setVolume(volume, volume);
                players[i].setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            }
            return players;
        } catch (Exception e) {
            for (MediaPlayer p : players) safeRelease(p);
            throw e;
        }
    }

    /** intro → 時 → 分 → outro の連続再生 */
    private class Chain {
        private final Runnable onFinished;
        private MediaPlayer[] players;
        private boolean finished = false;

        Chain(Runnable onFinished) {
            this.onFinished = onFinished;
        }

        /** メインスレッドで呼ぶ */
        void start(MediaPlayer[] prepared) {
            if (finished) {
                // 準備中にキャンセルされた
                if (prepared != null) for (MediaPlayer p : prepared) safeRelease(p);
                return;
            }
            if (prepared == null) {
                finish();
                return;
            }
            players = prepared;
            MediaPlayer.OnErrorListener errorListener = (mp, what, extra) -> {
                Log.e(TAG, "再生エラー what=" + what + " extra=" + extra);
                finish();
                return true;
            };
            for (int i = 0; i < players.length; i++) {
                final int next = i + 1;
                players[i].setOnErrorListener(errorListener);
                players[i].setOnCompletionListener(mp -> {
                    if (finished) return;
                    if (next < players.length) {
                        players[next].start();
                    } else {
                        finish();
                    }
                });
            }
            try {
                players[0].start();
            } catch (Exception e) {
                Log.e(TAG, "再生開始時に例外", e);
                finish();
            }
        }

        /** 再生を終了してリソースを解放し、onFinished を呼ぶ */
        void finish() {
            if (finished) return;
            release();
            if (onFinished != null) onFinished.run();
        }

        /** onFinished を呼ばずに解放する（onDestroy 用） */
        void cancelSilently() {
            if (finished) return;
            release();
        }

        private void release() {
            finished = true;
            if (players != null) {
                for (MediaPlayer p : players) safeRelease(p);
            }
            activeChains.remove(this);
            if (currentPreview == this) currentPreview = null;
        }
    }

    private static void safeRelease(MediaPlayer p) {
        if (p == null) return;
        try {
            p.release();
        } catch (Exception ignored) {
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

    /** @return フォーカスを取得できたら true */
    private boolean requestAudioFocus() {
        if (hasAudioFocus) return true;
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(AUDIO_ATTRIBUTES)
                        .setOnAudioFocusChangeListener(focusChangeListener)
                        .build();
            }
            result = am.requestAudioFocus(focusRequest);
        } else {
            result = am.requestAudioFocus(focusChangeListener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        }
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return hasAudioFocus;
    }

    private void abandonAudioFocus() {
        if (!hasAudioFocus) return;
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            am.abandonAudioFocusRequest(focusRequest);
        } else {
            am.abandonAudioFocus(focusChangeListener);
        }
        hasAudioFocus = false;
    }
}
