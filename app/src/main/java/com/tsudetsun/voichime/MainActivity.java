package com.tsudetsun.voichime;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import androidx.appcompat.app.AppCompatActivity;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Calendar;
import android.widget.TextView;
import android.os.Handler;
import android.widget.Switch;
import android.Manifest;
import android.content.pm.PackageManager;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;

public class MainActivity extends AppCompatActivity {

    private static final int REQUEST_CODE_SETTINGS = 1001;
    private Spinner voiceSelector;
    private Switch signalSwitch;
    private static final int REQUEST_NOTIFICATION_PERMISSION = 1002;
    private Handler timeHandler;
    private int originalTextColor;
    private Runnable updateTime;
    private long lastFlashTime = 0;
    private final Map<String, String> voiceMap = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        requestNotificationPermissionIfNeeded();

        voiceSelector = findViewById(R.id.voiceSelector);

        File dir = new File(getExternalFilesDir(null), "voice_presets");
        if (!dir.exists()) {
            dir.mkdirs(); // フォルダを作成
        }

        File target = new File(getExternalFilesDir(null), "voice_presets/presets.json");
        if (!target.exists()) {
            InputStream input = getResources().openRawResource(R.raw.presets);
            FileOutputStream output = null;
            try {
                output = new FileOutputStream(target);
            } catch (FileNotFoundException e) {
                throw new RuntimeException(e);
            }

            byte[] buffer = new byte[1024];
            int length;
            while (true) {
                try {
                    if (!((length = input.read(buffer)) > 0)) break;
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                try {
                    output.write(buffer, 0, length);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }

            try {
                input.close();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            try {
                output.close();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        // 外部ストレージのプリセットフォルダを取得
        File presetRoot = new File(getExternalFilesDir("voice_presets").getAbsolutePath());
        if (!presetRoot.exists()) {
            presetRoot.mkdirs(); // 初回起動時にフォルダ作成
        }

        SharedPreferences prefs = getSharedPreferences("settings", MODE_PRIVATE);

        loadPresetsIntoSpinner();

        // 選択されたら識別子を保存
        voiceSelector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, android.view.View view, int position, long id) {
                String displayName = parent.getItemAtPosition(position).toString();
                String voiceId = voiceMap.get(displayName);
                if (voiceId != null) {
                    prefs.edit().putString("voiceType", voiceId).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });


        TextView timeText = findViewById(R.id.timeText);
        timeHandler = new Handler();

        // 元の色を保存
        originalTextColor = timeText.getCurrentTextColor();

        updateTime = new Runnable() {
            @Override
            public void run() {
                Calendar calendar = Calendar.getInstance();
                int hour = calendar.get(Calendar.HOUR_OF_DAY);
                int minute = calendar.get(Calendar.MINUTE);
                int second = calendar.get(Calendar.SECOND);

                String timeString = String.format("%02d:%02d:%02d", hour, minute, second);
                timeText.setText(timeString);

                // 時報のタイミングをチェック
                SharedPreferences prefs = getSharedPreferences("settings", MODE_PRIVATE);
                boolean isSignalEnabled = prefs.getBoolean("signalEnabled", true);
                int intervalMinutes = prefs.getInt("intervalMinutes", 30);

                if (isSignalEnabled) {
                    // 時報が鳴るタイミング（intervalMinutesごと）をチェック

                    if ((minute + 1) % intervalMinutes == 0) {
                        // 0秒に時報が鳴る場合の色変更
                        if (second == 57) { // 3秒前
                            flashTimeColor(500, Color.RED);
                        } else if (second == 58) { // 2秒前
                            flashTimeColor(500, Color.RED);
                        } else if (second == 59) { // 1秒前
                            flashTimeColor(500, Color.RED);
                        }
                    }
                    if (minute % intervalMinutes == 0 && second == 0) {
                        flashTimeColor(1000, Color.RED);
                    }
                }

                timeHandler.postDelayed(this, 100); // 100ms（0.1秒）ごとに更新
            }
        };

        signalSwitch = findViewById(R.id.signalSwitch);
        boolean isSignalEnabled = prefs.getBoolean("signalEnabled", true);
        signalSwitch.setChecked(isSignalEnabled);

        signalSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit().putBoolean("signalEnabled", isChecked).apply();
            ChimeScheduler.refresh(this);
            if (!isChecked) {
                // 再生中の時報があれば止める
                stopService(new Intent(this, TimeSignalService.class));
            }
        });

        // 起動時にアラームと通知を現在の設定に合わせる
        ChimeScheduler.refresh(this);

        Spinner intervalSelector = findViewById(R.id.intervalSelector);
        int currentInterval = prefs.getInt("intervalMinutes", 30); // デフォルト30分

        Map<String, Integer> intervalMap = new HashMap<>();
        intervalMap.put("10分", 10);
        intervalMap.put("15分", 15);
        intervalMap.put("30分", 30);
        intervalMap.put("1時間", 60);

        ArrayAdapter<CharSequence> intervalAdapter = ArrayAdapter.createFromResource(this,
                R.array.interval_options, android.R.layout.simple_spinner_item);
        intervalAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        intervalSelector.setAdapter(intervalAdapter);

        // 現在の選択を反映
        for (Map.Entry<String, Integer> entry : intervalMap.entrySet()) {
            if (entry.getValue() == currentInterval) {
                int pos = intervalAdapter.getPosition(entry.getKey());
                intervalSelector.setSelection(pos);
                break;
            }
        }

        intervalSelector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                String label = parent.getItemAtPosition(position).toString();
                Integer interval = intervalMap.get(label);
                if (interval == null || interval == prefs.getInt("intervalMinutes", 30)) return;
                prefs.edit().putInt("intervalMinutes", interval).apply();
                ChimeScheduler.refresh(MainActivity.this);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        Button btnSettings = findViewById(R.id.btnSettings);
        btnSettings.setOnClickListener(v -> {
            Intent intent = new Intent(MainActivity.this, SettingsActivity.class);
            startActivityForResult(intent, REQUEST_CODE_SETTINGS);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 時計の更新は画面表示中のみ
        timeHandler.removeCallbacks(updateTime);
        timeHandler.post(updateTime);

        SharedPreferences prefs = getSharedPreferences("settings", MODE_PRIVATE);
        boolean isSignalEnabled = prefs.getBoolean("signalEnabled", true);

        signalSwitch.setChecked(isSignalEnabled);
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQUEST_NOTIFICATION_PERMISSION);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATION_PERMISSION) {
            // 許可された場合は「時報作動中」通知を表示する
            ChimeScheduler.refresh(this);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_SETTINGS && resultCode == RESULT_OK) {
            if (data != null && data.getBooleanExtra("presetChanged", false)) {
                reloadPresets();
            }
        }
    }

    private void reloadPresets() {
        loadPresetsIntoSpinner();
    }

    /**
     * presets.json を読み込み、スピナーと voiceMap を作り直して現在の選択を復元する。
     * 選択中の音声が存在しない（削除された）場合は先頭のプリセットに戻して保存する。
     */
    private void loadPresetsIntoSpinner() {
        List<String> presetNames = new ArrayList<>();
        voiceMap.clear();

        File presetJson = new File(getExternalFilesDir(null), "voice_presets/presets.json");
        if (presetJson.exists()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(presetJson))) {
                StringBuilder builder = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    builder.append(line);
                }

                JSONArray array = new JSONArray(builder.toString());
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.getJSONObject(i);
                    String displayName = obj.getString("displayName");
                    presetNames.add(displayName);
                    voiceMap.put(displayName, obj.getString("voiceId"));
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, presetNames);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        voiceSelector.setAdapter(adapter);

