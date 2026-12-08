package com.tsudetsun.voichime;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 音声プリセット（voice_presets/presets.json と各プリセットのフォルダ）の読み書きをまとめたクラス。
 */
public final class PresetRepository {
    private static final String TAG = "PresetRepository";

    public static final String DEFAULT_VOICE_ID = "tsukuyomichan";
    public static final String RANDOM_VOICE_ID = "random";
    /** アプリ同梱の標準プリセット（削除不可） */
    public static final List<String> BUILTIN_VOICE_IDS = Collections.unmodifiableList(
            Arrays.asList("tsukuyomichan", "zundamon", "shikokumetan", RANDOM_VOICE_ID));

    /** 識別子として使える文字 */
    private static final Pattern VOICE_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_]+$");
    /** 取り込む音声ファイル名の末尾（例: xxx_hour7.wav → _hour7） */
    private static final Pattern VOICE_FILE_SUFFIX = Pattern.compile(
            "(_intro|_outro|_hour(?:[0-9]|1[0-9]|2[0-3])|_minute(?:0|10|15|20|30|40|45|50))\\.wav$",
            Pattern.CASE_INSENSITIVE);

    /** プリセット1件 */
    public static final class Preset {
        public final String displayName;
        public final String voiceId;

        public Preset(String displayName, String voiceId) {
            this.displayName = displayName;
            this.voiceId = voiceId;
        }
    }

    private final Context context;

    public PresetRepository(Context context) {
        this.context = context.getApplicationContext();
    }

    /** プリセットのルートフォルダ（外部ストレージが使えない場合は内部ストレージ） */
    public File getPresetRoot() {
        File dir = context.getExternalFilesDir("voice_presets");
        if (dir == null) {
            dir = new File(context.getFilesDir(), "voice_presets");
        }
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "プリセットフォルダを作成できません: " + dir);
        }
        return dir;
    }

    public File getPresetFolder(String voiceId) {
        return new File(getPresetRoot(), voiceId);
    }

    private File getPresetJson() {
        return new File(getPresetRoot(), "presets.json");
    }

    /**
     * presets.json が無ければ同梱のものをコピーし、
     * 既存の presets.json に無い標準プリセットがあれば追記する（アプリ更新で追加された標準プリセット対応）。
     */
    public void ensureInitialized() {
        List<Preset> bundled = readBundled();
        File json = getPresetJson();
        if (!json.exists()) {
            save(bundled);
            return;
        }
        List<Preset> current = load();
        boolean changed = false;
        for (Preset b : bundled) {
            if (indexOf(current, b.voiceId) < 0) {
                // 「ランダム」は末尾に置きたいので、ランダムの手前に挿入する
                int randomIndex = indexOf(current, RANDOM_VOICE_ID);
                if (randomIndex >= 0 && !RANDOM_VOICE_ID.equals(b.voiceId)) {
                    current.add(randomIndex, b);
                } else {
                    current.add(b);
                }
                changed = true;
            }
        }
        if (changed) {
            save(current);
        }
    }

    public List<Preset> load() {
        File json = getPresetJson();
        if (!json.exists()) {
            return readBundled();
        }
        try {
            return parse(new String(readAll(new java.io.FileInputStream(json)), StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.e(TAG, "presets.json の読み込みに失敗", e);
            return readBundled();
        }
    }

    public boolean save(List<Preset> presets) {
        JSONArray array = new JSONArray();
        try {
            for (Preset p : presets) {
                JSONObject obj = new JSONObject();
                obj.put("displayName", p.displayName);
                obj.put("voiceId", p.voiceId);
                array.put(obj);
            }
        } catch (JSONException e) {
            Log.e(TAG, "JSON の生成に失敗", e);
            return false;
        }
        try (OutputStream out = new FileOutputStream(getPresetJson())) {
            out.write(array.toString(2).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            Log.e(TAG, "presets.json の保存に失敗", e);
            return false;
        }
    }

    /** 「ランダム」以外の音声IDの一覧 */
    public List<String> getPlayableVoiceIds() {
        List<String> ids = new ArrayList<>();
        for (Preset p : load()) {
            if (!RANDOM_VOICE_ID.equals(p.voiceId)) ids.add(p.voiceId);
        }
        if (ids.isEmpty()) {
            for (String id : BUILTIN_VOICE_IDS) {
                if (!RANDOM_VOICE_ID.equals(id)) ids.add(id);
            }
        }
        return ids;
    }

    public static int indexOf(List<Preset> presets, String voiceId) {
        for (int i = 0; i < presets.size(); i++) {
            if (presets.get(i).voiceId.equals(voiceId)) return i;
        }
        return -1;
    }

    /** 表示名が他のプリセット（exceptVoiceId 以外）と重複しているか */
    public static boolean isDisplayNameTaken(List<Preset> presets, String displayName, String exceptVoiceId) {
        for (Preset p : presets) {
            if (p.displayName.equals(displayName) && !p.voiceId.equals(exceptVoiceId)) return true;
        }
        return false;
    }

    public static boolean isValidVoiceId(String voiceId) {
        return voiceId != null && VOICE_ID_PATTERN.matcher(voiceId).matches();
    }

    public static boolean isBuiltin(String voiceId) {
        return BUILTIN_VOICE_IDS.contains(voiceId);
    }

    /**
     * 取り込むファイル名を、指定した識別子の命名規則に合わせたファイル名に変換する。
     * 例: ("foo_hour7.wav", "myvoice") → "myvoice_hour7.wav"。規則に合わないファイル名なら null。
     */
    public static String toPresetFileName(String sourceName, String voiceId) {
        if (sourceName == null) return null;
        Matcher m = VOICE_FILE_SUFFIX.matcher(sourceName);
        if (!m.find()) return null;
        return voiceId + m.group(1).toLowerCase(java.util.Locale.ROOT) + ".wav";
    }

    public static void deleteRecursive(File fileOrDirectory) {
        File[] children = fileOrDirectory.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursive(child);
        }
        if (!fileOrDirectory.delete() && fileOrDirectory.exists()) {
            Log.w(TAG, "削除できませんでした: " + fileOrDirectory);
        }
    }

    private List<Preset> readBundled() {
        try (InputStream in = context.getResources().openRawResource(R.raw.presets)) {
            return parse(new String(readAll(in), StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.e(TAG, "同梱の presets.json の読み込みに失敗", e);
            List<Preset> fallback = new ArrayList<>();
            fallback.add(new Preset("COEIROINK: つくよみちゃん", DEFAULT_VOICE_ID));
            return fallback;
        }
    }

    static List<Preset> parse(String json) throws JSONException {
        JSONArray array = new JSONArray(json);
        List<Preset> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.getJSONObject(i);
            list.add(new Preset(obj.getString("displayName"), obj.getString("voiceId")));
        }
        return list;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream input = in) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = input.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }
}
