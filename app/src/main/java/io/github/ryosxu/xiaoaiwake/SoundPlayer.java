package io.github.ryosxu.xiaoaiwake;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.SoundPool;
import android.net.Uri;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class SoundPlayer {
    private static final String TAG = WakeService.TAG;
    private static final int MAX_PHRASES = 5;
    private static final int MAX_CUSTOM_BYTES = 5 * 1024 * 1024;
    private static final long MAX_SOUNDPOOL_BYTES = 250L * 1024L;
    private static final long SPEECH_OVERLAP_LEAD_MS = 220L;

    private static final String[][] CURATED_SYSTEM_TONES = new String[][] {
        { "/system/media/audio/ui/WaterDrop_preview.ogg", "水滴（澎湃默认）" },
        { "/system/media/audio/ui/WaterDropNotificationDay1.ogg", "水滴 · 日间" },
        { "/system/media/audio/ui/WaterDropNotificationNight1.ogg", "水滴 · 夜间" },
        { "/system/media/audio/ui/StoneSkimming_preview.ogg", "打水漂" },
        { "/system/media/audio/notifications/Crystal.ogg", "水晶 (Crystal)" },
        { "/system/media/audio/notifications/Bubble.ogg", "气泡 (Bubble)" },
        { "/system/media/audio/notifications/WindChime.ogg", "风铃 (WindChime)" },
        { "/system/media/audio/notifications/NotificationXylophone.ogg", "木琴 (Xylophone)" },
        { "/system/media/audio/notifications/Harp.ogg", "竖琴 (Harp)" },
        { "/system/media/audio/notifications/Flute.ogg", "长笛 (Flute)" },
        { "/system/media/audio/notifications/Fresh.ogg", "清新 (Fresh)" },
        { "/system/media/audio/notifications/Moment.ogg", "瞬间 (Moment)" },
        { "/system/media/audio/notifications/Chirp.ogg", "清鸣 (Chirp)" },
        { "/system/media/audio/notifications/Spring.ogg", "弹簧 (Spring)" },
        { "/system/media/audio/ui/charge_wireless.ogg", "无线充电音" },
        { "/system/media/audio/ui/relieve.ogg", "微风舒缓" },
        { "/system/media/audio/ui/Bird_Notification_1.ogg", "林间鸟鸣" }
    };

    public static final class VoiceOption {
        public final String name;
        public final String label;

        public VoiceOption(String name, String label) {
            this.name = name;
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public static final class SystemToneOption {
        public final String uriOrPath;
        public final String label;

        public SystemToneOption(String uriOrPath, String label) {
            this.uriOrPath = uriOrPath;
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public interface VoicesListener {
        void onVoicesLoaded();
    }

    private static final class PreloadedSound {
        final int soundId;
        final long durationMs;
        final long fileMod;
        final long fileLen;
        volatile boolean loaded;

        PreloadedSound(int soundId, long durationMs, long fileMod, long fileLen) {
            this.soundId = soundId;
            this.durationMs = durationMs;
            this.fileMod = fileMod;
            this.fileLen = fileLen;
        }
    }

    private final Context appCtx;
    private final Random random = new Random();
    private final Object ttsLock = new Object();
    private final Object soundLock = new Object();
    private final Map<String, PreloadedSound> preloadedMap = new HashMap<>();
    private final Map<Integer, PreloadedSound> soundIdIndex = new HashMap<>();

    private SoundPool soundPool = null;
    private TextToSpeech tts = null;
    private volatile boolean ttsReady = false;
    private volatile List<VoiceOption> chineseVoices = Collections.singletonList(new VoiceOption("", "系统默认音色"));
    private final List<String> pendingPhrases = new ArrayList<>();
    private String pendingSig = "";
    private int synthIndex = 0;

    public SoundPlayer(Context context) {
        this.appCtx = context.getApplicationContext();
    }

    public List<VoiceOption> getAvailableChineseVoices() {
        return chineseVoices;
    }

    public static List<SystemToneOption> getBuiltInSystemTones(Context ctx) {
        List<SystemToneOption> list = new ArrayList<>();
        String savedUri = Prefs.getSystemToneUri(ctx);
        boolean savedInCurated = false;

        for (String[] pair : CURATED_SYSTEM_TONES) {
            File f = new File(pair[0]);
            if (f.exists() && f.canRead()) {
                list.add(new SystemToneOption(pair[0], pair[1]));
                if (pair[0].equals(savedUri)) {
                    savedInCurated = true;
                }
            }
        }

        if (list.isEmpty()) {
            // Fallback: query Android RingtoneManager notification cursor
            try {
                RingtoneManager rm = new RingtoneManager(ctx);
                rm.setType(RingtoneManager.TYPE_NOTIFICATION);
                Cursor cursor = rm.getCursor();
                if (cursor != null) {
                    while (cursor.moveToNext() && list.size() < 25) {
                        Uri u = rm.getRingtoneUri(cursor.getPosition());
                        String title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX);
                        if (u != null && title != null) {
                            String us = u.toString();
                            list.add(new SystemToneOption(us, title));
                            if (us.equals(savedUri)) {
                                savedInCurated = true;
                            }
                        }
                    }
                    cursor.close();
                }
            } catch (Throwable t) {
                Log.w(TAG, "RingtoneManager cursor fallback failed: " + t.getMessage());
            }
        }

        if (!savedInCurated && savedUri != null && !savedUri.isEmpty()) {
            if (savedUri.startsWith("content://") || new File(savedUri).canRead()) {
                list.add(0, new SystemToneOption(savedUri, "系统铃声：" + Prefs.getSystemToneName(ctx)));
            }
        }

        if (list.isEmpty()) {
            Uri def = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            if (def != null) {
                list.add(new SystemToneOption(def.toString(), "系统默认通知音"));
            }
        }
        return list;
    }

    public void init(VoicesListener listener) {
        List<SystemToneOption> tones = getBuiltInSystemTones(appCtx);
        Log.i(TAG, "System tones available: " + tones.size());
        preloadActiveSounds();

        if (tts != null) return;
        tts = new TextToSpeech(appCtx, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int langRes = tts.setLanguage(Locale.CHINA);
                if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                }
                loadAvailableVoices();
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {}

                    @Override
                    public void onDone(String utteranceId) {
                        handleUtteranceDone(utteranceId);
                    }

                    @Override
                    public void onError(String utteranceId) {
                        Log.w(TAG, "TTS synthesize error: " + utteranceId);
                        synthesizeNextLocked();
                    }
                });
                ttsReady = true;
                syncTtsCache(false);
                if (listener != null) {
                    listener.onVoicesLoaded();
                }
            } else {
                Log.w(TAG, "TextToSpeech init failed, status=" + status);
            }
        });
    }

    public void shutdown() {
        synchronized (soundLock) {
            preloadedMap.clear();
            soundIdIndex.clear();
            if (soundPool != null) {
                try {
                    soundPool.release();
                } catch (Throwable ignored) {}
                soundPool = null;
            }
        }
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignored) {}
            tts = null;
            ttsReady = false;
        }
    }

    private void loadAvailableVoices() {
        List<VoiceOption> list = new ArrayList<>();
        list.add(new VoiceOption("", "系统默认音色 (" + tts.getDefaultEngine() + ")"));
        try {
            Set<Voice> voices = tts.getVoices();
            if (voices != null) {
                List<Voice> zhList = new ArrayList<>();
                for (Voice v : voices) {
                    if (v != null && v.getLocale() != null) {
                        String lang = v.getLocale().getLanguage();
                        if ("zh".equalsIgnoreCase(lang) || "zho".equalsIgnoreCase(lang)) {
                            zhList.add(v);
                        }
                    }
                }
                Collections.sort(zhList, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                int idx = 1;
                for (Voice v : zhList) {
                    String netTag = v.isNetworkConnectionRequired() ? "在线" : "离线";
                    String friendly = "中文音色 " + idx + " [" + netTag + "] (" + v.getName() + ")";
                    list.add(new VoiceOption(v.getName(), friendly));
                    idx++;
                }
                Log.i(TAG, "TTS Chinese voices found: " + zhList.size() + ", defaultEngine=" + tts.getDefaultEngine());
            }
        } catch (Throwable t) {
            Log.w(TAG, "getVoices failed: " + t.getMessage());
        }
        chineseVoices = Collections.unmodifiableList(list);
    }

    public void syncTtsCache(boolean force) {
        if (!ttsReady || tts == null) return;
        String voiceName = Prefs.getTtsVoiceName(appCtx);
        float rate = Prefs.getTtsRate(appCtx);
        float pitch = Prefs.getTtsPitch(appCtx);
        String rawText = Prefs.getReplyText(appCtx);

        String sig = "v24|" + voiceName + "|" + rate + "|" + pitch + "|" + rawText;
        File cacheDir = getTtsCacheDir();
        if (!force && sig.equals(readCacheSig(cacheDir))) {
            File first = new File(cacheDir, "reply_0.wav");
            if (first.exists() && first.length() > 1000) {
                return;
            }
        }

        List<String> phrases = parsePhrases(rawText);
        synchronized (ttsLock) {
            applyVoiceSettings(voiceName, rate, pitch);
            clearDirectory(cacheDir);
            pendingPhrases.clear();
            pendingPhrases.addAll(phrases);
            pendingSig = sig;
            synthIndex = 0;
            synthesizeNextLocked();
        }
    }

    private void applyVoiceSettings(String voiceName, float rate, float pitch) {
        tts.setSpeechRate(rate);
        tts.setPitch(pitch);
        if (voiceName != null && !voiceName.isEmpty()) {
            try {
                Set<Voice> voices = tts.getVoices();
                if (voices != null) {
                    for (Voice v : voices) {
                        if (v != null && voiceName.equals(v.getName())) {
                            tts.setVoice(v);
                            break;
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "setVoice failed: " + t.getMessage());
            }
        }
    }

    private void synthesizeNextLocked() {
        synchronized (ttsLock) {
            if (!ttsReady || tts == null) return;
            if (synthIndex >= pendingPhrases.size()) {
                writeCacheSig(getTtsCacheDir(), pendingSig);
                Log.i(TAG, "TTS cache ready, total phrases=" + pendingPhrases.size());
                return;
            }
            String phrase = pendingPhrases.get(synthIndex);
            File tmp = new File(getTtsCacheDir(), "tmp_" + synthIndex + ".wav");
            if (tmp.exists()) tmp.delete();
            int res = tts.synthesizeToFile(phrase, null, tmp, "phrase_" + synthIndex);
            Log.i(TAG, "TTS synthesizeToFile [" + synthIndex + "] \"" + phrase + "\" res=" + res);
        }
    }

    private void handleUtteranceDone(String utteranceId) {
        boolean batchFinished = false;
        synchronized (ttsLock) {
            if (utteranceId == null || !utteranceId.startsWith("phrase_")) return;
            File tmp = new File(getTtsCacheDir(), "tmp_" + synthIndex + ".wav");
            File dst = new File(getTtsCacheDir(), "reply_" + synthIndex + ".wav");
            if (tmp.exists() && tmp.length() > 1000) {
                trimWavSilence(tmp);
                if (dst.exists()) dst.delete();
                if (tmp.renameTo(dst)) {
                    Log.i(TAG, "TTS synthesized " + dst.getName() + ", bytes=" + dst.length());
                }
            }
            synthIndex++;
            if (synthIndex >= pendingPhrases.size()) {
                writeCacheSig(getTtsCacheDir(), pendingSig);
                Log.i(TAG, "TTS cache ready, total phrases=" + pendingPhrases.size());
                batchFinished = true;
            } else {
                synthesizeNextLocked();
            }
        }
        if (batchFinished) {
            preloadActiveSounds();
        }
    }

    private List<String> parsePhrases(String rawText) {
        List<String> list = new ArrayList<>();
        for (String part : rawText.split("[|｜\\r\\n]+")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                list.add(t);
                if (list.size() >= MAX_PHRASES) break;
            }
        }
        if (list.isEmpty()) {
            list.add(Prefs.DEFAULT_REPLY_TEXT);
        }
        return list;
    }

    private File getTtsCacheDir() {
        File dir = new File(appCtx.getFilesDir(), "tts_cache");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private void clearDirectory(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                f.delete();
            }
        }
    }

    private String readCacheSig(File dir) {
        File sig = new File(dir, "cache_sig.txt");
        if (!sig.exists() || sig.length() > 2048) return "";
        try (FileInputStream fis = new FileInputStream(sig)) {
            byte[] buf = new byte[(int) sig.length()];
            int n = fis.read(buf);
            return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    private void writeCacheSig(File dir, String sigText) {
        File sig = new File(dir, "cache_sig.txt");
        try (FileOutputStream fos = new FileOutputStream(sig)) {
            fos.write(sigText.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {}
    }

    public static File getCustomAudioFile(Context ctx) {
        return new File(ctx.getApplicationContext().getFilesDir(), "custom_reply.audio");
    }

    public static boolean importCustomAudio(Context ctx, Uri uri, String displayName) {
        File dst = getCustomAudioFile(ctx);
        File tmp = new File(ctx.getApplicationContext().getFilesDir(), "custom_reply_tmp.audio");
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(tmp)) {
            if (in == null) return false;
            byte[] buf = new byte[16384];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_CUSTOM_BYTES) {
                    tmp.delete();
                    return false;
                }
                fos.write(buf, 0, n);
            }
            if (total < 128) {
                tmp.delete();
                return false;
            }
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) {
                tmp.delete();
                return false;
            }
            Prefs.setCustomAudioName(ctx, displayName != null ? displayName : "已导入音频");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "importCustomAudio failed", t);
            if (tmp.exists()) tmp.delete();
            return false;
        }
    }

    public void preloadActiveSounds() {
        new Thread(() -> {
            Set<String> keep = new HashSet<>();
            String tone = Prefs.getSystemToneUri(appCtx);
            if (tone != null && !tone.isEmpty()) {
                keep.add(tone);
            } else {
                Uri def = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                if (def != null) {
                    keep.add(def.toString());
                }
            }
            File cacheDir = getTtsCacheDir();
            for (int i = 0; i < MAX_PHRASES; i++) {
                File f = new File(cacheDir, "reply_" + i + ".wav");
                if (f.exists() && f.length() > 1000) {
                    keep.add(f.getAbsolutePath());
                }
            }
            File custom = getCustomAudioFile(appCtx);
            if (custom.exists() && custom.length() > 128 && custom.length() <= MAX_SOUNDPOOL_BYTES) {
                keep.add(custom.getAbsolutePath());
            }

            synchronized (soundLock) {
                ensureSoundPoolLocked();
                if (soundPool == null) return;
                Iterator<Map.Entry<String, PreloadedSound>> it = preloadedMap.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, PreloadedSound> e = it.next();
                    if (!keep.contains(e.getKey())) {
                        soundPool.unload(e.getValue().soundId);
                        soundIdIndex.remove(e.getValue().soundId);
                        it.remove();
                    }
                }
                for (String src : keep) {
                    long defDur = src.endsWith(".wav") ? 800L : 400L;
                    preloadSourceLocked(src, defDur);
                }
            }
        }, "XiaoAiSoundPreload").start();
    }

    private void ensureSoundPoolLocked() {
        if (soundPool != null) return;
        soundPool = new SoundPool.Builder()
            .setMaxStreams(2)
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .build();
        soundPool.setOnLoadCompleteListener((pool, sampleId, status) -> {
            synchronized (soundLock) {
                PreloadedSound ps = soundIdIndex.get(sampleId);
                if (ps != null && status == 0) {
                    ps.loaded = true;
                }
            }
        });
    }

    private void preloadSourceLocked(String source, long defaultDurMs) {
        if (soundPool == null || source == null || source.isEmpty()) return;
        boolean isUri = source.startsWith("content://")
            || source.startsWith("android.resource://")
            || source.startsWith("file://");
        long mod = 0L;
        long len = 0L;
        if (!isUri) {
            File f = new File(source);
            if (!f.exists() || !f.canRead() || f.length() < 64 || f.length() > MAX_SOUNDPOOL_BYTES) {
                return;
            }
            mod = f.lastModified();
            len = f.length();
        }
        PreloadedSound existing = preloadedMap.get(source);
        if (existing != null && existing.fileMod == mod && existing.fileLen == len) {
            return;
        }
        if (existing != null) {
            soundPool.unload(existing.soundId);
            soundIdIndex.remove(existing.soundId);
            preloadedMap.remove(source);
        }
        long dur = measureDurationMs(source);
        if (dur <= 0L) dur = defaultDurMs;
        int sampleId = 0;
        if (isUri) {
            try (AssetFileDescriptor afd = appCtx.getContentResolver().openAssetFileDescriptor(Uri.parse(source), "r")) {
                if (afd != null) {
                    sampleId = soundPool.load(afd, 1);
                }
            } catch (Throwable t) {
                Log.w(TAG, "SoundPool openAssetFileDescriptor failed: " + t.getMessage());
            }
        } else {
            sampleId = soundPool.load(source, 1);
        }
        if (sampleId > 0) {
            PreloadedSound ps = new PreloadedSound(sampleId, dur, mod, len);
            preloadedMap.put(source, ps);
            soundIdIndex.put(sampleId, ps);
            Log.i(TAG, "SoundPool preloaded id=" + sampleId + " dur=" + dur + "ms src=" + new File(source).getName());
        }
    }

    private long tryPlaySoundPool(String source, float vol) {
        if (source == null || source.isEmpty()) return -1L;
        synchronized (soundLock) {
            if (soundPool == null) return -1L;
            PreloadedSound ps = preloadedMap.get(source);
            if (ps == null || !ps.loaded) return -1L;
            boolean isUri = source.startsWith("content://")
                || source.startsWith("android.resource://")
                || source.startsWith("file://");
            if (!isUri) {
                File f = new File(source);
                if (!f.exists() || f.lastModified() != ps.fileMod || f.length() != ps.fileLen) {
                    return -1L;
                }
            }
            int streamId = soundPool.play(ps.soundId, vol, vol, 1, 0, 1.0f);
            if (streamId != 0) {
                Log.i(TAG, "SoundPool fast play dur=" + ps.durationMs + "ms gain="
                    + String.format(Locale.US, "%.3f", vol) + " src=" + new File(source).getName());
                return ps.durationMs;
            }
            return -1L;
        }
    }

    private long measureDurationMs(String source) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            if (source.startsWith("content://")
                || source.startsWith("android.resource://")
                || source.startsWith("file://")) {
                mmr.setDataSource(appCtx, Uri.parse(source));
            } else {
                mmr.setDataSource(source);
            }
            String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (dur != null) {
                return Long.parseLong(dur.trim());
            }
        } catch (Throwable t) {
            Log.w(TAG, "measureDurationMs failed (" + source + "): " + t.getMessage());
        } finally {
            try { mmr.release(); } catch (Throwable ignored) {}
        }
        return 0L;
    }

    private void trimWavSilence(File wavFile) {
        if (wavFile == null || !wavFile.exists() || wavFile.length() < 44 || wavFile.length() > 4L * 1024L * 1024L) {
            return;
        }
        byte[] data = new byte[(int) wavFile.length()];
        try (FileInputStream fis = new FileInputStream(wavFile)) {
            int off = 0;
            while (off < data.length) {
                int n = fis.read(data, off, data.length - off);
                if (n <= 0) break;
                off += n;
            }
            if (off < 44) return;
        } catch (IOException e) {
            return;
        }
        if (data[0] != 'R' || data[1] != 'I' || data[2] != 'F' || data[3] != 'F'
            || data[8] != 'W' || data[9] != 'A' || data[10] != 'V' || data[11] != 'E') {
            return;
        }

        int audioFormat = 0;
        int channels = 0;
        int sampleRate = 0;
        int bitsPerSample = 0;
        int dataHeaderPos = -1;
        int dataStart = -1;
        int dataEnd = -1;

        int pos = 12;
        while (pos + 8 <= data.length) {
            String cid = new String(data, pos, 4, StandardCharsets.US_ASCII);
            long csize = readLeUInt(data, pos + 4);
            int cstart = pos + 8;
            int cend = (int) Math.min(data.length, cstart + csize);
            if ("fmt ".equals(cid) && cend - cstart >= 16) {
                audioFormat = readLeUShort(data, cstart);
                channels = readLeUShort(data, cstart + 2);
                sampleRate = (int) readLeUInt(data, cstart + 4);
                bitsPerSample = readLeUShort(data, cstart + 14);
            } else if ("data".equals(cid)) {
                dataHeaderPos = pos;
                dataStart = cstart;
                dataEnd = cend;
            }
            long step = 8L + csize + ((csize & 1L) != 0 ? 1L : 0L);
            if (step <= 0 || pos + step > data.length) break;
            pos += (int) step;
        }

        if (audioFormat != 1 || bitsPerSample != 16 || channels < 1 || channels > 2
            || sampleRate <= 0 || dataStart < 0 || dataEnd <= dataStart) {
            return;
        }

        int frameBytes = channels * 2;
        int totalFrames = (dataEnd - dataStart) / frameBytes;
        int firstActive = -1;
        int lastActive = -1;
        for (int f = 0; f < totalFrames; f++) {
            int fOff = dataStart + f * frameBytes;
            boolean active = false;
            for (int c = 0; c < channels; c++) {
                int sOff = fOff + c * 2;
                int sample = (short) ((data[sOff] & 0xFF) | ((data[sOff + 1] & 0xFF) << 8));
                if (Math.abs(sample) > 380) {
                    active = true;
                    break;
                }
            }
            if (active) {
                if (firstActive < 0) firstActive = f;
                lastActive = f;
            }
        }
        if (firstActive < 0) return;

        int leadPad = (int) (sampleRate * 0.015);
        int tailPad = (int) (sampleRate * 0.045);
        int trimStart = Math.max(0, firstActive - leadPad);
        int trimEnd = Math.min(totalFrames, lastActive + 1 + tailPad);
        if (trimEnd <= trimStart) return;

        int savedFrames = totalFrames - (trimEnd - trimStart);
        if (savedFrames < sampleRate / 20) return; // <50ms saved

        int trimBytes = (trimEnd - trimStart) * frameBytes;
        int pcmOffset = dataStart + trimStart * frameBytes;
        int tailLen = Math.max(0, data.length - dataEnd);
        int newTotal = dataStart + trimBytes + tailLen;
        byte[] out = new byte[newTotal];
        System.arraycopy(data, 0, out, 0, dataStart);
        System.arraycopy(data, pcmOffset, out, dataStart, trimBytes);
        if (tailLen > 0) {
            System.arraycopy(data, dataEnd, out, dataStart + trimBytes, tailLen);
        }
        writeLeInt(out, 4, newTotal - 8);
        writeLeInt(out, dataHeaderPos + 4, trimBytes);

        try (FileOutputStream fos = new FileOutputStream(wavFile)) {
            fos.write(out);
            int savedMs = (int) ((savedFrames * 1000L) / sampleRate);
            Log.i(TAG, "Trimmed WAV silence -" + savedMs + "ms (" + data.length + " -> " + newTotal + " bytes)");
        } catch (IOException e) {
            Log.w(TAG, "trimWavSilence write failed: " + e.getMessage());
        }
    }

    private static int readLeUShort(byte[] buf, int off) {
        return (buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8);
    }

    private static long readLeUInt(byte[] buf, int off) {
        return (buf[off] & 0xFFL)
            | ((buf[off + 1] & 0xFFL) << 8)
            | ((buf[off + 2] & 0xFFL) << 16)
            | ((buf[off + 3] & 0xFFL) << 24);
    }

    private static void writeLeInt(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 2] = (byte) ((val >>> 16) & 0xFF);
        buf[off + 3] = (byte) ((val >>> 24) & 0xFF);
    }

    private float getEffectiveGain() {
        if (Prefs.isFollowXiaoAiVolume(appCtx)) {
            return 1.0f;
        }
        float vol = Prefs.getReplyVolume(appCtx);
        return (float) Math.max(0.005, Math.min(1.0, Math.pow(vol, 2.2)));
    }

    public long startReplyAndGetWaitMs(boolean allowSimultaneous) throws InterruptedException {
        int mode = Prefs.getReplyMode(appCtx);
        float vol = getEffectiveGain();
        if (mode == 3) {
            return 0L; // Mute
        }
        if (mode == 1) {
            File wav = pickCachedTtsWav();
            if (wav != null) {
                long durMs = tryPlaySoundPool(wav.getAbsolutePath(), vol);
                if (durMs >= 0L) {
                    return Math.max(0L, Math.min(3000L, durMs - SPEECH_OVERLAP_LEAD_MS));
                }
                if (playSourceBlocking(wav.getAbsolutePath(), vol, 2500L, true)) {
                    return 0L;
                }
            }
            return startSystemToneAndGetWaitMs(vol, allowSimultaneous);
        }
        if (mode == 2) {
            File custom = getCustomAudioFile(appCtx);
            if (custom.exists() && custom.length() > 128) {
                long durMs = tryPlaySoundPool(custom.getAbsolutePath(), vol);
                if (durMs >= 0L) {
                    return Math.max(0L, Math.min(3500L, durMs - SPEECH_OVERLAP_LEAD_MS));
                }
                if (playSourceBlocking(custom.getAbsolutePath(), vol, 3500L, false)) {
                    return 0L;
                }
            }
            return startSystemToneAndGetWaitMs(vol, allowSimultaneous);
        }
        return startSystemToneAndGetWaitMs(vol, allowSimultaneous);
    }

    private long startSystemToneAndGetWaitMs(float vol, boolean allowSimultaneous) throws InterruptedException {
        String chosen = Prefs.getSystemToneUri(appCtx);
        long durMs = tryPlaySoundPool(chosen, vol);
        if (durMs < 0L) {
            Uri def = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            if (def != null && !def.toString().equals(chosen)) {
                String defStr = def.toString();
                long fbDur = tryPlaySoundPool(defStr, vol);
                if (fbDur >= 0L) {
                    chosen = defStr;
                    durMs = fbDur;
                }
            }
        }
        if (durMs >= 0L) {
            if (allowSimultaneous) {
                return 0L;
            }
            return Math.max(0L, Math.min(2500L, durMs + 40L));
        }

        final String fbSource = chosen;
        if (allowSimultaneous) {
            new Thread(() -> {
                try {
                    if (!playSourceBlocking(fbSource, vol, 2500L, false)) {
                        Uri def = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                        if (def != null) {
                            playSourceBlocking(def.toString(), vol, 2500L, false);
                        }
                    }
                } catch (InterruptedException ignored) {}
            }, "XiaoAiToneAsync").start();
            return 0L;
        }
        playSystemToneBlocking(vol);
        return 0L;
    }

    public void playReplyBlocking() throws InterruptedException {
        int mode = Prefs.getReplyMode(appCtx);
        float vol = getEffectiveGain();
        if (mode == 3) {
            return; // Mute
        }
        if (mode == 1) {
            File wav = pickCachedTtsWav();
            if (wav != null && playSourceBlocking(wav.getAbsolutePath(), vol, 2500L, true)) {
                Thread.sleep(60L);
                return;
            }
            playSystemToneBlocking(vol);
            return;
        }
        if (mode == 2) {
            File custom = getCustomAudioFile(appCtx);
            if (custom.exists() && custom.length() > 128
                && playSourceBlocking(custom.getAbsolutePath(), vol, 3500L, false)) {
                Thread.sleep(60L);
                return;
            }
            playSystemToneBlocking(vol);
            return;
        }
        playSystemToneBlocking(vol);
    }

    public void previewReplyAsync() {
        new Thread(() -> {
            try {
                playReplyBlocking();
            } catch (InterruptedException ignored) {
            } catch (Throwable t) {
                Log.w(TAG, "previewReplyAsync failed: " + t.getMessage());
            }
        }, "XiaoAiSoundPreview").start();
    }

    private void playSystemToneBlocking(float vol) throws InterruptedException {
        String uriOrPath = Prefs.getSystemToneUri(appCtx);
        if (playSourceBlocking(uriOrPath, vol, 2500L, false)) {
            Thread.sleep(80L);
            return;
        }
        Uri def = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        if (def != null && playSourceBlocking(def.toString(), vol, 2500L, false)) {
            Thread.sleep(80L);
        }
    }

    private File pickCachedTtsWav() {
        File cacheDir = getTtsCacheDir();
        List<File> valid = new ArrayList<>();
        for (int i = 0; i < MAX_PHRASES; i++) {
            File f = new File(cacheDir, "reply_" + i + ".wav");
            if (f.exists() && f.length() > 1000) {
                valid.add(f);
            }
        }
        if (valid.isEmpty()) return null;
        return valid.get(random.nextInt(valid.size()));
    }

    private boolean playSourceBlocking(String source, float vol, long timeoutMs, boolean isSpeech) throws InterruptedException {
        if (source == null || source.isEmpty()) return false;
        MediaPlayer mp = null;
        try {
            CountDownLatch latch = new CountDownLatch(1);
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build());
            if (source.startsWith("content://") || source.startsWith("android.resource://") || source.startsWith("file://")) {
                mp.setDataSource(appCtx, Uri.parse(source));
            } else {
                mp.setDataSource(source);
            }
            mp.setOnCompletionListener(player -> latch.countDown());
            mp.setOnErrorListener((player, what, extra) -> {
                latch.countDown();
                return true;
            });
            mp.prepare();
            mp.setVolume(vol, vol);
            Log.i(TAG, "MediaPlayer play gain=" + String.format(Locale.US, "%.3f", vol) + " src=" + source);
            mp.start();
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "MediaPlayer playback failed (" + source + "): " + t.getMessage());
            return false;
        } finally {
            if (mp != null) {
                try { mp.release(); } catch (Throwable ignored) {}
            }
        }
    }
}
