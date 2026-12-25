package com.solarremote.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.ConsumerIrManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public class MainActivity extends Activity {

    private static final String PREFS = "solar_remote_prefs";
    private static final int MODE_NEC_LSB = 0; // addr(8) + ~addr + cmd(8) + ~cmd, LSB-first
    private static final int MODE_RAW_MSB = 1; // 32-bit raw hex, MSB-first (e.g. 0x01FE807F)

    private static final String[] KEYS = {
            "ON", "OFF", "FULL", "HALF", "PLUS", "MINUS", "MODE", "AUTO", "H3", "H5", "H8"
    };
    private static final String[] LABELS = {
            "ON", "OFF", "100% (☀)", "50% (◐)", "+", "−", "M", "AUTO", "3H", "5H", "8H"
    };

    private static final int[] COMMON_ADDRS = {
            0x00, 0x80, 0x01, 0x40, 0x20, 0x02, 0x04, 0x08, 0x10, 0x03, 0x07, 0x0F, 0x18, 0x30, 0xFE, 0xFF
    };

    private static class Profile {
        String name;
        int mode;
        int addr; // for NEC LSB
        long[] codes; // 11 items matching KEYS

        Profile(String name, int mode, int addr, long[] codes) {
            this.name = name;
            this.mode = mode;
            this.addr = addr;
            this.codes = codes;
        }
    }

    private ConsumerIrManager irManager;
    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable scanRunnable;
    private boolean isScanning = false;

    private TextView profileTitle;
    private TextView statusText;
    private View ledDot;

    private Profile[] profiles;
    private int currentProfile = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window w = getWindow();
        if (w != null) {
            w.setStatusBarColor(Color.parseColor("#141416"));
            w.setNavigationBarColor(Color.parseColor("#141416"));
        }

        irManager = (ConsumerIrManager) getSystemService(Context.CONSUMER_IR_SERVICE);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        initProfiles();
        currentProfile = prefs.getInt("saved_profile", 0);
        if (currentProfile < 0 || currentProfile >= profiles.length) {
            currentProfile = 0;
        }

        setContentView(buildUI());
        refreshHeader();
    }

    private void initProfiles() {
        long[] defaultCmds = {
                0x45, 0x47, 0x44, 0x40, 0x15, 0x07, 0x46, 0x43, 0x0C, 0x18, 0x5E
        };
        long[] altCmds = {
                0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A
        };

        int customMode = prefs.getInt("custom_mode", MODE_NEC_LSB);
        int customAddr = prefs.getInt("custom_addr", 0x00);
        long[] customCodes = new long[KEYS.length];
        for (int i = 0; i < KEYS.length; i++) {
            customCodes[i] = prefs.getLong("custom_cmd_" + KEYS[i], defaultCmds[i]);
        }

        profiles = new Profile[]{
                new Profile("Mẫu 1 (0x00)", MODE_NEC_LSB, 0x00, defaultCmds.clone()),
                new Profile("Mẫu 2 (0x80)", MODE_NEC_LSB, 0x80, altCmds.clone()),
                new Profile("Mẫu 3 (0x01)", MODE_NEC_LSB, 0x01, altCmds.clone()),
                new Profile("Mẫu 4 (0x40)", MODE_NEC_LSB, 0x40, defaultCmds.clone()),
                new Profile("Mẫu 5 (0x20)", MODE_NEC_LSB, 0x20, defaultCmds.clone()),
                new Profile("Tùy chỉnh (Đã lưu)", customMode, customAddr, customCodes)
        };
    }

    private View buildUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#141416"));
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(14));

        // Top bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        TextView btnScanTop = makeTopIcon("Quét");
        btnScanTop.setOnClickListener(v -> showScanDialog());

        profileTitle = new TextView(this);
        profileTitle.setTextColor(Color.WHITE);
        profileTitle.setTextSize(17);
        profileTitle.setTypeface(null, Typeface.BOLD);
        profileTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        profileTitle.setLayoutParams(titleLp);

        TextView btnEditTop = makeTopIcon("Hex");
        btnEditTop.setOnClickListener(v -> showEditHexDialog());

        topBar.addView(btnScanTop);
        topBar.addView(profileTitle);
        topBar.addView(btnEditTop);
        root.addView(topBar);

        // Status line
        statusText = new TextView(this);
        statusText.setTextSize(12);
        statusText.setTextColor(Color.parseColor("#A0A5B1"));
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(dp(8), dp(2), dp(8), dp(10));
        root.addView(statusText);

        // Scrollable body
        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(scrollLp);
        scroll.setFillViewport(true);

        LinearLayout centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER);

        TextView btnPrev = makeNavArrow("‹");
        btnPrev.setOnClickListener(v -> switchProfile(-1));

        LinearLayout card = buildRemoteCard();

        TextView btnNext = makeNavArrow("›");
        btnNext.setOnClickListener(v -> switchProfile(1));

        centerRow.addView(btnPrev);
        centerRow.addView(card);
        centerRow.addView(btnNext);

        scroll.addView(centerRow);
        root.addView(scroll);

        // Bottom actions (ad-free utility strip)
        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER);
        bottomRow.setPadding(0, dp(12), 0, dp(4));

        TextView scanChip = makeChip("Quét mã tự động");
        scanChip.setOnClickListener(v -> showScanDialog());
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        c1.setMargins(0, 0, dp(6), 0);
        scanChip.setLayoutParams(c1);

        TextView hexChip = makeChip("Sửa / Nhập Hex");
        hexChip.setOnClickListener(v -> showEditHexDialog());
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        c2.setMargins(dp(6), 0, 0, 0);
        hexChip.setLayoutParams(c2);

        bottomRow.addView(scanChip);
        bottomRow.addView(hexChip);
        root.addView(bottomRow);

        TextView tip = new TextView(this);
        tip.setText("Chĩa đỉnh máy Redmi Note 14 thẳng vào mắt nhận IN1");
        tip.setTextColor(Color.parseColor("#6D7280"));
        tip.setTextSize(11);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, dp(4), 0, 0);
        root.addView(tip);

        return root;
    }

    private LinearLayout buildRemoteCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        int cardW = Math.min(dp(250), getResources().getDisplayMetrics().widthPixels - dp(104));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(dp(6), dp(8), dp(6), dp(8));
        card.setLayoutParams(cardLp);
        card.setPadding(dp(20), dp(22), dp(20), dp(24));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#F5F6F8"));
        cardBg.setCornerRadius(dp(34));
        card.setBackground(cardBg);

        // Red indicator LED row
        LinearLayout ledRow = new LinearLayout(this);
        ledRow.setOrientation(LinearLayout.HORIZONTAL);
        ledRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ledRow.setPadding(dp(8), 0, 0, dp(18));

        ledDot = new View(this);
        ledDot.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        GradientDrawable ledBg = new GradientDrawable();
        ledBg.setShape(GradientDrawable.OVAL);
        ledBg.setColor(Color.parseColor("#F04438"));
        ledDot.setBackground(ledBg);
        ledRow.addView(ledDot);
        card.addView(ledRow);

        // Row ON / OFF
        LinearLayout onOffRow = new LinearLayout(this);
        onOffRow.setOrientation(LinearLayout.HORIZONTAL);
        onOffRow.setGravity(Gravity.CENTER_VERTICAL);
        onOffRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        onOffRow.setPadding(dp(4), 0, dp(4), dp(22));

        onOffRow.addView(makeRoundBtn("ON", "ON", dp(58), "#2E74E6", 13));
        View sp1 = new View(this);
        sp1.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        onOffRow.addView(sp1);
        onOffRow.addView(makeRoundBtn("OFF", "OFF", dp(58), "#2E74E6", 13));
        card.addView(onOffRow);

        // Circular D-Pad
        int dialSize = Math.min(dp(186), cardW - dp(40));
        FrameLayout dial = new FrameLayout(this);
        LinearLayout.LayoutParams dialLp = new LinearLayout.LayoutParams(dialSize, dialSize);
        dialLp.setMargins(0, 0, 0, dp(24));
        dial.setLayoutParams(dialLp);

        GradientDrawable dialBg = new GradientDrawable();
        dialBg.setShape(GradientDrawable.OVAL);
        dialBg.setColor(Color.parseColor("#2E74E6"));
        dialBg.setStroke(dp(2), Color.parseColor("#225FC2"));
        dial.setBackground(dialBg);

        int segSize = dp(48);
        TextView btnFull = makeTransparentBtn("☀", "FULL", 22);
        FrameLayout.LayoutParams lpFull = new FrameLayout.LayoutParams(segSize, segSize);
        lpFull.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lpFull.topMargin = dp(6);
        dial.addView(btnFull, lpFull);

        TextView btnHalf = makeTransparentBtn("◐", "HALF", 21);
        FrameLayout.LayoutParams lpHalf = new FrameLayout.LayoutParams(segSize, segSize);
        lpHalf.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lpHalf.bottomMargin = dp(6);
        dial.addView(btnHalf, lpHalf);

        TextView btnPlus = makeTransparentBtn("+", "PLUS", 22);
        FrameLayout.LayoutParams lpPlus = new FrameLayout.LayoutParams(segSize, segSize);
        lpPlus.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        lpPlus.leftMargin = dp(6);
        dial.addView(btnPlus, lpPlus);

        TextView btnMinus = makeTransparentBtn("−", "MINUS", 24);
        FrameLayout.LayoutParams lpMinus = new FrameLayout.LayoutParams(segSize, segSize);
        lpMinus.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        lpMinus.rightMargin = dp(6);
        dial.addView(btnMinus, lpMinus);

        int centerSize = dp(66);
        TextView btnMode = makeRoundBtn("M", "MODE", centerSize, "#2A6AD6", 19);
        GradientDrawable mBg = (GradientDrawable) btnMode.getBackground();
        mBg.setStroke(dp(2), Color.parseColor("#1D52AA"));
        FrameLayout.LayoutParams lpMode = new FrameLayout.LayoutParams(centerSize, centerSize);
        lpMode.gravity = Gravity.CENTER;
        dial.addView(btnMode, lpMode);

        card.addView(dial);

        // AUTO pill
        TextView btnAuto = makePillBtn("AUTO", "AUTO", dp(50), "#2E74E6", 16);
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        autoLp.setMargins(dp(4), 0, dp(4), dp(20));
        card.addView(btnAuto, autoLp);

        // 3H / 5H row
        LinearLayout hRow = new LinearLayout(this);
        hRow.setOrientation(LinearLayout.HORIZONTAL);
        hRow.setGravity(Gravity.CENTER_VERTICAL);
        hRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hRow.setPadding(dp(4), 0, dp(4), dp(14));

        hRow.addView(makeRoundBtn("3H", "H3", dp(58), "#2E74E6", 14));
        View sp2 = new View(this);
        sp2.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        hRow.addView(sp2);
        hRow.addView(makeRoundBtn("5H", "H5", dp(58), "#2E74E6", 14));
        card.addView(hRow);

        // 8H center
        TextView btn8h = makeRoundBtn("8H", "H8", dp(58), "#2E74E6", 14);
        LinearLayout.LayoutParams h8Lp = new LinearLayout.LayoutParams(dp(58), dp(58));
        h8Lp.setMargins(0, 0, 0, dp(16));
        card.addView(btn8h, h8Lp);

        // Subtle chin line
        View divider = new View(this);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        divider.setBackgroundColor(Color.parseColor("#E3E6EC"));
        card.addView(divider);

        return card;
    }

    private TextView makeTopIcon(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#78A9FF"));
        tv.setTextSize(14);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#23252B"));
        bg.setCornerRadius(dp(14));
        tv.setBackground(bg);
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private TextView makeNavArrow(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#9DA3B0"));
        tv.setTextSize(34);
        tv.setGravity(Gravity.CENTER);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(80)));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private TextView makeChip(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#262930"));
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), Color.parseColor("#3B404C"));
        tv.setBackground(bg);
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private TextView makeRoundBtn(String label, final String key, int sizePx, String colorHex, int textSp) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(textSp);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor(colorHex));
        btn.setBackground(bg);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(v -> {
            animatePress(v);
            sendKey(key);
        });
        return btn;
    }

    private TextView makePillBtn(String label, final String key, int heightPx, String colorHex, int textSp) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(textSp);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(colorHex));
        bg.setCornerRadius(heightPx / 2f);
        btn.setBackground(bg);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(v -> {
            animatePress(v);
            sendKey(key);
        });
        return btn;
    }

    private TextView makeTransparentBtn(String label, final String key, int textSp) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(textSp);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(v -> {
            animatePress(v);
            sendKey(key);
        });
        return btn;
    }

    private void animatePress(View v) {
        v.setAlpha(0.7f);
        v.postDelayed(() -> v.setAlpha(1f), 110);
    }

    private void flashLed() {
        GradientDrawable d = (GradientDrawable) ledDot.getBackground();
        d.setColor(Color.parseColor("#FF9990"));
        ledDot.setScaleX(1.18f);
        ledDot.setScaleY(1.18f);
        handler.postDelayed(() -> {
            d.setColor(Color.parseColor("#F04438"));
            ledDot.setScaleX(1f);
            ledDot.setScaleY(1f);
        }, 120);
    }

    private void vibrateShort() {
        try {
            Vibrator v;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                v = (vm != null) ? vm.getDefaultVibrator() : null;
            } else {
                v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (v != null && v.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    v.vibrate(25);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void switchProfile(int delta) {
        currentProfile = (currentProfile + delta + profiles.length) % profiles.length;
        prefs.edit().putInt("saved_profile", currentProfile).apply();
        refreshHeader();
    }

    private void refreshHeader() {
        Profile p = profiles[currentProfile];
        profileTitle.setText(p.name + " (" + (currentProfile + 1) + "/" + profiles.length + ")");
        if (irManager == null || !irManager.hasIrEmitter()) {
            statusText.setText("Cảnh báo: Máy không có mắt phát hồng ngoại (IR)");
            statusText.setTextColor(Color.parseColor("#F97066"));
        } else {
            String modeLabel = (p.mode == MODE_NEC_LSB)
                    ? String.format(Locale.US, "NEC 8-bit | Addr: 0x%02X", p.addr)
                    : "RAW 32-bit MSB";
            statusText.setText(modeLabel + " | Sẵn sàng");
            statusText.setTextColor(Color.parseColor("#A0A5B1"));
        }
    }

    private void sendKey(String key) {
        int idx = keyIndex(key);
        if (idx < 0) return;
        Profile p = profiles[currentProfile];
        if (p.mode == MODE_NEC_LSB) {
            int cmd = (int) (p.codes[idx] & 0xFF);
            transmitNecLsb(p.addr, cmd, key);
        } else {
            transmitNecRawMsb(p.codes[idx], key);
        }
    }

    private int keyIndex(String key) {
        for (int i = 0; i < KEYS.length; i++) {
            if (KEYS[i].equals(key)) return i;
        }
        return -1;
    }

    private void transmitNecLsb(int addr, int cmd, String label) {
        int b0 = addr & 0xFF;
        int b1 = (~b0) & 0xFF;
        int b2 = cmd & 0xFF;
        int b3 = (~b2) & 0xFF;
        int[] bytes = {b0, b1, b2, b3};
        int[] pattern = new int[67];
        int i = 0;
        pattern[i++] = 9000;
        pattern[i++] = 4500;
        for (int b : bytes) {
            for (int bit = 0; bit < 8; bit++) {
                pattern[i++] = 560;
                pattern[i++] = (((b >> bit) & 1) == 1) ? 1690 : 560;
            }
        }
        pattern[i] = 560;

        transmitPattern(pattern, String.format(Locale.US, "%s → Addr 0x%02X, Cmd 0x%02X", label, b0, b2));
    }

    private void transmitNecRawMsb(long raw32, String label) {
        int[] pattern = new int[67];
        int i = 0;
        pattern[i++] = 9000;
        pattern[i++] = 4500;
        for (int bit = 31; bit >= 0; bit--) {
            pattern[i++] = 560;
            pattern[i++] = (((raw32 >> bit) & 1L) == 1L) ? 1690 : 560;
        }
        pattern[i] = 560;

        transmitPattern(pattern, String.format(Locale.US, "%s → RAW 0x%08X", label, raw32 & 0xFFFFFFFFL));
    }

    private void transmitPattern(int[] pattern, String info) {
        flashLed();
        vibrateShort();
        if (irManager == null || !irManager.hasIrEmitter()) {
            statusText.setText("Không có IR: " + info);
            return;
        }
        try {
            irManager.transmit(38000, pattern);
            statusText.setText("Đã gửi: " + info);
            statusText.setTextColor(Color.parseColor("#6CE9A6"));
        } catch (Exception e) {
            statusText.setText("Lỗi phát IR: " + e.getMessage());
            statusText.setTextColor(Color.parseColor("#F97066"));
        }
    }

    private void showScanDialog() {
        stopScan();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView desc = new TextView(this);
        desc.setText("Quét lệnh NEC từ 0x00 đến 0xFF trên 1 địa chỉ (tự phát mỗi 550ms). Thấy đèn chớp/bật/tắt thì bấm DỪNG rồi lưu vào nút tương ứng.");
        desc.setTextSize(13);
        box.addView(desc);

        TextView lblAddr = new TextView(this);
        lblAddr.setText("\nĐịa chỉ NEC (Hex 00–FF, vd: 00, 80, 01, 40, 20):");
        box.addView(lblAddr);

        final EditText etAddr = new EditText(this);
        etAddr.setText(String.format(Locale.US, "%02X", profiles[currentProfile].addr));
        etAddr.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        box.addView(etAddr);

        final TextView liveInfo = new TextView(this);
        liveInfo.setText("Đang chờ quét...");
        liveInfo.setTextSize(15);
        liveInfo.setTypeface(null, Typeface.BOLD);
        liveInfo.setPadding(0, dp(10), 0, dp(8));
        box.addView(liveInfo);

        final int[] curCmd = {0x00};
        final int[] curAddrIdx = {0};

        LinearLayout rowControls = new LinearLayout(this);
        rowControls.setOrientation(LinearLayout.HORIZONTAL);
        rowControls.setGravity(Gravity.CENTER);

        final TextView btnStepPrev = makeChip("-1");
        final TextView btnAutoCmd = makeChip("Chạy 00→FF");
        final TextView btnStepNext = makeChip("+1");

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(dp(56), dp(40));
        lp1.setMargins(0, 0, dp(6), 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(dp(56), dp(40));
        lp3.setMargins(dp(6), 0, 0, 0);

        rowControls.addView(btnStepPrev, lp1);
        rowControls.addView(btnAutoCmd, lp2);
        rowControls.addView(btnStepNext, lp3);
        box.addView(rowControls);

        final TextView btnNextAddr = makeChip("Đổi nhanh địa chỉ phổ biến tiếp theo");
        LinearLayout.LayoutParams naLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        naLp.setMargins(0, dp(8), 0, dp(6));
        box.addView(btnNextAddr, naLp);

        final TextView btnSaveToKey = makeChip("Lưu mã vừa chớp vào nút...");
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        svLp.setMargins(0, dp(4), 0, 0);
        box.addView(btnSaveToKey, svLp);

        Runnable sendCurrent = () -> {
            long parsed = parseHex(etAddr.getText().toString());
            int addr = (parsed >= 0) ? (int) (parsed & 0xFF) : 0x00;
            liveInfo.setText(String.format(Locale.US, "Đang gửi: Addr 0x%02X | Cmd 0x%02X", addr, curCmd[0]));
            transmitNecLsb(addr, curCmd[0], "SCAN");
        };

        btnStepPrev.setOnClickListener(v -> {
            stopScan();
            btnAutoCmd.setText("Chạy 00→FF");
            curCmd[0] = (curCmd[0] - 1 + 256) & 0xFF;
            sendCurrent.run();
        });

        btnStepNext.setOnClickListener(v -> {
            stopScan();
            btnAutoCmd.setText("Chạy 00→FF");
            curCmd[0] = (curCmd[0] + 1) & 0xFF;
            sendCurrent.run();
        });

        btnNextAddr.setOnClickListener(v -> {
            stopScan();
            btnAutoCmd.setText("Chạy 00→FF");
            curAddrIdx[0] = (curAddrIdx[0] + 1) % COMMON_ADDRS.length;
            etAddr.setText(String.format(Locale.US, "%02X", COMMON_ADDRS[curAddrIdx[0]]));
            curCmd[0] = 0x00;
            sendCurrent.run();
        });

        btnAutoCmd.setOnClickListener(v -> {
            if (isScanning) {
                stopScan();
                btnAutoCmd.setText("Chạy 00→FF");
            } else {
                isScanning = true;
                btnAutoCmd.setText("DỪNG");
                scanRunnable = new Runnable() {
                    @Override
                    public void run() {
                        if (!isScanning) return;
                        sendCurrent.run();
                        curCmd[0] = (curCmd[0] + 1) & 0xFF;
                        handler.postDelayed(this, 550);
                    }
                };
                handler.post(scanRunnable);
            }
        });

        btnSaveToKey.setOnClickListener(v -> {
            stopScan();
            btnAutoCmd.setText("Chạy 00→FF");
            long parsed = parseHex(etAddr.getText().toString());
            final int addrToSave = (parsed >= 0) ? (int) (parsed & 0xFF) : 0x00;
            final int cmdToSave = curCmd[0];

            new AlertDialog.Builder(this)
                    .setTitle(String.format(Locale.US, "Gán 0x%02X / 0x%02X cho nút:", addrToSave, cmdToSave))
                    .setItems(LABELS, (d, which) -> {
                        saveCustomKey(MODE_NEC_LSB, addrToSave, KEYS[which], cmdToSave);
                        Toast.makeText(this, "Đã lưu vào nút " + LABELS[which], Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Đóng", null)
                    .show();
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Quét mã đèn tự động")
                .setView(box)
                .setNegativeButton("Đóng", (d, w) -> stopScan())
                .create();
        dialog.setOnDismissListener(d -> stopScan());
        dialog.show();
    }

    private void showEditHexDialog() {
        Profile p = profiles[currentProfile];
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView hint = new TextView(this);
        hint.setText("• NEC 8-bit: nhập Addr 2 ký tự (vd 00) và Cmd 2 ký tự (vd 45).\n• Hoặc nếu nhập mã RAW 8 ký tự (vd 01FE807F) thì chọn chế độ RAW MSB.");
        hint.setTextSize(12);
        box.addView(hint);

        final int[] editMode = {p.mode};
        final TextView modeBtn = makeChip(
                editMode[0] == MODE_NEC_LSB ? "Chế độ: NEC 8-bit (LSB)" : "Chế độ: RAW 32-bit (MSB)");
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        mbLp.setMargins(0, dp(10), 0, dp(10));
        box.addView(modeBtn, mbLp);

        TextView addrLbl = new TextView(this);
        addrLbl.setText("Địa chỉ (chỉ dùng cho NEC 8-bit, vd 00, 80, 01):");
        box.addView(addrLbl);

        final EditText etAddr = new EditText(this);
        etAddr.setText(String.format(Locale.US, "%02X", p.addr));
        etAddr.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        box.addView(etAddr);

        final EditText[] etCodes = new EditText[KEYS.length];
        for (int i = 0; i < KEYS.length; i++) {
            TextView lbl = new TextView(this);
            lbl.setText(LABELS[i]);
            lbl.setPadding(0, dp(6), 0, 0);
            box.addView(lbl);

            EditText et = new EditText(this);
            et.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            if (p.mode == MODE_NEC_LSB) {
                et.setText(String.format(Locale.US, "%02X", p.codes[i] & 0xFF));
            } else {
                et.setText(String.format(Locale.US, "%08X", p.codes[i] & 0xFFFFFFFFL));
            }
            etCodes[i] = et;
            box.addView(et);
        }

        modeBtn.setOnClickListener(v -> {
            editMode[0] = (editMode[0] == MODE_NEC_LSB) ? MODE_RAW_MSB : MODE_NEC_LSB;
            modeBtn.setText(editMode[0] == MODE_NEC_LSB
                    ? "Chế độ: NEC 8-bit (LSB)" : "Chế độ: RAW 32-bit (MSB)");
        });

        sv.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("Sửa & lưu vào Tùy chỉnh")
                .setView(sv)
                .setPositiveButton("Lưu", (d, w) -> {
                    long parsedAddr = parseHex(etAddr.getText().toString());
                    int addrVal = (parsedAddr >= 0) ? (int) (parsedAddr & 0xFF) : 0x00;
                    SharedPreferences.Editor ed = prefs.edit();
                    ed.putInt("custom_mode", editMode[0]);
                    ed.putInt("custom_addr", addrVal);

                    Profile custom = profiles[profiles.length - 1];
                    custom.mode = editMode[0];
                    custom.addr = addrVal;

                    for (int i = 0; i < KEYS.length; i++) {
                        long v = parseHex(etCodes[i].getText().toString());
                        if (v >= 0) {
                            custom.codes[i] = v;
                            ed.putLong("custom_cmd_" + KEYS[i], v);
                        }
                    }
                    currentProfile = profiles.length - 1;
                    ed.putInt("saved_profile", currentProfile);
                    ed.apply();
                    refreshHeader();
                    Toast.makeText(this, "Đã lưu vào mục Tùy chỉnh!", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void saveCustomKey(int mode, int addr, String key, long val) {
        int idx = keyIndex(key);
        if (idx < 0) return;
        Profile custom = profiles[profiles.length - 1];
        custom.mode = mode;
        custom.addr = addr;
        custom.codes[idx] = val;

        prefs.edit()
                .putInt("custom_mode", mode)
                .putInt("custom_addr", addr)
                .putLong("custom_cmd_" + key, val)
                .putInt("saved_profile", profiles.length - 1)
                .apply();
        currentProfile = profiles.length - 1;
        refreshHeader();
    }

    private void stopScan() {
        isScanning = false;
        if (scanRunnable != null) {
            handler.removeCallbacks(scanRunnable);
            scanRunnable = null;
        }
    }

    private long parseHex(String input) {
        if (input == null) return -1L;
        String clean = input.trim().replace(" ", "");
        if (clean.startsWith("0x") || clean.startsWith("0X")) {
            clean = clean.substring(2);
        }
        if (clean.isEmpty()) return -1L;
        try {
            return Long.parseLong(clean, 16);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopScan();
        handler.removeCallbacksAndMessages(null);
    }
}
