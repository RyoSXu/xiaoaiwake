package io.github.ryosxu.xiaoaiwake;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.util.Log;

public final class AudioPipeline {
    private static final String TAG = WakeService.TAG;
    public static final int SAMPLE_RATE = 16000;
    public static final int CHUNK_SAMPLES = 640; // 40ms

    public static final int READ_OK = 0;
    public static final int READ_IN_CALL = 1;
    public static final int READ_ERROR = 2;

    private final Context appCtx;
    private final short[] pcm = new short[CHUNK_SAMPLES];
    private AudioRecord recorder = null;
    private NoiseSuppressor noiseSuppressor = null;
    private AcousticEchoCanceler echoCanceler = null;

    private float currentGain = 1.0f;
    private double noiseFloor = 0.003;
    public volatile String activeSourceLabel = "-";
    public volatile boolean nsActive = false;
    public volatile boolean aecActive = false;
    public volatile int lastLevel = 0;
    public volatile float lastGain = 1.0f;
    public volatile double lastRawRms = 0.0;
    public volatile boolean voiceActive = false;

    public AudioPipeline(Context context) {
        this.appCtx = context.getApplicationContext();
    }

    public boolean isInCall() {
        AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        int mode = am.getMode();
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION;
    }

    private int[] getOrderedSources() {
        int pref = Prefs.getAudioSource(appCtx);
        if (pref == 1) {
            return new int[] {
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.CAMCORDER
            };
        } else if (pref == 2) {
            return new int[] {
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.CAMCORDER
            };
        }
        return new int[] {
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        };
    }

    private String sourceLabel(int src) {
        if (src == MediaRecorder.AudioSource.CAMCORDER) return "CAMCORDER(远场)";
        if (src == MediaRecorder.AudioSource.MIC) return "MIC(默认)";
        if (src == MediaRecorder.AudioSource.VOICE_RECOGNITION) return "VOICE_RECOGNITION";
        return String.valueOf(src);
    }

    public boolean openAndStart() {
        release();
        int minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        );
        int bufSize = Math.max(minBuf, CHUNK_SAMPLES * 12);

        for (int src : getOrderedSources()) {
            AudioRecord candidate = null;
            try {
                candidate = new AudioRecord(
                    src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufSize
                );
                if (candidate.getState() == AudioRecord.STATE_INITIALIZED) {
                    attachEffects(candidate.getAudioSessionId());
                    candidate.startRecording();
                    recorder = candidate;
                    activeSourceLabel = sourceLabel(src);
                    currentGain = 1.0f;
                    lastGain = 1.0f;
                    noiseFloor = 0.003;
                    lastRawRms = 0.0;
                    voiceActive = false;
                    Log.i(TAG, "Opened AudioRecord source=" + activeSourceLabel
                        + " NS=" + nsActive + " AEC=" + aecActive);
                    return true;
                }
                candidate.release();
            } catch (Throwable t) {
                Log.w(TAG, "AudioRecord source " + src + " failed: " + t.getMessage());
                if (candidate != null) {
                    try { candidate.release(); } catch (Throwable ignored) {}
                }
            }
        }
        return false;
    }

    private void attachEffects(int sessionId) {
        releaseEffects();
        boolean wantNs = Prefs.isEnableNs(appCtx);
        boolean wantAec = Prefs.isEnableAec(appCtx);
        if (wantNs) {
            try {
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(sessionId);
                    if (noiseSuppressor != null) {
                        noiseSuppressor.setEnabled(true);
                        nsActive = noiseSuppressor.getEnabled();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "NoiseSuppressor attach failed: " + t.getMessage());
            }
        }
        if (wantAec) {
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(sessionId);
                    if (echoCanceler != null) {
                        echoCanceler.setEnabled(true);
                        aecActive = echoCanceler.getEnabled();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "AcousticEchoCanceler attach failed: " + t.getMessage());
            }
        }
    }

    private void releaseEffects() {
        if (noiseSuppressor != null) {
            try { noiseSuppressor.release(); } catch (Throwable ignored) {}
            noiseSuppressor = null;
        }
        if (echoCanceler != null) {
            try { echoCanceler.release(); } catch (Throwable ignored) {}
            echoCanceler = null;
        }
        nsActive = false;
        aecActive = false;
    }

    public int readAndProcess(float[] outFloats, int[] outReadCount, float maxGain) {
        if (isInCall()) {
            return READ_IN_CALL;
        }
        if (recorder == null) {
            return READ_ERROR;
        }
        int read = recorder.read(pcm, 0, CHUNK_SAMPLES);
        if (read <= 0) {
            return READ_ERROR;
        }
        outReadCount[0] = read;

        double rawSq = 0.0;
        for (int i = 0; i < read; i++) {
            float f = pcm[i] / 32768.0f;
            outFloats[i] = f;
            rawSq += f * f;
        }
        double rawRms = Math.sqrt(rawSq / read);
        lastRawRms = rawRms;
        double speechThreshold = Math.max(0.0025, noiseFloor * 2.2);
        voiceActive = (rawRms > speechThreshold);
        if (!voiceActive || rawRms < noiseFloor * 1.5) {
            noiseFloor = Math.max(0.0008, Math.min(0.02, noiseFloor * 0.99 + rawRms * 0.01));
        }

        if (maxGain > 1.01f && rawRms > 0.002) {
            float desired = (float) (0.10 / rawRms);
            desired = Math.max(1.0f, Math.min(maxGain, desired));
            float alpha = desired < currentGain ? 0.35f : 0.08f;
            currentGain = currentGain + alpha * (desired - currentGain);
        } else {
            currentGain = currentGain + 0.08f * (1.0f - currentGain);
        }
        lastGain = currentGain;

        double boostedSq = 0.0;
        for (int i = 0; i < read; i++) {
            float s = outFloats[i] * currentGain;
            if (currentGain > 1.01f) {
                s = (float) Math.tanh(s);
            }
            outFloats[i] = s;
            boostedSq += s * s;
        }
        double boostedRms = Math.sqrt(boostedSq / read);
        lastLevel = (int) Math.min(100, Math.round(boostedRms * 400.0));
        return READ_OK;
    }

    public void release() {
        releaseEffects();
        if (recorder != null) {
            try {
                if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop();
                }
            } catch (Throwable ignored) {}
            try {
                recorder.release();
            } catch (Throwable ignored) {}
            recorder = null;
        }
        activeSourceLabel = "-";
        lastLevel = 0;
        currentGain = 1.0f;
        lastGain = 1.0f;
        noiseFloor = 0.003;
        lastRawRms = 0.0;
        voiceActive = false;
    }
}