        if (presetNames.isEmpty()) return;

        SharedPreferences prefs = getSharedPreferences("settings", MODE_PRIVATE);
        String currentVoiceId = prefs.getString("voiceType", "tsukuyomichan");

        int position = -1;
        for (int i = 0; i < presetNames.size(); i++) {
            if (currentVoiceId.equals(voiceMap.get(presetNames.get(i)))) {
                position = i;
                break;
            }
        }
        if (position < 0) {
            position = 0;
            prefs.edit().putString("voiceType", voiceMap.get(presetNames.get(0))).apply();
        }
        voiceSelector.setSelection(position);
    }

    // 色を変更するメソッド
    private void flashTimeColor(int duration, int color) {
        TextView timeText = findViewById(R.id.timeText);

        long currentTime = System.currentTimeMillis();
        // 0.9秒以内の重複実行を防ぐ
        if (currentTime - lastFlashTime < 990) {
            return;
        }
        lastFlashTime = currentTime;

        // 指定色に変更
        timeText.setTextColor(color);

        // 指定時間後に元の色に戻す
        timeHandler.postDelayed(() -> {
            timeText.setTextColor(originalTextColor);
        }, duration);
    }

    @Override
    protected void onPause() {
        super.onPause();
        timeHandler.removeCallbacks(updateTime);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // ハンドラーのコールバックをクリア
        if (timeHandler != null && updateTime != null) {
            timeHandler.removeCallbacks(updateTime);
        }
    }
}
