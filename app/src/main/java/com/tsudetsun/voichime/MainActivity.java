package com.tsudetsun.voichime;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private static final long CLOCK_UPDATE_INTERVAL_MS = 100L;

    private final Handler timeHandler = new Handler(Looper.getMainLooper());
    private final List<PresetRepository.Preset> presets = new ArrayList<>();

    private SharedPreferences prefs;
    private PresetRepository presetRepository;
    private Spinner voiceSelector;
    private SwitchCompat signalSwitch;
    private TextView timeText;
    private int originalTextColor;
    private long lastFlashTime = 0;

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    // 許可されたら「時報作動中」通知を表示する
                    ChimeScheduler.refresh(this);
                } else {
                    Toast.makeText(this, R.string.notification_permission_denied, Toast.LENGTH_LONG).show();
                }
            });

    private final Runnable updateTime = new Runnable() {
        @Override
        public void run() {
            Calendar calendar = Calendar.getInstance();
            int hour = calendar.get(Calendar.HOUR_OF_DAY);
            int minute = calendar.get(Calendar.MINUTE);
            int second = calendar.get(Calendar.SECOND);

            timeText.setText(String.format(Locale.ROOT, "%02d:%02d:%02d", hour, minute, second));

            if (prefs.getBoolean("signalEnabled", true)) {
                int intervalMinutes = prefs.getInt("intervalMinutes", 30);
                // 時報の3秒前から1秒ごとに点滅、時報の瞬間は長めに赤くする
                if ((minute + 1) % intervalMinutes == 0 && second >= 57) {
                    flashTimeColor(500, Color.RED);
                }
                if (minute % intervalMinutes == 0 && second == 0) {
                    flashTimeColor(1000, Color.RED);
                }
            }

            timeHandler.postDelayed(this, CLOCK_UPDATE_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        presetRepository = new PresetRepository(this);
        presetRepository.ensureInitialized();

        requestNotificationPermissionIfNeeded();

        timeText = findViewById(R.id.timeText);
        originalTextColor = timeText.getCurrentTextColor();

        setupVoiceSelector();
        setupSignalSwitch();
        setupIntervalSelector();

        Button btnSettings = findViewById(R.id.btnSettings);
        btnSettings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));

        // 起動時にアラームと通知を現在の設定に合わせる
        ChimeScheduler.refresh(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 設定画面や通知の停止ボタンでの変更を反映
        signalSwitch.setChecked(prefs.getBoolean("signalEnabled", true));
        loadPresetsIntoSpinner();

        // 時計の更新は画面表示中のみ
        timeHandler.removeCallbacks(updateTime);
        timeHandler.post(updateTime);
    }

    @Override
    protected void onPause() {
        super.onPause();
        timeHandler.removeCallbacks(updateTime);
    }

    private void setupVoiceSelector() {
        voiceSelector = findViewById(R.id.voiceSelector);
        voiceSelector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < presets.size()) {
                    prefs.edit().putString("voiceType", presets.get(position).voiceId).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    private void setupSignalSwitch() {
        signalSwitch = findViewById(R.id.signalSwitch);
        signalSwitch.setChecked(prefs.getBoolean("signalEnabled", true));
        signalSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked == prefs.getBoolean("signalEnabled", true)) return;
            prefs.edit().putBoolean("signalEnabled", isChecked).apply();
            ChimeScheduler.refresh(this);
            if (!isChecked) {
                // 再生中の時報があれば止める
                stopService(new Intent(this, TimeSignalService.class));
            }
        });
    }

    private void setupIntervalSelector() {
        Spinner intervalSelector = findViewById(R.id.intervalSelector);
        int[] intervalValues = getResources().getIntArray(R.array.interval_values);

        ArrayAdapter<CharSequence> intervalAdapter = ArrayAdapter.createFromResource(this,
                R.array.interval_options, android.R.layout.simple_spinner_item);
        intervalAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        intervalSelector.setAdapter(intervalAdapter);

        int currentInterval = prefs.getInt("intervalMinutes", 30);
        for (int i = 0; i < intervalValues.length; i++) {
            if (intervalValues[i] == currentInterval) {
                intervalSelector.setSelection(i);
                break;
            }
        }

        intervalSelector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= intervalValues.length) return;
                int interval = intervalValues[position];
                if (interval == prefs.getInt("intervalMinutes", 30)) return;
                prefs.edit().putInt("intervalMinutes", interval).apply();
                ChimeScheduler.refresh(MainActivity.this);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    /**
     * presets.json を読み込み、スピナーを作り直して現在の選択を復元する。
     * 選択中の音声が存在しない（削除された）場合は先頭のプリセットに戻して保存する。
     */
    private void loadPresetsIntoSpinner() {
        presets.clear();
        presets.addAll(presetRepository.load());

        List<String> names = new ArrayList<>();
        for (PresetRepository.Preset p : presets) names.add(p.displayName);

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        voiceSelector.setAdapter(adapter);

        if (presets.isEmpty()) return;

        String currentVoiceId = prefs.getString("voiceType", PresetRepository.DEFAULT_VOICE_ID);
        int position = PresetRepository.indexOf(presets, currentVoiceId);
        if (position < 0) {
            position = 0;
            prefs.edit().putString("voiceType", presets.get(0).voiceId).apply();
        }
        voiceSelector.setSelection(position);
    }

    private void flashTimeColor(int duration, int color) {
        long currentTime = System.currentTimeMillis();
        // 同じ秒の中で重複実行しない
        if (currentTime - lastFlashTime < 990) {
            return;
        }
        lastFlashTime = currentTime;

        timeText.setTextColor(color);
        timeHandler.postDelayed(() -> timeText.setTextColor(originalTextColor), duration);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        timeHandler.removeCallbacksAndMessages(null);
    }
}
