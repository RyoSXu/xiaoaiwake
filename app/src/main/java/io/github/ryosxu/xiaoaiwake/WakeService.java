package io.github.ryosxu.xiaoaiwake;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotterResult;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class WakeService extends Service {
    public static final String TAG = "XiaoAiWake";
    public static final String ACTION_START = "io.github.ryosxu.xiaoaiwake.ACTION_START";
    public static final String ACTION_STOP = "io.github.ryosxu.xiaoaiwake.ACTION_STOP";
    public static final String ACTION_RELOAD = "io.github.ryosxu.xiaoaiwake.ACTION_RELOAD";
    public static final String ACTION_TEST_WAKE = "io.github.ryosxu.xiaoaiwake.ACTION_TEST_WAKE";
    public static final String ACTION_PREVIEW_REPLY = "io.github.ryosxu.xiaoaiwake.ACTION_PREVIEW_REPLY";
    public static final String ACTION_TOGGLE_PAUSE = "io.github.ryosxu.xiaoaiwake.ACTION_TOGGLE_PAUSE";

    public static final String CHANNEL_ID = "xiaoai_wake_silent";
    private static final int NOTIF_ID = 1;

    private static final String[] MODEL_ASSETS = new String[] {
        "encoder-epoch-12-avg-2-chunk-16-left-64.onnx",
        "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
        "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        "tokens.txt"
    };

    public interface StatusListener {
        void onStatusChanged();
    }

    public static volatile boolean isRunning = false;
    public static volatile boolean isPaused = false;
    public static volatile boolean vadSleeping = false;
    public static volatile String lastTriggerText = "暂无";
    public static volatile String lastTriggerTime = "-";
    public static volatile int lastLevel = 0;
    public static volatile float lastGain = 1.0f;
    public static volatile int lastInferMs = 0;
    public static volatile String lastError = null;
    public static volatile String activeSourceLabel = "-";
    public static volatile boolean nsActive = false;
    public static volatile boolean aecActive = false;
    public static volatile List<SoundPlayer.VoiceOption> availableVoices =
        Collections.singletonList(new SoundPlayer.VoiceOption("", "系统默认音色"));

    private static volatile StatusListener statusListener = null;

    private volatile boolean stopRequested = false;
    private volatile boolean testWakeRequested = false;
    private volatile boolean previewRequested = false;
    private Thread workerThread = null;
    private PowerManager.WakeLock partialWakeLock = null;
    private SoundPlayer soundPlayer = null;
    private AudioPipeline audioPipeline = null;

    public static void setStatusListener(StatusListener listener) {
        statusListener = listener;
    }

    private static void notifyListener() {
        StatusListener l = statusListener;
        if (l != null) {
            l.onStatusChanged();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        audioPipeline = new AudioPipeline(this);
        soundPlayer = new SoundPlayer(this);
        soundPlayer.init(() -> {
            availableVoices = soundPlayer.getAvailableChineseVoices();
            notifyListener();
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            Log.i(TAG, "Received ACTION_STOP");
            isPaused = false;
            stopWorker();
            resetLiveTelemetry();
            notifyListener();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            lastError = "缺少录音权限 (RECORD_AUDIO)，请先授权";
            isRunning = false;
            notifyListener();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_TOGGLE_PAUSE.equals(action)) {
            isPaused = !isPaused;
            Log.i(TAG, "Toggled pause state -> " + isPaused);
            ensureForeground();
            notifyListener();
            if (workerThread == null || !workerThread.isAlive()) {
                startWorker();
            }
            return START_STICKY;
        }

        ensureForeground();
        acquirePartialWakeLock();
        if (soundPlayer != null) {
            soundPlayer.syncTtsCache(false);
        }

        if (ACTION_PREVIEW_REPLY.equals(action)) {
            Log.i(TAG, "Received ACTION_PREVIEW_REPLY");
            if (soundPlayer != null) {
                soundPlayer.syncTtsCache(false);
            }
            if (workerThread != null && workerThread.isAlive()) {
                previewRequested = true;
            } else if (soundPlayer != null) {
                soundPlayer.previewReplyAsync();
            }
            return START_STICKY;
        }

        if (ACTION_TEST_WAKE.equals(action)) {
            Log.i(TAG, "Received ACTION_TEST_WAKE");
            isPaused = false;
            ensureForeground();
            if (workerThread != null && workerThread.isAlive()) {
                testWakeRequested = true;
            } else {
                startWorker();
                testWakeRequested = true;
            }
            return START_STICKY;
        }

        if (ACTION_RELOAD.equals(action)) {
            Log.i(TAG, "Received ACTION_RELOAD");
            if (soundPlayer != null) {
                soundPlayer.syncTtsCache(true);
                soundPlayer.preloadActiveSounds();
            }
            isPaused = false;
            ensureForeground();
            stopWorker();
            startWorker();
            return START_STICKY;
        }

        isPaused = false;
        if (workerThread == null || !workerThread.isAlive()) {
            startWorker();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopWorker();
        releasePartialWakeLock();
        if (soundPlayer != null) {
            soundPlayer.shutdown();
            soundPlayer = null;
        }
        resetLiveTelemetry();
        notifyListener();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void resetLiveTelemetry() {
        isRunning = false;
        isPaused = false;
        vadSleeping = false;
        lastLevel = 0;
        lastGain = 1.0f;
        lastInferMs = 0;
        activeSourceLabel = "-";
        nsActive = false;
        aecActive = false;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "后台语音唤醒监听（静默）",
                    NotificationManager.IMPORTANCE_MIN
                );
                ch.setDescription("保持后台持续监听唤醒词。可在系统通知管理中关闭该分类以完全隐藏通知。");
                ch.setSound(null, null);
                ch.enableLights(false);
                ch.enableVibration(false);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private PendingIntent serviceActionPi(String action, int reqCode) {
        Intent i = new Intent(this, WakeService.class);
        i.setAction(action);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return PendingIntent.getForegroundService(
                this, reqCode, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
        }
        return PendingIntent.getService(
            this, reqCode, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private void ensureForeground() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        String title = isPaused ? "小爱免声纹唤醒已暂停" : "小爱免声纹唤醒运行中";
        String text = isPaused
            ? "点击“恢复”继续后台监听"
            : "本地远场监听中 · 免声纹校验";

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);

        Icon icon = Icon.createWithResource(this, R.drawable.ic_launcher);
        nb.setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openPi)
            .setPriority(Notification.PRIORITY_MIN)
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(
                icon, isPaused ? "恢复监听" : "暂停", serviceActionPi(ACTION_TOGGLE_PAUSE, 11)
            ).build())
            .addAction(new Notification.Action.Builder(
                icon, "测试唤醒", serviceActionPi(ACTION_TEST_WAKE, 12)
            ).build());
        if (Build.VERSION.SDK_INT >= 31) {
            nb.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }

        Notification notif = nb.build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void acquirePartialWakeLock() {
        if (partialWakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                partialWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XiaoAiWake:ListenLock");
                partialWakeLock.setReferenceCounted(false);
            }
        }
        if (partialWakeLock != null && !partialWakeLock.isHeld()) {
            partialWakeLock.acquire();
        }
    }

    private void releasePartialWakeLock() {
        if (partialWakeLock != null && partialWakeLock.isHeld()) {
            try {
                partialWakeLock.release();
            } catch (Throwable ignored) {}
        }
    }

    private synchronized void startWorker() {
        stopRequested = false;
        isRunning = true;
        lastError = null;
        notifyListener();
        workerThread = new Thread(this::runListenLoop, "XiaoAiWakeWorker");
        workerThread.start();
    }

    private synchronized void stopWorker() {
        stopRequested = true;
        if (workerThread != null) {
            workerThread.interrupt();
            try {
                workerThread.join(1500);
            } catch (InterruptedException ignored) {}
            workerThread = null;
        }
    }

    private File prepareKwsFiles() throws IOException {
        File kwsDir = new File(getFilesDir(), "kws");
        if (!kwsDir.exists() && !kwsDir.mkdirs()) {
            throw new IOException("Failed to create kws dir: " + kwsDir);
        }
        for (String name : MODEL_ASSETS) {
            File out = new File(kwsDir, name);
            if (!out.exists() || out.length() == 0) {
                try (InputStream in = getAssets().open("kws/" + name);
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                    }
                }
            }
        }
        String rawKeywords = Prefs.getKeywords(this);
        StringBuilder sb = new StringBuilder();
        for (String line : rawKeywords.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                sb.append(trimmed).append('\n');
            }
        }
        if (sb.length() == 0) {
            sb.append(Prefs.DEFAULT_KEYWORDS).append('\n');
        }
        File kwFile = new File(kwsDir, "keywords.txt");
        try (FileOutputStream fos = new FileOutputStream(kwFile)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        return kwsDir;
    }

    private KeywordSpotter createSpotter(File kwsDir) {
        FeatureConfig feat = new FeatureConfig();
        feat.setSampleRate(AudioPipeline.SAMPLE_RATE);
        feat.setFeatureDim(80);

        OnlineTransducerModelConfig transducer = new OnlineTransducerModelConfig();
        transducer.setEncoder(new File(kwsDir, MODEL_ASSETS[0]).getAbsolutePath());
        transducer.setDecoder(new File(kwsDir, MODEL_ASSETS[1]).getAbsolutePath());
        transducer.setJoiner(new File(kwsDir, MODEL_ASSETS[2]).getAbsolutePath());

        OnlineModelConfig model = new OnlineModelConfig();
        model.setTransducer(transducer);
        model.setTokens(new File(kwsDir, MODEL_ASSETS[3]).getAbsolutePath());
        model.setNumThreads(2);
        model.setProvider("cpu");
        model.setDebug(false);

        KeywordSpotterConfig config = new KeywordSpotterConfig();
        config.setFeatConfig(feat);
        config.setModelConfig(model);
        config.setMaxActivePaths(6);
        config.setKeywordsFile(new File(kwsDir, "keywords.txt").getAbsolutePath());
        config.setKeywordsScore(Prefs.getScore(this));
        config.setKeywordsThreshold(Prefs.getThreshold(this));
        config.setNumTrailingBlanks(0);

        return new KeywordSpotter(null, config);
    }

    private void feedAudioChunk(KeywordSpotter spotter, OnlineStream stream, float[] samples, int len) {
        if (len == AudioPipeline.CHUNK_SAMPLES) {
            stream.acceptWaveform(samples, AudioPipeline.SAMPLE_RATE);
        } else {
            float[] slice = new float[len];
            System.arraycopy(samples, 0, slice, 0, len);
            stream.acceptWaveform(slice, AudioPipeline.SAMPLE_RATE);
        }
        while (spotter.isReady(stream)) {
            spotter.decode(stream);
        }
    }

    private void runListenLoop() {
        KeywordSpotter spotter = null;
        OnlineStream stream = null;
        boolean micOpen = false;
        try {
            File kwsDir = prepareKwsFiles();
            spotter = createSpotter(kwsDir);
            stream = spotter.createStream("");
            float maxGain = Prefs.getMaxGain(this);
            boolean useVad = Prefs.isEnableVad(this);
            Log.i(TAG, "KeywordSpotter initialized successfully. model=" + MODEL_ASSETS[0]
                + " threshold=" + Prefs.getThreshold(this)
                + " score=" + Prefs.getScore(this)
                + " maxGain=" + maxGain
                + " vad=" + useVad);

            float[] floats = new float[AudioPipeline.CHUNK_SAMPLES];
            int[] readCount = new int[1];
            float[][] preRoll = new float[10][AudioPipeline.CHUNK_SAMPLES];
            int[] preRollLens = new int[10];
            int preRollHead = 0;
            int preRollCount = 0;
            boolean vadActive = !useVad;
            long lastVoiceTimeMs = System.currentTimeMillis();
            long lastUiNotify = 0L;
            long lastHeartbeat = 0L;

            while (!stopRequested) {
                if (previewRequested) {
                    previewRequested = false;
                    if (micOpen) {
                        audioPipeline.release();
                        micOpen = false;
                    }
                    vadSleeping = false;
                    syncPipelineTelemetry();
                    notifyListener();
                    if (soundPlayer != null) {
                        soundPlayer.playReplyBlocking();
                    }
                    continue;
                }

                if (testWakeRequested) {
                    testWakeRequested = false;
                    if (micOpen) {
                        audioPipeline.release();
                        micOpen = false;
                    }
                    vadSleeping = false;
                    spotter.reset(stream);
                    boolean sim = (Prefs.getReplyMode(this) == 0 && Prefs.isSimultaneousReply(this));
                    long replyStart = android.os.SystemClock.elapsedRealtime();
                    long replyWaitMs = soundPlayer != null ? soundPlayer.startReplyAndGetWaitMs(sim) : 0L;
                    handleWakeTrigger("手动测试", audioPipeline.lastGain, replyWaitMs, replyStart);
                    continue;
                }

                if (isPaused) {
                    if (micOpen) {
                        audioPipeline.release();
                        micOpen = false;
                        vadSleeping = false;
                        syncPipelineTelemetry();
                        notifyListener();
                    }
                    Thread.sleep(250L);
                    continue;
                }

                if (audioPipeline.isInCall()) {
                    if (micOpen) {
                        audioPipeline.release();
                        micOpen = false;
                    }
                    vadSleeping = false;
                    lastError = "通话/语音占用中，已自动暂停监听";
                    syncPipelineTelemetry();
                    notifyListener();
                    Thread.sleep(1200L);
                    continue;
                }

                if (!micOpen) {
                    if (!audioPipeline.openAndStart()) {
                        lastError = "麦克风被其他应用占用，等待恢复...";
                        syncPipelineTelemetry();
                        notifyListener();
                        Thread.sleep(1500L);
                        continue;
                    }
                    micOpen = true;
                    lastError = null;
                    vadActive = !useVad;
                    vadSleeping = false;
                    preRollCount = 0;
                    preRollHead = 0;
                    lastVoiceTimeMs = System.currentTimeMillis();
                    syncPipelineTelemetry();
                    notifyListener();
                    Log.i(TAG, "AudioRecord started recording");
                }

                int status = audioPipeline.readAndProcess(floats, readCount, maxGain);
                if (status == AudioPipeline.READ_IN_CALL) {
                    audioPipeline.release();
                    micOpen = false;
                    vadSleeping = false;
                    lastError = "通话/语音占用中，已自动暂停监听";
                    syncPipelineTelemetry();
                    notifyListener();
                    Thread.sleep(1200L);
                    continue;
                } else if (status != AudioPipeline.READ_OK) {
                    Log.w(TAG, "AudioRecord read error, reopening");
                    audioPipeline.release();
                    micOpen = false;
                    vadSleeping = false;
                    Thread.sleep(800L);
                    continue;
                }

                int r = readCount[0];
                long now = System.currentTimeMillis();

                if (useVad) {
                    if (audioPipeline.voiceActive) {
                        lastVoiceTimeMs = now;
                        if (!vadActive) {
                            vadActive = true;
                            vadSleeping = false;
                            int startIdx = (preRollHead - preRollCount + 10) % 10;
                            for (int i = 0; i < preRollCount; i++) {
                                int idx = (startIdx + i) % 10;
                                feedAudioChunk(spotter, stream, preRoll[idx], preRollLens[idx]);
                            }
                            preRollCount = 0;
                            preRollHead = 0;
                        }
                    } else if (vadActive && (now - lastVoiceTimeMs) > 2000L) {
                        vadActive = false;
                        vadSleeping = true;
                        spotter.reset(stream);
                        preRollCount = 0;
                        preRollHead = 0;
                        lastInferMs = 0;
                    }

                    if (!vadActive) {
                        System.arraycopy(floats, 0, preRoll[preRollHead], 0, r);
                        preRollLens[preRollHead] = r;
                        preRollHead = (preRollHead + 1) % 10;
                        preRollCount = Math.min(10, preRollCount + 1);

                        vadSleeping = true;
                        lastInferMs = 0;
                        syncPipelineTelemetry();
                        if (now - lastUiNotify >= 180L) {
                            lastUiNotify = now;
                            notifyListener();
                        }
                        if (now - lastHeartbeat >= 15000L) {
                            lastHeartbeat = now;
                            Log.d(TAG, "Listening heartbeat, vadSleep=true level=" + lastLevel
                                + " gain=" + String.format(Locale.US, "%.2f", lastGain)
                                + " inferMs=0");
                        }
                        continue;
                    }
                } else {
                    vadSleeping = false;
                }

                long t0 = System.nanoTime();
                feedAudioChunk(spotter, stream, floats, r);
                lastInferMs = (int) ((System.nanoTime() - t0) / 1_000_000L);

                syncPipelineTelemetry();

                if (now - lastUiNotify >= 180L) {
                    lastUiNotify = now;
                    notifyListener();
                }
                if (now - lastHeartbeat >= 15000L) {
                    lastHeartbeat = now;
                    Log.d(TAG, "Listening heartbeat, vadSleep=" + vadSleeping
                        + " level=" + lastLevel
                        + " gain=" + String.format(Locale.US, "%.2f", lastGain)
                        + " inferMs=" + lastInferMs);
                }

                KeywordSpotterResult result = spotter.getResult(stream);
                String kw = result != null ? result.getKeyword() : "";
                if (kw != null && !kw.isEmpty()) {
                    float trigGain = audioPipeline.lastGain;
                    Log.i(TAG, "Wake keyword detected: " + kw
                        + " (gain=" + String.format(Locale.US, "%.2f", trigGain) + ")");
                    spotter.reset(stream);
                    boolean sim = (Prefs.getReplyMode(this) == 0 && Prefs.isSimultaneousReply(this));
                    long replyStart = android.os.SystemClock.elapsedRealtime();
                    long replyWaitMs = soundPlayer != null ? soundPlayer.startReplyAndGetWaitMs(sim) : 0L;
                    audioPipeline.release();
                    micOpen = false;
                    vadSleeping = false;
                    preRollCount = 0;
                    preRollHead = 0;
                    handleWakeTrigger(kw, trigGain, replyWaitMs, replyStart);
                }
            }
        } catch (InterruptedException ignored) {
            Log.i(TAG, "Worker interrupted");
        } catch (Throwable t) {
            Log.e(TAG, "Worker error", t);
            lastError = "运行异常: " + t.getMessage();
            isRunning = false;
            notifyListener();
        } finally {
            audioPipeline.release();
            if (stream != null) {
                try { stream.release(); } catch (Throwable ignored) {}
            }
            if (spotter != null) {
                try { spotter.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private void syncPipelineTelemetry() {
        activeSourceLabel = audioPipeline.activeSourceLabel;
        nsActive = audioPipeline.nsActive;
        aecActive = audioPipeline.aecActive;
        lastLevel = audioPipeline.lastLevel;
        lastGain = audioPipeline.lastGain;
    }

    @SuppressWarnings("deprecation")
    private void handleWakeTrigger(String kw, float trigGain, long replyWaitMs, long replyStartedAt) throws InterruptedException {
        String nowStr = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        lastTriggerText = kw;
        lastTriggerTime = nowStr;
        lastLevel = 0;
        Prefs.addHistory(this, nowStr + "  [" + kw + "]  增益 x" + String.format(Locale.US, "%.1f", trigGain));
        notifyListener();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            try {
                PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                        | PowerManager.ACQUIRE_CAUSES_WAKEUP
                        | PowerManager.ON_AFTER_RELEASE,
                    "XiaoAiWake:ScreenWake"
                );
                wl.acquire(3000L);
            } catch (Throwable t) {
                Log.w(TAG, "ScreenWake lock failed: " + t.getMessage());
            }
        }

        if (replyWaitMs > 0L) {
            long elapsed = android.os.SystemClock.elapsedRealtime() - replyStartedAt;
            long remain = replyWaitMs - Math.max(0L, elapsed);
            if (remain > 0L) {
                Thread.sleep(remain);
            }
        }

        try {
            Intent assist = new Intent(Intent.ACTION_ASSIST);
            assist.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(assist);
            Log.i(TAG, "Started ACTION_ASSIST for XiaoAi");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to start ACTION_ASSIST", t);
            lastError = "唤起小爱失败（请检查后台弹出界面/锁屏显示权限）: " + t.getMessage();
            notifyListener();
        }

        long start = System.currentTimeMillis();
        boolean autoCooldown = Prefs.isAutoCooldown(this);
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        if (autoCooldown) {
            boolean sawOtherRecording = false;
            if (am != null) {
                while (!stopRequested && (System.currentTimeMillis() - start) < 1500L) {
                    if (!am.getActiveRecordingConfigurations().isEmpty()) {
                        sawOtherRecording = true;
                        break;
                    }
                    Thread.sleep(100L);
                }
                if (sawOtherRecording) {
                    while (!stopRequested && (System.currentTimeMillis() - start) < 25000L) {
                        if (am.getActiveRecordingConfigurations().isEmpty()) {
                            break;
                        }
                        Thread.sleep(150L);
                    }
                }
            } else {
                Thread.sleep(1500L);
            }
            if (!stopRequested) {
                Thread.sleep(400L);
            }
            Log.i(TAG, "Auto cooldown finished (" + (System.currentTimeMillis() - start)
                + "ms, sawOtherRec=" + sawOtherRecording + "), resuming listen");
        } else {
            long minCooldownMs = Prefs.getCooldownSec(this) * 1000L;
            while (!stopRequested && (System.currentTimeMillis() - start) < minCooldownMs) {
                long remain = minCooldownMs - (System.currentTimeMillis() - start);
                Thread.sleep(Math.min(200L, Math.max(1L, remain)));
            }
            if (am != null) {
                while (!stopRequested && (System.currentTimeMillis() - start) < 25000L) {
                    if (am.getActiveRecordingConfigurations().isEmpty()) {
                        break;
                    }
                    Thread.sleep(200L);
                }
            }
            Log.i(TAG, "Manual cooldown finished (" + (System.currentTimeMillis() - start) + "ms), resuming listen");
        }
    }
}
