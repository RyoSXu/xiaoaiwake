package io.github.ryosxu.xiaoaiwake;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

public final class Prefs {
    private static final String PREFS_NAME = "xiaoai_wake_prefs";
    private static final String KEY_PREFS_VERSION = "prefs_version";
    private static final int CURRENT_PREFS_VERSION = 4;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_AUTO_START_BOOT = "auto_start_boot";
    private static final String KEY_EXCLUDE_RECENTS = "exclude_recents";
    private static final String KEY_THRESHOLD = "threshold";
    private static final String KEY_SCORE = "score";
    private static final String KEY_AUTO_COOLDOWN = "auto_cooldown";
    private static final String KEY_COOLDOWN_SEC = "cooldown_sec";
    private static final String KEY_KEYWORDS = "keywords";
    private static final String KEY_MAX_GAIN = "max_gain";
    private static final String KEY_AUDIO_SOURCE = "audio_source";
    private static final String KEY_ENABLE_NS = "enable_ns";
    private static final String KEY_ENABLE_AEC = "enable_aec";
    private static final String KEY_ENABLE_VAD = "enable_vad";

    private static final String KEY_REPLY_MODE = "reply_mode";
    private static final String KEY_SIMULTANEOUS_REPLY = "simultaneous_reply";
    private static final String KEY_SYSTEM_TONE_URI = "system_tone_uri";
    private static final String KEY_SYSTEM_TONE_NAME = "system_tone_name";
    private static final String KEY_REPLY_TEXT = "reply_text";
    private static final String KEY_TTS_VOICE = "tts_voice_name";
    private static final String KEY_TTS_RATE = "tts_rate";
    private static final String KEY_TTS_PITCH = "tts_pitch";
    private static final String KEY_FOLLOW_XIAOAI_VOL = "follow_xiaoai_vol";
    private static final String KEY_REPLY_VOLUME = "reply_volume";
    private static final String KEY_CUSTOM_AUDIO_NAME = "custom_audio_name";
    private static final String KEY_HISTORY = "wake_history";

    public static final float DEFAULT_THRESHOLD = 0.15f;
    public static final float DEFAULT_SCORE = 2.0f;
    public static final int DEFAULT_COOLDOWN_SEC = 6;
    public static final float DEFAULT_MAX_GAIN = 6.0f;
    public static final int DEFAULT_AUDIO_SOURCE = 0; // 0=CAMCORDER, 1=MIC, 2=VOICE_RECOGNITION
    public static final int DEFAULT_REPLY_MODE = 0;   // 0=HyperOS system tone, 1=TTS, 2=custom file, 3=mute
    public static final String DEFAULT_SYSTEM_TONE_URI = "/system/media/audio/ui/WaterDrop_preview.ogg";
    public static final String DEFAULT_SYSTEM_TONE_NAME = "水滴（澎湃默认）";
    public static final String DEFAULT_REPLY_TEXT = "我在";
    public static final float DEFAULT_TTS_RATE = 1.15f;
    public static final float DEFAULT_TTS_PITCH = 1.05f;
    public static final float DEFAULT_REPLY_VOLUME = 0.90f;
    public static final String DEFAULT_KEYWORDS = "x iǎo ài t óng x ué @小爱同学";

    private Prefs() {}

