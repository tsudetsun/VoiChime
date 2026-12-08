package com.tsudetsun.voichime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class PresetRepositoryTest {

    @Test
    public void toPresetFileName_renamesToVoiceId() {
        assertEquals("myvoice_hour7.wav", PresetRepository.toPresetFileName("foo_hour7.wav", "myvoice"));
        assertEquals("myvoice_hour23.wav", PresetRepository.toPresetFileName("a_b_hour23.WAV", "myvoice"));
        assertEquals("myvoice_minute45.wav", PresetRepository.toPresetFileName("x_minute45.wav", "myvoice"));
        assertEquals("myvoice_intro.wav", PresetRepository.toPresetFileName("x_intro.wav", "myvoice"));
        assertEquals("myvoice_outro.wav", PresetRepository.toPresetFileName("x_OUTRO.wav", "myvoice"));
    }

    @Test
    public void toPresetFileName_rejectsInvalidNames() {
        assertNull(PresetRepository.toPresetFileName("x_hour24.wav", "v"));
        assertNull(PresetRepository.toPresetFileName("x_minute5.wav", "v"));
        assertNull(PresetRepository.toPresetFileName("x_hour7.mp3", "v"));
        assertNull(PresetRepository.toPresetFileName("hour7.wav", "v"));
        assertNull(PresetRepository.toPresetFileName(null, "v"));
    }

    @Test
    public void isValidVoiceId() {
        assertTrue(PresetRepository.isValidVoiceId("my_voice1"));
        assertFalse(PresetRepository.isValidVoiceId("my-voice"));
        assertFalse(PresetRepository.isValidVoiceId("わたし"));
        assertFalse(PresetRepository.isValidVoiceId(""));
        assertFalse(PresetRepository.isValidVoiceId(null));
    }

    @Test
    public void isDisplayNameTaken_ignoresSelf() {
        List<PresetRepository.Preset> presets = Arrays.asList(
                new PresetRepository.Preset("A", "a"),
                new PresetRepository.Preset("B", "b"));
        assertTrue(PresetRepository.isDisplayNameTaken(presets, "A", "b"));
        assertFalse(PresetRepository.isDisplayNameTaken(presets, "A", "a"));
        assertFalse(PresetRepository.isDisplayNameTaken(presets, "C", "c"));
    }

    @Test
    public void indexOf() {
        List<PresetRepository.Preset> presets = Arrays.asList(
                new PresetRepository.Preset("A", "a"),
                new PresetRepository.Preset("B", "b"));
        assertEquals(1, PresetRepository.indexOf(presets, "b"));
        assertEquals(-1, PresetRepository.indexOf(presets, "z"));
    }

    @Test
    public void builtinIds() {
        assertTrue(PresetRepository.isBuiltin("tsukuyomichan"));
        assertTrue(PresetRepository.isBuiltin("random"));
        assertFalse(PresetRepository.isBuiltin("myvoice"));
    }
}
