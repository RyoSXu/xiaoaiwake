package io.github.ryosxu.xiaoaiwake;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements WakeService.StatusListener {
    private static final int REQ_PERMS = 1001;
    private static final int REQ_PICK_AUDIO = 1002;
    private static final int REQ_PICK_RINGTONE = 1003;

    private static final String[] REPLY_MODES = new String[] {
        "澎湃系统提示音",
        "语音回应（系统 TTS）",
        "自定义本地音频",
        "静音"
    };

    private static final String[] AUDIO_SOURCES = new String[] {
        "远场麦 (CAMCORDER)",
        "默认麦 (MIC)",
        "语音识别麦 (VOICE_RECOGNITION)"
    };

    private final List<SliderPair> sliderPairs = new ArrayList<>();
    private SoundPlayer localPreviewPlayer = null;
    private List<SoundPlayer.VoiceOption> cachedVoices = new ArrayList<>();
    private List<SoundPlayer.SystemToneOption> systemTones = new ArrayList<>();
    private PopupWindow activeTooltip = null;

    private TextView tvTopBadge;
    private TextView tvStatus;
    private TextView tvTelemetry;
    private TextView tvLastTrigger;
    private TextView tvError;
    private ProgressBar pbLevel;
    private Button btnToggle;
    private Button btnPause;

    private EditText etKeywords;
    private TextView tvHistory;

    private Spinner spReplyMode;
    private LinearLayout boxSystemTone;
    private Spinner spSystemTone;
    private LinearLayout boxTtsOptions;
    private LinearLayout boxCustomAudio;
    private EditText etReplyText;
    private Spinner spTtsVoice;
    private SliderPair pairTtsRate;
    private SeekBar sbTtsRate;
    private SliderPair pairTtsPitch;
    private SeekBar sbTtsPitch;
    private LinearLayout boxReplyVolumeSection;
    private Switch swFollowXiaoAiVol;
    private LinearLayout boxManualReplyVol;
    private SliderPair pairReplyVol;
    private SeekBar sbReplyVol;
    private Switch swSimultaneous;
    private TextView tvCustomAudioInfo;

    private SliderPair pairThreshold;
    private SeekBar sbThreshold;
    private SliderPair pairScore;
    private SeekBar sbScore;
    private SliderPair pairMaxGain;
    private SeekBar sbMaxGain;
    private Switch swAutoCooldown;
    private LinearLayout boxManualCooldown;
    private SliderPair pairCooldown;
    private SeekBar sbCooldown;
    private Spinner spAudioSource;
    private Switch swNs;
    private Switch swAec;
    private Switch swVad;
    private Switch swAutoStartBoot;
    private Switch swExcludeRecents;

    private TextView tvPermInfo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        localPreviewPlayer = new SoundPlayer(this);
        localPreviewPlayer.init(() -> runOnUiThread(this::refreshVoiceSpinner));
        buildUi();
        setupStatusBar();
        loadPrefsToUi();
        applyExcludeFromRecents(Prefs.isExcludeFromRecents(this));
        requestMissingPermissionsAndAutoStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyExcludeFromRecents(Prefs.isExcludeFromRecents(this));
        WakeService.setStatusListener(this);
        refreshVoiceSpinner();
        refreshStatus();
        refreshHistory();
        refreshPermInfo();
    }

    @Override
    protected void onPause() {
        dismissTooltip();
        WakeService.setStatusListener(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        dismissTooltip();
        if (localPreviewPlayer != null) {
            localPreviewPlayer.shutdown();
            localPreviewPlayer = null;
        }
        super.onDestroy();
    }

    @Override
    public void onStatusChanged() {
        runOnUiThread(() -> {
            refreshVoiceSpinner();
            refreshStatus();
            refreshHistory();
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshPermInfo();
        if (requestCode == REQ_PERMS && hasRecordPermission() && Prefs.isEnabled(this)) {
            startWakeService(WakeService.ACTION_START);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_AUDIO && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            String name = queryDisplayName(uri);
            boolean ok = SoundPlayer.importCustomAudio(this, uri, name);
            if (ok) {
                Prefs.setReplyMode(this, 2);
                loadPrefsToUi();
                Toast.makeText(this, "已导入音频: " + name, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "导入失败（限制 5MB 以内）", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_PICK_RINGTONE && resultCode == RESULT_OK && data != null) {
            Uri uri = Build.VERSION.SDK_INT >= 33
                ? data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri.class)
                : data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
            if (uri != null) {
                String title = "系统铃声";
                try {
                    Ringtone rt = RingtoneManager.getRingtone(this, uri);
                    if (rt != null) {
                        String t = rt.getTitle(this);
                        if (t != null && !t.trim().isEmpty()) title = t.trim();
                    }
                } catch (Throwable ignored) {}
                Prefs.setReplyMode(this, 0);
                Prefs.setSystemToneUri(this, uri.toString());
                Prefs.setSystemToneName(this, title);
                loadPrefsToUi();
                Toast.makeText(this, "已选择系统提示音: " + title, Toast.LENGTH_SHORT).show();
            }
        }
    }

    private String queryDisplayName(Uri uri) {
        String fallback = uri.getLastPathSegment();
        try (Cursor c = getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n;
            }
        } catch (Throwable ignored) {}
        return fallback != null ? fallback : "自定义音频";
    }

    private void setupStatusBar() {
        getWindow().setStatusBarColor(Color.parseColor("#EEF2F7"));
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController wc = getWindow().getInsetsController();
            if (wc != null) {
                wc.setSystemBarsAppearance(
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                );
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()
        );
    }

    private LinearLayout makeCard(LinearLayout parent, String titleText, String tooltipMsg) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.parseColor("#E2E8F0"));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(14);
        parent.addView(card, lp);

        if (titleText != null) {
            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            tLp.bottomMargin = dp(8);
            card.addView(titleRow, tLp);

            TextView tv = new TextView(this);
            tv.setText(titleText);
            tv.setTextSize(16);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextColor(Color.parseColor("#0F172A"));
            titleRow.addView(tv);

            if (tooltipMsg != null) {
                titleRow.addView(makeTooltipIcon(titleText, tooltipMsg));
            }
        }
        return card;
    }

    private void dismissTooltip() {
        if (activeTooltip != null) {
            try {
                if (activeTooltip.isShowing()) {
                    activeTooltip.dismiss();
                }
            } catch (Throwable ignored) {}
            activeTooltip = null;
        }
    }

    private TextView makeTooltipIcon(String title, String message) {
        TextView icon = new TextView(this);
        icon.setText("i");
        icon.setTextSize(11);
        icon.setTypeface(null, Typeface.BOLD);
        icon.setTextColor(Color.parseColor("#2563EB"));
        icon.setGravity(Gravity.CENTER);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(Color.parseColor("#EFF6FF"));
        shape.setStroke(dp(1), Color.parseColor("#BFDBFE"));
        icon.setBackground(new RippleDrawable(ColorStateList.valueOf(0x332563EB), shape, null));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(20), dp(20));
        lp.leftMargin = dp(6);
        icon.setLayoutParams(lp);

        icon.setOnClickListener(v -> showCustomTooltip(v, title, message));
        return icon;
    }

    private void showCustomTooltip(View anchor, String title, String message) {
        dismissTooltip();

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int maxW = Math.min(dp(290), dm.widthPixels - dp(24));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(11));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1E293B"));
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), Color.parseColor("#334155"));
        box.setBackground(bg);
        box.setElevation(dp(10));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(13);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setTextColor(Color.parseColor("#F8FAFC"));
        box.addView(tvTitle);

        TextView tvBody = new TextView(this);
        tvBody.setText(message);
        tvBody.setTextSize(12);
        tvBody.setTextColor(Color.parseColor("#CBD5E1"));
        tvBody.setLineSpacing(dp(3), 1.0f);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        bLp.topMargin = dp(4);
        box.addView(tvBody, bLp);

        box.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels / 2, View.MeasureSpec.AT_MOST)
        );
        int popW = Math.min(maxW, Math.max(dp(180), box.getMeasuredWidth()));
        int popH = box.getMeasuredHeight();

        PopupWindow pw = new PopupWindow(box, popW, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        pw.setOutsideTouchable(true);
        pw.setElevation(dp(10));

        box.setOnClickListener(v -> dismissTooltip());

        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int margin = dp(12);
        int x = loc[0] + (anchor.getWidth() / 2) - (popW / 2);
        if (x < margin) x = margin;
        if (x + popW > dm.widthPixels - margin) x = dm.widthPixels - margin - popW;

        int yBelow = loc[1] + anchor.getHeight() + dp(6);
        int yAbove = loc[1] - popH - dp(6);
        int y = (yBelow + popH <= dm.heightPixels - margin) ? yBelow : Math.max(margin, yAbove);

        activeTooltip = pw;
        pw.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }

    private Button makeButton(String text, int bgColor, int textColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(textColor);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setStateListAnimator(null);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(bgColor);
        shape.setCornerRadius(dp(10));
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(0x33000000), shape, null);
        b.setBackground(ripple);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setMinimumHeight(dp(40));
        return b;
    }

    private void stylePill(TextView tv, int bgColor, int textColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(99));
        tv.setBackground(bg);
        tv.setTextColor(textColor);
        tv.setPadding(dp(12), dp(4), dp(12), dp(4));
        tv.setTextSize(12);
        tv.setTypeface(null, Typeface.BOLD);
    }

    private void buildUi() {
        sliderPairs.clear();
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#EEF2F7"));

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(20), dp(18), dp(20), dp(24));
        outer.setFocusable(true);
        outer.setFocusableInTouchMode(true);
        outer.requestFocus();
        sv.addView(outer);

        // Header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        hLp.bottomMargin = dp(16);
        outer.addView(header, hLp);

        TextView title = new TextView(this);
        title.setText("小爱免声纹唤醒  v1.0.0");
        title.setTextSize(22);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(Color.parseColor("#0F172A"));
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvTopBadge = new TextView(this);
        stylePill(tvTopBadge, Color.parseColor("#DCFCE7"), Color.parseColor("#166534"));
        tvTopBadge.setText("监听中");
        header.addView(tvTopBadge);

        boolean wide = getResources().getConfiguration().screenWidthDp >= 720;
        LinearLayout leftCol;
        LinearLayout rightCol;
        if (wide) {
            LinearLayout grid = new LinearLayout(this);
            grid.setOrientation(LinearLayout.HORIZONTAL);
            outer.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ));

            leftCol = new LinearLayout(this);
            leftCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lLp.rightMargin = dp(8);
            grid.addView(leftCol, lLp);

            rightCol = new LinearLayout(this);
            rightCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            rLp.leftMargin = dp(8);
            grid.addView(rightCol, rLp);
        } else {
            leftCol = outer;
            rightCol = outer;
        }

        // === LEFT: CARD 1 - Live Monitor ===
        LinearLayout statusCard = makeCard(leftCol, "实时监听状态", null);
        tvStatus = new TextView(this);
        tvStatus.setTextSize(16);
        tvStatus.setTypeface(null, Typeface.BOLD);
        statusCard.addView(tvStatus);

        tvTelemetry = new TextView(this);
        tvTelemetry.setTextSize(12);
        tvTelemetry.setTextColor(Color.parseColor("#475569"));
        LinearLayout.LayoutParams telLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        telLp.topMargin = dp(4);
        statusCard.addView(tvTelemetry, telLp);

        pbLevel = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbLevel.setMax(100);
        pbLevel.setProgressTintList(ColorStateList.valueOf(Color.parseColor("#2563EB")));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(10)
        );
        pbLp.topMargin = dp(10);
        pbLp.bottomMargin = dp(8);
        statusCard.addView(pbLevel, pbLp);

        tvLastTrigger = new TextView(this);
        tvLastTrigger.setTextSize(13);
        tvLastTrigger.setTextColor(Color.parseColor("#334155"));
        statusCard.addView(tvLastTrigger);

        tvError = new TextView(this);
        tvError.setTextSize(12);
        tvError.setTextColor(Color.parseColor("#DC2626"));
        tvError.setVisibility(View.GONE);
        statusCard.addView(tvError);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.topMargin = dp(12);
        statusCard.addView(btnRow, rowLp);

        btnToggle = makeButton("启动监听", Color.parseColor("#2563EB"), Color.WHITE);
        btnToggle.setOnClickListener(v -> toggleService());
        addWeightedBtn(btnRow, btnToggle, 0, 4);

        btnPause = makeButton("暂停", Color.parseColor("#F59E0B"), Color.WHITE);
        btnPause.setOnClickListener(v -> togglePause());
        addWeightedBtn(btnRow, btnPause, 4, 4);

        Button btnTest = makeButton("测试唤醒", Color.parseColor("#059669"), Color.WHITE);
        btnTest.setOnClickListener(v -> testWakeNow());
        addWeightedBtn(btnRow, btnTest, 4, 0);

        // === LEFT: CARD 2 - Wake Words ===
        LinearLayout kwCard = makeCard(
            leftCol,
            "唤醒词",
            "默认唤醒词为「小爱同学」（不区分男女声）。如需自定义，请按带声调的声母+韵母拼音格式填写，每行一个。\n默认配置：x iǎo ài t óng x ué @小爱同学"
        );
        etKeywords = new EditText(this);
        etKeywords.setMinLines(2);
        etKeywords.setGravity(Gravity.TOP | Gravity.START);
        etKeywords.setTypeface(Typeface.MONOSPACE);
        etKeywords.setTextSize(13);
        etKeywords.setBackgroundColor(Color.parseColor("#F8FAFC"));
        etKeywords.setPadding(dp(10), dp(8), dp(10), dp(8));
        kwCard.addView(etKeywords);

        LinearLayout kwBtnRow = new LinearLayout(this);
        kwBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        kbLp.topMargin = dp(10);
        kwCard.addView(kwBtnRow, kbLp);

        Button btnSaveKw = makeButton("保存唤醒词", Color.parseColor("#2563EB"), Color.WHITE);
        btnSaveKw.setOnClickListener(v -> saveAndReloadAll());
        addWeightedBtn(kwBtnRow, btnSaveKw, 0, 4);

        Button btnResetKw = makeButton("恢复默认", Color.parseColor("#64748B"), Color.WHITE);
        btnResetKw.setOnClickListener(v -> resetKeywordsDefault());
        addWeightedBtn(kwBtnRow, btnResetKw, 4, 0);

        // === LEFT: CARD 3 - Wake History ===
        LinearLayout histCard = makeCard(leftCol, "最近唤醒记录", null);
        tvHistory = new TextView(this);
        tvHistory.setTextSize(12);
        tvHistory.setTypeface(Typeface.MONOSPACE);
        tvHistory.setTextColor(Color.parseColor("#334155"));
        histCard.addView(tvHistory);

        Button btnClearHist = makeButton("清空记录", Color.parseColor("#E2E8F0"), Color.parseColor("#334155"));
        btnClearHist.setOnClickListener(v -> {
            Prefs.clearHistory(this);
            refreshHistory();
        });
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        chLp.topMargin = dp(8);
        histCard.addView(btnClearHist, chLp);

        // === RIGHT: CARD 4 - Reply Sound Studio ===
        LinearLayout replyCard = makeCard(rightCol, "唤醒回应", "唤醒成功后先播放回应再拉起小爱。推荐选择「澎湃系统提示音」或「语音回应」。");
        spReplyMode = addLabeledSpinner(replyCard, "回应方式", null, REPLY_MODES);
        spReplyMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                updateReplySubPanels(pos);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        boxSystemTone = new LinearLayout(this);
        boxSystemTone.setOrientation(LinearLayout.VERTICAL);
        replyCard.addView(boxSystemTone);

        spSystemTone = addLabeledSpinner(boxSystemTone, "系统提示音", "直接调用小米澎湃 OS 内置的提示音文件。", new String[] { "水滴（澎湃默认）" });
        Button btnPickRingtone = makeButton("从系统铃声库选择更多...", Color.parseColor("#E2E8F0"), Color.parseColor("#1E293B"));
        btnPickRingtone.setOnClickListener(v -> pickSystemRingtone());
        LinearLayout.LayoutParams prtLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        prtLp.topMargin = dp(6);
        boxSystemTone.addView(btnPickRingtone, prtLp);

        LinearLayout simRow = makeLabelRow(
            boxSystemTone,
            "提示音同时唤起",
            "仅对「澎湃系统提示音」生效：响起提示音的同时立刻弹出小爱，响应零延迟。语音回应与自定义音频会自动先播完再唤起，避免回应词被小爱误录。"
        );
        View simSpacer = new View(this);
        simRow.addView(simSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        swSimultaneous = new Switch(this);
        simRow.addView(swSimultaneous);

        boxTtsOptions = new LinearLayout(this);
        boxTtsOptions.setOrientation(LinearLayout.VERTICAL);
        replyCard.addView(boxTtsOptions);

        etReplyText = addLabeledInput(
            boxTtsOptions,
            "语音文案",
            "默认“我在”。可用 | 分隔多句随机回应，例如：我在|在呢",
            InputType.TYPE_CLASS_TEXT
        );
        spTtsVoice = addLabeledSpinner(boxTtsOptions, "TTS 音色", "取决于当前设备系统安装的语音合成引擎。", new String[] { "系统默认音色" });

        pairTtsRate = addSlider(boxTtsOptions, "语速", null, 70, 180, 100f, 2, "x");
        sbTtsRate = pairTtsRate.sb;

        pairTtsPitch = addSlider(boxTtsOptions, "音调", null, 70, 150, 100f, 2, "x");
        sbTtsPitch = pairTtsPitch.sb;

        boxCustomAudio = new LinearLayout(this);
        boxCustomAudio.setOrientation(LinearLayout.VERTICAL);
        replyCard.addView(boxCustomAudio);

        tvCustomAudioInfo = new TextView(this);
        tvCustomAudioInfo.setTextSize(13);
        tvCustomAudioInfo.setTextColor(Color.parseColor("#334155"));
        LinearLayout.LayoutParams caLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        caLp.topMargin = dp(8);
        boxCustomAudio.addView(tvCustomAudioInfo, caLp);

        Button btnPickAudio = makeButton("选择本地音频", Color.parseColor("#0284C7"), Color.WHITE);
        btnPickAudio.setOnClickListener(v -> pickCustomAudio());
        LinearLayout.LayoutParams paLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        paLp.topMargin = dp(6);
        boxCustomAudio.addView(btnPickAudio, paLp);

        boxReplyVolumeSection = new LinearLayout(this);
        boxReplyVolumeSection.setOrientation(LinearLayout.VERTICAL);
        replyCard.addView(boxReplyVolumeSection);

        LinearLayout followVolRow = makeLabelRow(
            boxReplyVolumeSection,
            "跟随小爱同学音量",
            "开启后自动使用系统「小爱同学」独立音量通道（100% 原始响度），随系统小爱音量同步变化；关闭后可在小爱音量基础上按比例调小回应音量。"
        );
        View fvSpacer = new View(this);
        followVolRow.addView(fvSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        swFollowXiaoAiVol = new Switch(this);
        followVolRow.addView(swFollowXiaoAiVol);

        boxManualReplyVol = new LinearLayout(this);
        boxManualReplyVol.setOrientation(LinearLayout.VERTICAL);
        boxReplyVolumeSection.addView(boxManualReplyVol);

        pairReplyVol = addSlider(
            boxManualReplyVol, "回应音量",
            "在小爱同学当前音量基础上的相对比例（1%~100%）。",
            1, 100, 1f, 0, "%"
        );
        sbReplyVol = pairReplyVol.sb;

        swFollowXiaoAiVol.setOnCheckedChangeListener((btn, isChecked) ->
            boxManualReplyVol.setVisibility(isChecked ? View.GONE : View.VISIBLE));

        LinearLayout replyBtnRow = new LinearLayout(this);
        replyBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rbLp.topMargin = dp(10);
        replyCard.addView(replyBtnRow, rbLp);

        Button btnPreview = makeButton("试听", Color.parseColor("#0D9488"), Color.WHITE);
        btnPreview.setOnClickListener(v -> previewCurrentReply());
        addWeightedBtn(replyBtnRow, btnPreview, 0, 4);

        Button btnApplyReply = makeButton("保存回应", Color.parseColor("#2563EB"), Color.WHITE);
        btnApplyReply.setOnClickListener(v -> saveAndReloadAll());
        addWeightedBtn(replyBtnRow, btnApplyReply, 4, 0);

        // === RIGHT: CARD 5 - Sensitivity & Far-field Tuning ===
        LinearLayout tuneCard = makeCard(rightCol, "灵敏度与远场", null);

        pairThreshold = addSlider(
            tuneCard, "唤醒阈值",
            "触发门槛（0.05~0.50）。越低越灵敏，远处轻声更易唤醒；越高越防误触发。远场推荐 0.15。",
            5, 50, 100f, 2, ""
        );
        sbThreshold = pairThreshold.sb;

        pairScore = addSlider(
            tuneCard, "唤醒增益",
            "关键词加分权重（0.5~3.0）。越高越易匹配唤醒词；过高可能增加误触发。远场推荐 2.0。",
            5, 30, 10f, 1, ""
        );
        sbScore = pairScore.sb;

        pairMaxGain = addSlider(
            tuneCard, "远场增益",
            "软件自动增益上限（1.0x~10.0x）。放大远处微弱声音，1.0x 为关闭。远场推荐 6.0x。",
            10, 100, 10f, 1, "x"
        );
        sbMaxGain = pairMaxGain.sb;

        LinearLayout autoCdRow = makeLabelRow(
            tuneCard,
            "自动检测冷却",
            "开启后自动检测小爱同学释放麦克风，约 0.4 秒后立即恢复唤醒监听；关闭后可手动指定固定冷却时长。"
        );
        View acSpacer = new View(this);
        autoCdRow.addView(acSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        swAutoCooldown = new Switch(this);
        autoCdRow.addView(swAutoCooldown);

        boxManualCooldown = new LinearLayout(this);
        boxManualCooldown.setOrientation(LinearLayout.VERTICAL);
        tuneCard.addView(boxManualCooldown);

        pairCooldown = addSlider(
            boxManualCooldown, "冷却时间",
            "唤醒后暂停本应用监听的固定最短时间（1~15 秒），避免与正在收音的小爱抢麦克风。",
            1, 15, 1f, 0, " 秒"
        );
        sbCooldown = pairCooldown.sb;

        swAutoCooldown.setOnCheckedChangeListener((btn, isChecked) ->
            boxManualCooldown.setVisibility(isChecked ? View.GONE : View.VISIBLE));

        spAudioSource = addLabeledSpinner(
            tuneCard, "麦克风链路",
            "远场麦(CAMCORDER)适合客厅远距离；默认麦(MIC)通用；语音识别麦(VOICE_RECOGNITION)适合近距离。",
            AUDIO_SOURCES
        );

        LinearLayout fxRow = new LinearLayout(this);
        fxRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams fxLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        fxLp.topMargin = dp(10);
        tuneCard.addView(fxRow, fxLp);

        swNs = new Switch(this);
        swNs.setText("硬件降噪(NS)  ");
        swNs.setTextSize(13);
        fxRow.addView(swNs, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        swAec = new Switch(this);
        swAec.setText("回声消除(AEC)");
        swAec.setTextSize(13);
        fxRow.addView(swAec, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout vadRow = makeLabelRow(
            tuneCard,
            "静音节能(VAD)",
            "房间安静超 2 秒自动暂停神经网络推理以大幅降耗；检测到人声时会自动补送前 400ms 缓冲，不影响远场唤醒。"
        );
        View vadSpacer = new View(this);
        vadRow.addView(vadSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        swVad = new Switch(this);
        vadRow.addView(swVad);

        LinearLayout tuneBtnRow = new LinearLayout(this);
        tuneBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        tbLp.topMargin = dp(12);
        tuneCard.addView(tuneBtnRow, tbLp);

        Button btnSaveAll = makeButton("保存并生效", Color.parseColor("#2563EB"), Color.WHITE);
        btnSaveAll.setOnClickListener(v -> saveAndReloadAll());
        addWeightedBtn(tuneBtnRow, btnSaveAll, 0, 4);

        Button btnResetTune = makeButton("恢复默认", Color.parseColor("#64748B"), Color.WHITE);
        btnResetTune.setOnClickListener(v -> resetTuningDefaults());
        addWeightedBtn(tuneBtnRow, btnResetTune, 4, 0);

        // === RIGHT: CARD 6 - Permissions & Silent Mode ===
        LinearLayout permCard = makeCard(
            rightCol,
            "权限与静默运行",
            "系统要求麦克风后台服务必须绑定一个通知渠道。本应用已将常驻通知设为最低静默级别（不在状态栏显示图标）；如需彻底不显示通知，可点「通知管理」关闭对应通知分类。并在系统应用详情中开启「自启动」「后台弹出界面」「锁屏显示」与「省电策略：无限制」，同时关闭自带小爱的「语音唤醒」。"
        );
        tvPermInfo = new TextView(this);
        tvPermInfo.setTextSize(13);
        tvPermInfo.setTextColor(Color.parseColor("#334155"));
        permCard.addView(tvPermInfo);

        LinearLayout bootRow = makeLabelRow(
            permCard,
            "开机自启",
            "设备重启或更新后自动尝试恢复后台监听（需在系统「应用详情」中开启本应用的「自启动」权限；Android 14+ 若在开机阶段拦截后台启动麦克风，会弹出一次恢复提醒）。"
        );
        View bootSpacer = new View(this);
        bootRow.addView(bootSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        swAutoStartBoot = new Switch(this);
        swAutoStartBoot.setOnCheckedChangeListener((btn, isChecked) -> Prefs.setAutoStartBoot(this, isChecked));
        bootRow.addView(swAutoStartBoot);

        LinearLayout recentsRow = makeLabelRow(
            permCard,
            "从最近任务隐藏",
            "开启后退回桌面时本应用卡片不会出现在最近任务列表中，后台唤醒服务仍继续运行（注意：隐藏后无法使用多任务卡片加锁，请配合系统「自启动」与「无限制省电」保活）。"
        );
        View recentsSpacer = new View(this);
        recentsRow.addView(recentsSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        swExcludeRecents = new Switch(this);
        swExcludeRecents.setOnCheckedChangeListener((btn, isChecked) -> {
            Prefs.setExcludeFromRecents(this, isChecked);
            applyExcludeFromRecents(isChecked);
        });
        recentsRow.addView(swExcludeRecents);

        LinearLayout permRow1 = new LinearLayout(this);
        permRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp1 = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        prLp1.topMargin = dp(10);
        permCard.addView(permRow1, prLp1);

        Button btnReqPerm = makeButton("授予权限", Color.parseColor("#4F46E5"), Color.WHITE);
        btnReqPerm.setOnClickListener(v -> requestRuntimePermissions());
        addWeightedBtn(permRow1, btnReqPerm, 0, 4);

        Button btnBattery = makeButton("电池白名单", Color.parseColor("#0284C7"), Color.WHITE);
        btnBattery.setOnClickListener(v -> requestBatteryIgnore());
        addWeightedBtn(permRow1, btnBattery, 4, 0);

        LinearLayout permRow2 = new LinearLayout(this);
        permRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp2 = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        prLp2.topMargin = dp(8);
        permCard.addView(permRow2, prLp2);

        Button btnNotifSettings = makeButton("通知管理", Color.parseColor("#0D9488"), Color.WHITE);
        btnNotifSettings.setOnClickListener(v -> openNotificationSettings());
        addWeightedBtn(permRow2, btnNotifSettings, 0, 4);

        Button btnAppDetails = makeButton("应用详情", Color.parseColor("#475569"), Color.WHITE);
        btnAppDetails.setOnClickListener(v -> openAppDetails());
        addWeightedBtn(permRow2, btnAppDetails, 4, 0);

        setContentView(sv);
    }

    private void addWeightedBtn(LinearLayout row, Button btn, int leftDp, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftDp);
        lp.rightMargin = dp(rightDp);
        row.addView(btn, lp);
    }

    private LinearLayout makeLabelRow(LinearLayout parent, String label, String tooltipMsg) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = dp(8);
        parent.addView(row, lp);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(Color.parseColor("#334155"));
        row.addView(tv);

        if (tooltipMsg != null) {
            row.addView(makeTooltipIcon(label, tooltipMsg));
        }
        return row;
    }

    private Spinner addLabeledSpinner(LinearLayout parent, String label, String tooltipMsg, String[] options) {
        makeLabelRow(parent, label, tooltipMsg);
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, options
        );
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(adapter);
        parent.addView(sp);
        return sp;
    }

    private EditText addLabeledInput(LinearLayout parent, String label, String tooltipMsg, int inputType) {
        makeLabelRow(parent, label, tooltipMsg);
        EditText et = new EditText(this);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setTextSize(14);
        parent.addView(et);
        return et;
    }

    private static final class SliderPair {
        final SeekBar sb;
        final EditText etVal;
        final int min;
        final int max;
        final float scale;
        final int decimals;
        final boolean[] syncing = new boolean[] { false };

        SliderPair(SeekBar sb, EditText etVal, int min, int max, float scale, int decimals) {
            this.sb = sb;
            this.etVal = etVal;
            this.min = min;
            this.max = max;
            this.scale = scale;
            this.decimals = decimals;
        }

        String formatProgress(int prog) {
            int clamped = Math.max(min, Math.min(max, prog));
            if (decimals <= 0) {
                return String.valueOf(clamped);
            }
            return String.format(Locale.US, "%." + decimals + "f", clamped / scale);
        }

        void setProgressAndText(int prog) {
            int clamped = Math.max(min, Math.min(max, prog));
            syncing[0] = true;
            sb.setProgress(clamped);
            etVal.setText(formatProgress(clamped));
            syncing[0] = false;
        }

        void commitTextToSlider() {
            if (syncing[0]) return;
            syncing[0] = true;
            String raw = etVal.getText() != null ? etVal.getText().toString().trim() : "";
            int target = sb.getProgress();
            if (!raw.isEmpty()) {
                try {
                    float parsed = Float.parseFloat(raw);
                    if (!Float.isNaN(parsed) && !Float.isInfinite(parsed)) {
                        target = Math.round(parsed * scale);
                    }
                } catch (NumberFormatException ignored) {}
            }
            int clamped = Math.max(min, Math.min(max, target));
            sb.setProgress(clamped);
            String canonical = formatProgress(clamped);
            if (!canonical.equals(raw)) {
                etVal.setText(canonical);
            }
            syncing[0] = false;
        }
    }

    private SliderPair addSlider(LinearLayout parent, String label, String tooltipMsg, int min, int max, float scale, int decimals, String unit) {
        LinearLayout row = makeLabelRow(parent, label, tooltipMsg);
        View spacer = new View(this);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        EditText etVal = new EditText(this);
        etVal.setTextSize(13);
        etVal.setTypeface(null, Typeface.BOLD);
        etVal.setTextColor(Color.parseColor("#2563EB"));
        etVal.setGravity(Gravity.CENTER);
        etVal.setSingleLine(true);
        etVal.setImeOptions(EditorInfo.IME_ACTION_DONE);
        etVal.setSelectAllOnFocus(true);
        etVal.setInputType(decimals > 0
            ? (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL)
            : InputType.TYPE_CLASS_NUMBER);
        etVal.setPadding(dp(6), dp(2), dp(6), dp(2));
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(Color.parseColor("#F8FAFC"));
        boxBg.setCornerRadius(dp(6));
        boxBg.setStroke(dp(1), Color.parseColor("#CBD5E1"));
        etVal.setBackground(boxBg);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(dp(58), dp(28));
        row.addView(etVal, etLp);

        if (unit != null && !unit.isEmpty()) {
            TextView tvUnit = new TextView(this);
            tvUnit.setText(unit);
            tvUnit.setTextSize(12);
            tvUnit.setTypeface(null, Typeface.BOLD);
            tvUnit.setTextColor(Color.parseColor("#64748B"));
            tvUnit.setPadding(dp(4), 0, 0, 0);
            row.addView(tvUnit);
        }

        SeekBar sb = new SeekBar(this);
        sb.setMin(min);
        sb.setMax(max);
        SliderPair pair = new SliderPair(sb, etVal, min, max, scale, decimals);
        sliderPairs.add(pair);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!pair.syncing[0]) {
                    pair.syncing[0] = true;
                    etVal.setText(pair.formatProgress(progress));
                    if (etVal.hasFocus()) {
                        etVal.setSelection(etVal.getText().length());
                    }
                    pair.syncing[0] = false;
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        etVal.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (pair.syncing[0]) return;
                String raw = s != null ? s.toString().trim() : "";
                if (raw.isEmpty() || ".".equals(raw)) return;
                try {
                    float parsed = Float.parseFloat(raw);
                    if (!Float.isNaN(parsed) && !Float.isInfinite(parsed)) {
                        int clamped = Math.max(min, Math.min(max, Math.round(parsed * scale)));
                        pair.syncing[0] = true;
                        sb.setProgress(clamped);
                        pair.syncing[0] = false;
                    }
                } catch (NumberFormatException ignored) {}
            }
        });

        etVal.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                pair.commitTextToSlider();
            }
        });

        etVal.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                pair.commitTextToSlider();
                etVal.clearFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.hideSoftInputFromWindow(etVal.getWindowToken(), 0);
                }
                return true;
            }
            return false;
        });

        parent.addView(sb);
        return pair;
    }

    private void updateReplySubPanels(int mode) {
        boxSystemTone.setVisibility(mode == 0 ? View.VISIBLE : View.GONE);
        boxTtsOptions.setVisibility(mode == 1 ? View.VISIBLE : View.GONE);
        boxCustomAudio.setVisibility(mode == 2 ? View.VISIBLE : View.GONE);
        if (boxReplyVolumeSection != null) {
            boxReplyVolumeSection.setVisibility(mode == 3 ? View.GONE : View.VISIBLE);
        }
    }

    private void refreshSystemToneSpinner() {
        systemTones = SoundPlayer.getBuiltInSystemTones(this);
        ArrayAdapter<SoundPlayer.SystemToneOption> adapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, systemTones
        );
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spSystemTone.setAdapter(adapter);

        String saved = Prefs.getSystemToneUri(this);
        for (int i = 0; i < systemTones.size(); i++) {
            if (saved.equals(systemTones.get(i).uriOrPath)) {
                spSystemTone.setSelection(i);
                break;
            }
        }
    }

    private void refreshVoiceSpinner() {
        List<SoundPlayer.VoiceOption> voices = WakeService.availableVoices;
        if (voices == null || voices.size() <= 1) {
            if (localPreviewPlayer != null && localPreviewPlayer.getAvailableChineseVoices().size() > 1) {
                voices = localPreviewPlayer.getAvailableChineseVoices();
            }
        }
        if (voices == null || voices.isEmpty()) return;

        boolean same = cachedVoices.size() == voices.size();
        if (same) {
            for (int i = 0; i < voices.size(); i++) {
                if (!voices.get(i).name.equals(cachedVoices.get(i).name)) {
                    same = false;
                    break;
                }
            }
        }
        if (same) return;

        cachedVoices = new ArrayList<>(voices);
        ArrayAdapter<SoundPlayer.VoiceOption> adapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, cachedVoices
        );
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spTtsVoice.setAdapter(adapter);

        String saved = Prefs.getTtsVoiceName(this);
        for (int i = 0; i < cachedVoices.size(); i++) {
            if (saved.equals(cachedVoices.get(i).name)) {
                spTtsVoice.setSelection(i);
                break;
            }
        }
    }

    private void loadPrefsToUi() {
        spReplyMode.setSelection(Prefs.getReplyMode(this));
        updateReplySubPanels(Prefs.getReplyMode(this));
        refreshSystemToneSpinner();

        etReplyText.setText(Prefs.getReplyText(this));
        pairTtsRate.setProgressAndText(Math.round(Prefs.getTtsRate(this) * 100f));
        pairTtsPitch.setProgressAndText(Math.round(Prefs.getTtsPitch(this) * 100f));
        boolean followXiaoAi = Prefs.isFollowXiaoAiVolume(this);
        swFollowXiaoAiVol.setChecked(followXiaoAi);
        boxManualReplyVol.setVisibility(followXiaoAi ? View.GONE : View.VISIBLE);
        pairReplyVol.setProgressAndText(Math.round(Prefs.getReplyVolume(this) * 100f));
        swSimultaneous.setChecked(Prefs.isSimultaneousReply(this));

        String customName = Prefs.getCustomAudioName(this);
        boolean hasCustom = SoundPlayer.getCustomAudioFile(this).exists();
        tvCustomAudioInfo.setText(hasCustom
            ? "已导入：" + (customName.isEmpty() ? "custom_reply.audio" : customName)
            : "尚未导入音频文件");

        pairThreshold.setProgressAndText(Math.round(Prefs.getThreshold(this) * 100f));
        pairScore.setProgressAndText(Math.round(Prefs.getScore(this) * 10f));
        pairMaxGain.setProgressAndText(Math.round(Prefs.getMaxGain(this) * 10f));
        boolean autoCd = Prefs.isAutoCooldown(this);
        swAutoCooldown.setChecked(autoCd);
        boxManualCooldown.setVisibility(autoCd ? View.GONE : View.VISIBLE);
        pairCooldown.setProgressAndText(Prefs.getCooldownSec(this));
        spAudioSource.setSelection(Prefs.getAudioSource(this));
        swNs.setChecked(Prefs.isEnableNs(this));
        swAec.setChecked(Prefs.isEnableAec(this));
        swVad.setChecked(Prefs.isEnableVad(this));
        swAutoStartBoot.setChecked(Prefs.isAutoStartBoot(this));
        swExcludeRecents.setChecked(Prefs.isExcludeFromRecents(this));
        etKeywords.setText(Prefs.getKeywords(this));

        refreshVoiceSpinner();
    }

    private void savePrefsFromUi() {
        for (SliderPair pair : sliderPairs) {
            pair.commitTextToSlider();
        }
        Prefs.setReplyMode(this, spReplyMode.getSelectedItemPosition());
        int tIdx = spSystemTone.getSelectedItemPosition();
        if (tIdx >= 0 && tIdx < systemTones.size()) {
            Prefs.setSystemToneUri(this, systemTones.get(tIdx).uriOrPath);
            Prefs.setSystemToneName(this, systemTones.get(tIdx).label);
        }
        Prefs.setReplyText(this, etReplyText.getText().toString().trim());
        int vIdx = spTtsVoice.getSelectedItemPosition();
        if (vIdx >= 0 && vIdx < cachedVoices.size()) {
            Prefs.setTtsVoiceName(this, cachedVoices.get(vIdx).name);
        }
        Prefs.setTtsRate(this, sbTtsRate.getProgress() / 100f);
        Prefs.setTtsPitch(this, sbTtsPitch.getProgress() / 100f);
        Prefs.setFollowXiaoAiVolume(this, swFollowXiaoAiVol.isChecked());
        Prefs.setReplyVolume(this, sbReplyVol.getProgress() / 100f);
        Prefs.setSimultaneousReply(this, swSimultaneous.isChecked());

        Prefs.setThreshold(this, sbThreshold.getProgress() / 100f);
        Prefs.setScore(this, sbScore.getProgress() / 10f);
        Prefs.setMaxGain(this, sbMaxGain.getProgress() / 10f);
        Prefs.setAutoCooldown(this, swAutoCooldown.isChecked());
        Prefs.setCooldownSec(this, sbCooldown.getProgress());
        Prefs.setAudioSource(this, spAudioSource.getSelectedItemPosition());
        Prefs.setEnableNs(this, swNs.isChecked());
        Prefs.setEnableAec(this, swAec.isChecked());
        Prefs.setEnableVad(this, swVad.isChecked());
        Prefs.setKeywords(this, etKeywords.getText().toString().trim());
    }

    private void saveAndReloadAll() {
        savePrefsFromUi();
        if (hasRecordPermission()) {
            Prefs.setEnabled(this, true);
            startWakeService(WakeService.ACTION_RELOAD);
            Toast.makeText(this, "已保存并重启监听", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "已保存，请先授予录音权限", Toast.LENGTH_SHORT).show();
        }
    }

    private void resetKeywordsDefault() {
        Prefs.setKeywords(this, Prefs.DEFAULT_KEYWORDS);
        etKeywords.setText(Prefs.DEFAULT_KEYWORDS);
        if (hasRecordPermission()) {
            Prefs.setEnabled(this, true);
            startWakeService(WakeService.ACTION_RELOAD);
        }
        Toast.makeText(this, "唤醒词已恢复默认（小爱同学）", Toast.LENGTH_SHORT).show();
    }

    private void resetTuningDefaults() {
        Prefs.setThreshold(this, Prefs.DEFAULT_THRESHOLD);
        Prefs.setScore(this, Prefs.DEFAULT_SCORE);
        Prefs.setMaxGain(this, Prefs.DEFAULT_MAX_GAIN);
        Prefs.setAutoCooldown(this, true);
        Prefs.setCooldownSec(this, Prefs.DEFAULT_COOLDOWN_SEC);
        Prefs.setAudioSource(this, Prefs.DEFAULT_AUDIO_SOURCE);
        Prefs.setEnableNs(this, true);
        Prefs.setEnableAec(this, true);
        Prefs.setEnableVad(this, true);
        loadPrefsToUi();
        if (hasRecordPermission()) {
            Prefs.setEnabled(this, true);
            startWakeService(WakeService.ACTION_RELOAD);
        }
        Toast.makeText(this, "已恢复远场默认参数", Toast.LENGTH_SHORT).show();
    }

    private void previewCurrentReply() {
        savePrefsFromUi();
        if (WakeService.isRunning) {
            startWakeService(WakeService.ACTION_PREVIEW_REPLY);
        } else if (localPreviewPlayer != null) {
            localPreviewPlayer.syncTtsCache(true);
            localPreviewPlayer.previewReplyAsync();
        }
    }

    private void pickSystemRingtone() {
        Intent i = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "选择系统提示音");
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true);
        String cur = Prefs.getSystemToneUri(this);
        if (cur.startsWith("content://")) {
            i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(cur));
        }
        startActivityForResult(i, REQ_PICK_RINGTONE);
    }

    private void pickCustomAudio() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        startActivityForResult(i, REQ_PICK_AUDIO);
    }

    private void refreshStatus() {
        boolean running = WakeService.isRunning;
        boolean paused = WakeService.isPaused;
        if (!running) {
            stylePill(tvTopBadge, Color.parseColor("#FEE2E2"), Color.parseColor("#991B1B"));
            tvTopBadge.setText("已停止");
            tvStatus.setText("服务已停止");
            tvStatus.setTextColor(Color.parseColor("#DC2626"));
            btnToggle.setText("启动监听");
            btnPause.setEnabled(false);
        } else if (paused) {
            stylePill(tvTopBadge, Color.parseColor("#FEF3C7"), Color.parseColor("#92400E"));
            tvTopBadge.setText("已暂停");
            tvStatus.setText("监听已暂停");
            tvStatus.setTextColor(Color.parseColor("#D97706"));
            btnToggle.setText("停止监听");
            btnPause.setEnabled(true);
            btnPause.setText("恢复监听");
        } else {
            stylePill(tvTopBadge, Color.parseColor("#DCFCE7"), Color.parseColor("#166534"));
            tvTopBadge.setText("监听中");
            tvStatus.setText("正在离线监听");
            tvStatus.setTextColor(Color.parseColor("#059669"));
            btnToggle.setText("停止监听");
            btnPause.setEnabled(true);
            btnPause.setText("暂停");
        }

        String vadTag = !running ? "-" : (paused ? "已暂停" : (WakeService.vadSleeping ? "节能待机" : "识别中"));
        tvTelemetry.setText(
            "麦源: " + WakeService.activeSourceLabel
                + "  |  模式: " + vadTag
                + "  |  降噪: " + (WakeService.nsActive ? "开" : "关")
                + "  |  回声消除: " + (WakeService.aecActive ? "开" : "关")
                + "  |  增益: x" + String.format(Locale.US, "%.2f", WakeService.lastGain)
                + "  |  推理: " + WakeService.lastInferMs + "ms"
        );
        pbLevel.setProgress(WakeService.lastLevel);
        tvLastTrigger.setText("最近唤醒：" + WakeService.lastTriggerText + "（" + WakeService.lastTriggerTime + "）");
        if (WakeService.lastError != null && !WakeService.lastError.isEmpty()) {
            tvError.setVisibility(View.VISIBLE);
            tvError.setText(WakeService.lastError);
        } else {
            tvError.setVisibility(View.GONE);
        }
    }

    private void refreshHistory() {
        List<String> items = Prefs.getHistory(this);
        if (items.isEmpty()) {
            tvHistory.setText("暂无唤醒记录");
            return;
        }
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(10, items.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append('\n');
            sb.append(items.get(i));
        }
        tvHistory.setText(sb.toString());
    }

    private void refreshPermInfo() {
        boolean rec = hasRecordPermission();
        boolean notif = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean batteryIgnored = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        boolean overlay = Settings.canDrawOverlays(this);
        tvPermInfo.setText(
            (rec ? "✅" : "⚠️") + " 录音   "
                + (notif ? "✅" : "⚠️") + " 通知   "
                + (batteryIgnored ? "✅" : "⚠️") + " 电池白名单   "
                + (overlay ? "✅" : "⚠️") + " 悬浮窗"
        );
    }

    private boolean hasRecordPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestRuntimePermissions() {
        List<String> req = new ArrayList<>();
        if (!hasRecordPermission()) {
            req.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!req.isEmpty()) {
            requestPermissions(req.toArray(new String[0]), REQ_PERMS);
        } else {
            Toast.makeText(this, "录音和通知权限均已授予", Toast.LENGTH_SHORT).show();
        }
    }

    private void requestMissingPermissionsAndAutoStart() {
        if (!hasRecordPermission()) {
            requestRuntimePermissions();
        } else if (Prefs.isEnabled(this) && !WakeService.isRunning) {
            startWakeService(WakeService.ACTION_START);
        }
    }

    private void startWakeService(String action) {
        Intent intent = new Intent(this, WakeService.class);
        intent.setAction(action);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    private void toggleService() {
        if (WakeService.isRunning) {
            Prefs.setEnabled(this, false);
            startWakeService(WakeService.ACTION_STOP);
        } else {
            if (!hasRecordPermission()) {
                requestRuntimePermissions();
                return;
            }
            Prefs.setEnabled(this, true);
            startWakeService(WakeService.ACTION_START);
        }
    }

    private void togglePause() {
        if (WakeService.isRunning) {
            startWakeService(WakeService.ACTION_TOGGLE_PAUSE);
        }
    }

    private void testWakeNow() {
        if (WakeService.isRunning) {
            startWakeService(WakeService.ACTION_TEST_WAKE);
        } else {
            try {
                Intent assist = new Intent(Intent.ACTION_ASSIST);
                assist.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(assist);
            } catch (Throwable t) {
                Toast.makeText(this, "唤起失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void requestBatteryIgnore() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            openAppDetails();
        }
    }

    private void applyExcludeFromRecents(boolean exclude) {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            for (ActivityManager.AppTask task : am.getAppTasks()) {
                task.setExcludeFromRecents(exclude);
            }
        } catch (Throwable t) {
            Log.w(WakeService.TAG, "applyExcludeFromRecents failed: " + t.getMessage());
        }
    }

    private void openNotificationSettings() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent i = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                i.putExtra(Settings.EXTRA_CHANNEL_ID, WakeService.CHANNEL_ID);
                startActivity(i);
                return;
            }
        } catch (Throwable ignored) {}
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Throwable t) {
            openAppDetails();
        }
    }

    private void openAppDetails() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        i.setData(Uri.parse("package:" + getPackageName()));
        startActivity(i);
    }
}