    private static SharedPreferences sp(Context ctx) {
        SharedPreferences prefs = ctx.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int ver = prefs.getInt(KEY_PREFS_VERSION, 1);
        if (ver < CURRENT_PREFS_VERSION) {
            SharedPreferences.Editor ed = prefs.edit();
            if (ver < 2) {
                float oldTh = prefs.getFloat(KEY_THRESHOLD, -1f);
                float oldSc = prefs.getFloat(KEY_SCORE, -1f);
                if (oldTh < 0f || Math.abs(oldTh - 0.25f) < 0.001f) {
                    ed.putFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD);
                }
                if (oldSc < 0f || Math.abs(oldSc - 1.5f) < 0.001f) {
                    ed.putFloat(KEY_SCORE, DEFAULT_SCORE);
                }
            }
            if (ver < 4) {
                int oldReplyMode = prefs.getInt(KEY_REPLY_MODE, 0);
                int mapped;
                if (oldReplyMode == 0) {
                    mapped = 1; // TTS
                } else if (oldReplyMode == 6) {
                    mapped = 2; // custom file
                } else if (oldReplyMode == 7 || (ver < 3 && oldReplyMode == 2)) {
                    mapped = 3; // mute
                } else {
                    mapped = 0; // HyperOS system tone
                }
                ed.putInt(KEY_REPLY_MODE, mapped);
            }
            ed.putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION);
            ed.apply();
        }
        return prefs;
    }

    public static boolean isEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        sp(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static boolean isAutoStartBoot(Context ctx) {
        return sp(ctx).getBoolean(KEY_AUTO_START_BOOT, true);
    }

    public static void setAutoStartBoot(Context ctx, boolean enabled) {
        sp(ctx).edit().putBoolean(KEY_AUTO_START_BOOT, enabled).apply();
    }

    public static boolean isExcludeFromRecents(Context ctx) {
        return sp(ctx).getBoolean(KEY_EXCLUDE_RECENTS, false);
    }

    public static void setExcludeFromRecents(Context ctx, boolean exclude) {
        sp(ctx).edit().putBoolean(KEY_EXCLUDE_RECENTS, exclude).apply();
    }

    public static float getThreshold(Context ctx) {
        return clamp(sp(ctx).getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD), 0.05f, 0.50f);
    }

    public static void setThreshold(Context ctx, float threshold) {
        sp(ctx).edit().putFloat(KEY_THRESHOLD, clamp(threshold, 0.05f, 0.50f)).apply();
    }

    public static float getScore(Context ctx) {
        return clamp(sp(ctx).getFloat(KEY_SCORE, DEFAULT_SCORE), 0.5f, 3.0f);
    }

    public static void setScore(Context ctx, float score) {
        sp(ctx).edit().putFloat(KEY_SCORE, clamp(score, 0.5f, 3.0f)).apply();
    }

    public static boolean isAutoCooldown(Context ctx) {
        return sp(ctx).getBoolean(KEY_AUTO_COOLDOWN, true);
    }

    public static void setAutoCooldown(Context ctx, boolean auto) {
        sp(ctx).edit().putBoolean(KEY_AUTO_COOLDOWN, auto).apply();
    }

    public static int getCooldownSec(Context ctx) {
        int val = sp(ctx).getInt(KEY_COOLDOWN_SEC, DEFAULT_COOLDOWN_SEC);
        return Math.max(1, Math.min(15, val));
    }

    public static void setCooldownSec(Context ctx, int sec) {
        sp(ctx).edit().putInt(KEY_COOLDOWN_SEC, Math.max(1, Math.min(15, sec))).apply();
    }

    public static float getMaxGain(Context ctx) {
        return clamp(sp(ctx).getFloat(KEY_MAX_GAIN, DEFAULT_MAX_GAIN), 1.0f, 10.0f);
    }

    public static void setMaxGain(Context ctx, float gain) {
        sp(ctx).edit().putFloat(KEY_MAX_GAIN, clamp(gain, 1.0f, 10.0f)).apply();
    }

    public static int getAudioSource(Context ctx) {
        int v = sp(ctx).getInt(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE);
        return Math.max(0, Math.min(2, v));
    }

    public static void setAudioSource(Context ctx, int sourceIdx) {
        sp(ctx).edit().putInt(KEY_AUDIO_SOURCE, Math.max(0, Math.min(2, sourceIdx))).apply();
    }

    public static boolean isEnableNs(Context ctx) {
        return sp(ctx).getBoolean(KEY_ENABLE_NS, true);
    }

    public static void setEnableNs(Context ctx, boolean en) {
        sp(ctx).edit().putBoolean(KEY_ENABLE_NS, en).apply();
    }

    public static boolean isEnableAec(Context ctx) {
        return sp(ctx).getBoolean(KEY_ENABLE_AEC, true);
    }

    public static void setEnableAec(Context ctx, boolean en) {
        sp(ctx).edit().putBoolean(KEY_ENABLE_AEC, en).apply();
    }

    public static boolean isEnableVad(Context ctx) {
        return sp(ctx).getBoolean(KEY_ENABLE_VAD, true);
    }

    public static void setEnableVad(Context ctx, boolean en) {
        sp(ctx).edit().putBoolean(KEY_ENABLE_VAD, en).apply();
    }

    public static int getReplyMode(Context ctx) {
        int v = sp(ctx).getInt(KEY_REPLY_MODE, DEFAULT_REPLY_MODE);
        return Math.max(0, Math.min(3, v));
    }

    public static void setReplyMode(Context ctx, int mode) {
        sp(ctx).edit().putInt(KEY_REPLY_MODE, Math.max(0, Math.min(3, mode))).apply();
    }

    public static boolean isSimultaneousReply(Context ctx) {
        return sp(ctx).getBoolean(KEY_SIMULTANEOUS_REPLY, true);
    }

    public static void setSimultaneousReply(Context ctx, boolean simultaneous) {
        sp(ctx).edit().putBoolean(KEY_SIMULTANEOUS_REPLY, simultaneous).apply();
    }

    public static String getSystemToneUri(Context ctx) {
        String s = sp(ctx).getString(KEY_SYSTEM_TONE_URI, DEFAULT_SYSTEM_TONE_URI);
        return (s == null || s.trim().isEmpty()) ? DEFAULT_SYSTEM_TONE_URI : s.trim();
    }

    public static void setSystemToneUri(Context ctx, String uri) {
        String val = (uri == null || uri.trim().isEmpty()) ? DEFAULT_SYSTEM_TONE_URI : uri.trim();
        sp(ctx).edit().putString(KEY_SYSTEM_TONE_URI, val).apply();
    }

    public static String getSystemToneName(Context ctx) {
        String s = sp(ctx).getString(KEY_SYSTEM_TONE_NAME, DEFAULT_SYSTEM_TONE_NAME);
        return (s == null || s.trim().isEmpty()) ? DEFAULT_SYSTEM_TONE_NAME : s.trim();
    }

    public static void setSystemToneName(Context ctx, String name) {
        String val = (name == null || name.trim().isEmpty()) ? DEFAULT_SYSTEM_TONE_NAME : name.trim();
        sp(ctx).edit().putString(KEY_SYSTEM_TONE_NAME, val).apply();
    }

    public static String getReplyText(Context ctx) {
        String s = sp(ctx).getString(KEY_REPLY_TEXT, DEFAULT_REPLY_TEXT);
        if (s == null || s.trim().isEmpty()) {
            return DEFAULT_REPLY_TEXT;
        }
        return s.trim();
    }

    public static void setReplyText(Context ctx, String text) {
        String val = (text == null || text.trim().isEmpty()) ? DEFAULT_REPLY_TEXT : text.trim();
        sp(ctx).edit().putString(KEY_REPLY_TEXT, val).apply();
    }

    public static String getTtsVoiceName(Context ctx) {
        String s = sp(ctx).getString(KEY_TTS_VOICE, "");
        return s == null ? "" : s;
    }

    public static void setTtsVoiceName(Context ctx, String voiceName) {
        sp(ctx).edit().putString(KEY_TTS_VOICE, voiceName == null ? "" : voiceName).apply();
    }

    public static float getTtsRate(Context ctx) {
        return clamp(sp(ctx).getFloat(KEY_TTS_RATE, DEFAULT_TTS_RATE), 0.7f, 1.8f);
    }

    public static void setTtsRate(Context ctx, float rate) {
        sp(ctx).edit().putFloat(KEY_TTS_RATE, clamp(rate, 0.7f, 1.8f)).apply();
    }

    public static float getTtsPitch(Context ctx) {
        return clamp(sp(ctx).getFloat(KEY_TTS_PITCH, DEFAULT_TTS_PITCH), 0.7f, 1.5f);
    }

    public static void setTtsPitch(Context ctx, float pitch) {
        sp(ctx).edit().putFloat(KEY_TTS_PITCH, clamp(pitch, 0.7f, 1.5f)).apply();
    }

    public static boolean isFollowXiaoAiVolume(Context ctx) {
        return sp(ctx).getBoolean(KEY_FOLLOW_XIAOAI_VOL, true);
    }

    public static void setFollowXiaoAiVolume(Context ctx, boolean follow) {
        sp(ctx).edit().putBoolean(KEY_FOLLOW_XIAOAI_VOL, follow).apply();
    }

    public static float getReplyVolume(Context ctx) {
        return clamp(sp(ctx).getFloat(KEY_REPLY_VOLUME, DEFAULT_REPLY_VOLUME), 0.01f, 1.0f);
    }

    public static void setReplyVolume(Context ctx, float vol) {
        sp(ctx).edit().putFloat(KEY_REPLY_VOLUME, clamp(vol, 0.01f, 1.0f)).apply();
    }

    public static String getCustomAudioName(Context ctx) {
        String s = sp(ctx).getString(KEY_CUSTOM_AUDIO_NAME, "");
        return s == null ? "" : s;
    }

    public static void setCustomAudioName(Context ctx, String name) {
        sp(ctx).edit().putString(KEY_CUSTOM_AUDIO_NAME, name == null ? "" : name).apply();
    }

    public static String getKeywords(Context ctx) {
        String s = sp(ctx).getString(KEY_KEYWORDS, DEFAULT_KEYWORDS);
        if (s == null || s.trim().isEmpty()) {
            return DEFAULT_KEYWORDS;
        }
        return s;
    }

    public static void setKeywords(Context ctx, String keywords) {
        String val = (keywords == null || keywords.trim().isEmpty()) ? DEFAULT_KEYWORDS : keywords.trim();
        sp(ctx).edit().putString(KEY_KEYWORDS, val).apply();
    }

    public static synchronized void addHistory(Context ctx, String entry) {
        List<String> list = getHistory(ctx);
        list.add(0, entry);
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(20, list.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i).replace('\n', ' '));
        }
        sp(ctx).edit().putString(KEY_HISTORY, sb.toString()).apply();
    }

    public static synchronized List<String> getHistory(Context ctx) {
        String raw = sp(ctx).getString(KEY_HISTORY, "");
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    public static synchronized void clearHistory(Context ctx) {
        sp(ctx).edit().remove(KEY_HISTORY).apply();
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
