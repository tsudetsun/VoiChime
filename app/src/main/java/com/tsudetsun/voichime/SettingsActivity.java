package com.tsudetsun.voichime;

import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsActivity extends AppCompatActivity {
    private static final String TAG = "SettingsActivity";
    /** プリセット1つに必要な音声ファイル数（intro/outro + 24時間 + 8種類の分） */
    private static final int REQUIRED_FILE_COUNT = 2 + 24 + 8;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final List<PresetRepository.Preset> presets = new ArrayList<>();

    private SharedPreferences prefs;
    private PresetRepository presetRepository;
    private Spinner spinner;
    private LinearLayout controlPanel;
    private TextView nameText;
    private SeekBar volumeBar;
    private int selectedPresetIndex = -1;

    private final ActivityResultLauncher<String[]> importLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), this::importVoiceFiles);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        presetRepository = new PresetRepository(this);

        CheckBox beepCheckbox = findViewById(R.id.checkbox_beep);
        beepCheckbox.setChecked(prefs.getBoolean("beepEnabled", true));
        beepCheckbox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit().putBoolean("beepEnabled", isChecked).apply();
            ChimeScheduler.refresh(this);
        });

        findViewById(R.id.btnAddPreset).setOnClickListener(v -> showAddPresetDialog());

        setupHelpLink();

        findViewById(R.id.btnCredits).setOnClickListener(v ->
                startActivity(new Intent(this, CreditActivity.class)));
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        spinner = findViewById(R.id.spinnerPresets);
        controlPanel = findViewById(R.id.presetControlPanel);
        nameText = findViewById(R.id.textPresetName);
        volumeBar = findViewById(R.id.seekBarVolume);

        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                selectedPresetIndex = position;
                PresetRepository.Preset preset = getSelectedPreset();
                if (preset == null) return;
                controlPanel.setVisibility(View.VISIBLE);
                nameText.setText(getString(R.string.preset_display_name, preset.displayName));
                volumeBar.setProgress(prefs.getInt("volume_" + preset.voiceId, 100));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                selectedPresetIndex = -1;
                controlPanel.setVisibility(View.GONE);
            }
        });

        findViewById(R.id.btnPlayPreview).setOnClickListener(v -> playPreview());
        findViewById(R.id.btnImportFiles).setOnClickListener(v -> {
            PresetRepository.Preset preset = getSelectedPreset();
            if (preset == null) return;
            if (PresetRepository.RANDOM_VOICE_ID.equals(preset.voiceId)) {
                Toast.makeText(this, R.string.error_builtin_import, Toast.LENGTH_SHORT).show();
                return;
            }
            importLauncher.launch(new String[]{"audio/*"});
        });
        findViewById(R.id.btnRenamePreset).setOnClickListener(v -> showRenameDialog());
        findViewById(R.id.btnDeletePreset).setOnClickListener(v -> showDeleteDialog());

        volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {}

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                PresetRepository.Preset preset = getSelectedPreset();
                if (preset == null) return;
                prefs.edit().putInt("volume_" + preset.voiceId, seekBar.getProgress()).apply();
                Toast.makeText(SettingsActivity.this, R.string.volume_saved, Toast.LENGTH_SHORT).show();
            }
        });

        reloadPresets(null);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdown();
    }

    private PresetRepository.Preset getSelectedPreset() {
        if (selectedPresetIndex < 0 || selectedPresetIndex >= presets.size()) return null;
        return presets.get(selectedPresetIndex);
    }

    /** プリセット一覧を読み直す。selectVoiceId があればそれを選択する */
    private void reloadPresets(String selectVoiceId) {
        presets.clear();
        presets.addAll(presetRepository.load());

        List<String> names = new ArrayList<>();
        for (PresetRepository.Preset p : presets) names.add(p.displayName);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);

        int index = selectVoiceId != null ? PresetRepository.indexOf(presets, selectVoiceId) : -1;
        if (index >= 0) {
            spinner.setSelection(index);
        }
        selectedPresetIndex = index >= 0 ? index : (presets.isEmpty() ? -1 : 0);
    }

    private void setupHelpLink() {
        TextView hintText = findViewById(R.id.preset_add_hint);
        String label = getString(R.string.preset_add_hint);
        SpannableString spannable = new SpannableString(label);
        spannable.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.preset_help_url))));
            }
        }, 0, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        hintText.setText(spannable);
        hintText.setMovementMethod(LinkMovementMethod.getInstance());
    }

    private void showAddPresetDialog() {
        EditText inputDisplay = new EditText(this);
        inputDisplay.setHint(R.string.add_preset_display_hint);
        EditText inputId = new EditText(this);
        inputId.setHint(R.string.add_preset_id_hint);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.addView(inputDisplay);
        layout.addView(inputId);

        new AlertDialog.Builder(this)
                .setTitle(R.string.add_preset_title)
                .setView(layout)
                .setPositiveButton(R.string.add, (dialog, which) -> {
                    String displayName = inputDisplay.getText().toString().trim();
                    String voiceId = inputId.getText().toString().trim();

                    if (displayName.isEmpty() || voiceId.isEmpty()) {
                        Toast.makeText(this, R.string.error_fill_both, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!PresetRepository.isValidVoiceId(voiceId)) {
                        Toast.makeText(this, R.string.error_invalid_id, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (PresetRepository.isBuiltin(voiceId)) {
                        Toast.makeText(this, R.string.error_builtin_id, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (PresetRepository.isDisplayNameTaken(presetRepository.load(), displayName, voiceId)) {
                        Toast.makeText(this, R.string.error_display_name_taken, Toast.LENGTH_SHORT).show();
                        return;
                    }

                    File presetFolder = presetRepository.getPresetFolder(voiceId);
                    if (presetFolder.exists()) {
                        new AlertDialog.Builder(this)
                                .setTitle(R.string.overwrite_title)
                                .setMessage(R.string.overwrite_message)
                                .setPositiveButton(R.string.overwrite, (d, w) -> savePreset(displayName, voiceId))
                                .setNegativeButton(R.string.cancel, null)
                                .show();
                    } else if (presetFolder.mkdirs()) {
                        savePreset(displayName, voiceId);
                    } else {
                        Toast.makeText(this, R.string.error_create_folder, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void savePreset(String displayName, String voiceId) {
        List<PresetRepository.Preset> list = presetRepository.load();
        PresetRepository.Preset newPreset = new PresetRepository.Preset(displayName, voiceId);
        int existingIndex = PresetRepository.indexOf(list, voiceId);
        if (existingIndex >= 0) {
            list.set(existingIndex, newPreset);
        } else {
            list.add(newPreset);
        }

        if (presetRepository.save(list)) {
            Toast.makeText(this, R.string.preset_saved, Toast.LENGTH_SHORT).show();
            reloadPresets(voiceId);
        } else {
            Toast.makeText(this, R.string.error_save_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void showRenameDialog() {
        PresetRepository.Preset preset = getSelectedPreset();
        if (preset == null) return;

        EditText input = new EditText(this);
        input.setText(preset.displayName);
        new AlertDialog.Builder(this)
                .setTitle(R.string.rename_title)
                .setView(input)
                .setPositiveButton(R.string.change, (dialog, which) -> {
                    String newName = input.getText().toString().trim();
                    if (newName.isEmpty()) return;
                    List<PresetRepository.Preset> list = presetRepository.load();
                    if (PresetRepository.isDisplayNameTaken(list, newName, preset.voiceId)) {
                        Toast.makeText(this, R.string.error_display_name_taken, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int index = PresetRepository.indexOf(list, preset.voiceId);
                    if (index < 0) return;
                    list.set(index, new PresetRepository.Preset(newName, preset.voiceId));
                    if (presetRepository.save(list)) {
                        reloadPresets(preset.voiceId);
                    } else {
                        Toast.makeText(this, R.string.error_save_failed, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showDeleteDialog() {
        PresetRepository.Preset preset = getSelectedPreset();
        if (preset == null) return;
        if (PresetRepository.isBuiltin(preset.voiceId)) {
            Toast.makeText(this, R.string.error_builtin_delete, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_title)
                .setMessage(getString(R.string.delete_message, preset.displayName))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    List<PresetRepository.Preset> list = presetRepository.load();
                    int index = PresetRepository.indexOf(list, preset.voiceId);
                    if (index >= 0) list.remove(index);
                    if (!presetRepository.save(list)) {
                        Toast.makeText(this, R.string.error_save_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    PresetRepository.deleteRecursive(presetRepository.getPresetFolder(preset.voiceId));

                    // 選択中の音声を削除した場合は標準に戻す
                    SharedPreferences.Editor editor = prefs.edit();
                    if (preset.voiceId.equals(prefs.getString("voiceType", PresetRepository.DEFAULT_VOICE_ID))) {
                        editor.putString("voiceType", PresetRepository.DEFAULT_VOICE_ID);
                    }
                    editor.remove("volume_" + preset.voiceId).apply();

                    reloadPresets(null);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void playPreview() {
        PresetRepository.Preset preset = getSelectedPreset();
        if (preset == null) return;

        Intent intent = new Intent(this, TimeSignalService.class);
        intent.putExtra("selectedVoice", preset.voiceId);
        intent.putExtra("isPreview", true);
        intent.putExtra("volume", volumeBar.getProgress() / 100f);
        startService(intent);
    }

    /**
     * 選択した音声ファイルを、選択中プリセットのフォルダへ命名規則に合わせてコピーする。
     * 例: 「hogehoge_hour7.wav」→「(識別子)_hour7.wav」
     */
    private void importVoiceFiles(List<Uri> uris) {
        PresetRepository.Preset preset = getSelectedPreset();
        if (preset == null || uris == null || uris.isEmpty()) return;

        File folder = presetRepository.getPresetFolder(preset.voiceId);
        ContentResolver resolver = getContentResolver();
        ioExecutor.execute(() -> {
            int imported = 0;
            int skipped = 0;
            boolean failed = false;
            if (!folder.exists() && !folder.mkdirs()) {
                failed = true;
            } else {
                for (Uri uri : uris) {
                    String target = PresetRepository.toPresetFileName(queryDisplayName(resolver, uri), preset.voiceId);
                    if (target == null) {
                        skipped++;
                        continue;
                    }
                    try (InputStream in = resolver.openInputStream(uri);
                         OutputStream out = new FileOutputStream(new File(folder, target))) {
                        if (in == null) throw new java.io.IOException("openInputStream returned null");
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                        imported++;
                    } catch (Exception e) {
                        Log.e(TAG, "取り込みに失敗: " + uri, e);
                        failed = true;
                    }
                }
            }
            String[] files = folder.list();
            int missing = Math.max(0, REQUIRED_FILE_COUNT - (files == null ? 0 : countVoiceFiles(files, preset.voiceId)));

            final int importedCount = imported;
            final int skippedCount = skipped;
            final boolean anyFailed = failed;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                StringBuilder message = new StringBuilder(
                        getString(R.string.import_result, importedCount, skippedCount));
                if (anyFailed) message.append('\n').append(getString(R.string.import_failed));
                if (missing > 0) message.append('\n').append(getString(R.string.import_missing, missing));
                new AlertDialog.Builder(this)
                        .setTitle(R.string.import_voice_files)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        });
    }

    private static int countVoiceFiles(String[] names, String voiceId) {
        int count = 0;
        for (String name : names) {
            String normalized = PresetRepository.toPresetFileName(name, voiceId);
            if (normalized != null && normalized.equals(name)) count++;
        }
        return count;
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (Exception e) {
            Log.w(TAG, "ファイル名を取得できません: " + uri, e);
        }
        return uri.getLastPathSegment();
    }
}
