package com.tsudetsun.voichime;

import android.content.Context;

import java.util.List;
import java.util.Random;

/** 「ランダム」選択時に、前回と異なる音声をプリセットから選ぶ */
public class RandomVoicePreset {
    private final PresetRepository repository;
    private final Random random = new Random();
    private String lastUsedVoice;

    public RandomVoicePreset(Context context) {
        this.repository = new PresetRepository(context);
    }

    public String getRandomVoiceId() {
        // プリセットが変更されている可能性があるので毎回読み直す（時報1回につき1回だけ）
        List<String> ids = repository.getPlayableVoiceIds();
        if (ids.size() == 1) {
            lastUsedVoice = ids.get(0);
            return lastUsedVoice;
        }

        String newVoice;
        do {
            newVoice = ids.get(random.nextInt(ids.size()));
        } while (newVoice.equals(lastUsedVoice));

        lastUsedVoice = newVoice;
        return newVoice;
    }
}
