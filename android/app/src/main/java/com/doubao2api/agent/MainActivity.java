package com.doubao2api.agent;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.util.Linkify;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 主界面：模仿 Workbuddy Agent 的稳重卡片风（总览 / 账号 / 助手 / 日志 / 设置）。 */
public class MainActivity extends Activity {
    private static final int REQ_LOGIN = 101;
    private static final int REQ_NOTIF = 102;
    private static final int REQ_IMAGE = 103;
    private static final int REQ_SPEECH = 104;
    private static final int REQ_BACKUP_EXPORT = 105;
    private static final int REQ_BACKUP_IMPORT = 106;
    private static final int REQ_INSTALL_APK = 107;
    private static final int REQ_FILE = 108;
    private static final int REQ_EXPORT_TEXT = 109;
    private static final int REQ_ROLE_CARD = 110;

    private static final String[] TAB_LABELS = {"总览", "账号", "助手", "日志", "设置"};
    private static final int[] TAB_ICONS = {
            R.drawable.ic_tab_overview, R.drawable.ic_tab_accounts, R.drawable.ic_tab_assistant,
            R.drawable.ic_tab_logs, R.drawable.ic_tab_settings};

    private Palette P;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final View[] pages = new View[5];
    private final ImageView[] tabIcons = new ImageView[5];
    private final TextView[] tabLabels = new TextView[5];
    private int currentTab = 0;

    // 顶栏与总览
    private TextView topPill;
    private TextView tvGatewayState;
    private TextView tvGatewayKey;
    private TextView tvStatAccounts;
    private TextView tvStatModels;
    private TextView tvStatPort;
    // 账号页
    private LinearLayout accountsList;
    private TextView tvAccountsCount;
    // 助手页
    private ScrollView chatScroll;
    private LinearLayout messagesContainer;
    private EditText chatInput;
    private TextView sendBtn;
    private TextView modelButton;
    private TextView tvModelsBadge;
    private final List<ModelInfo> availableModels = new ArrayList<>();
    private String selectedModel = "doubao-pro";
    private final Set<String> sendingSessions = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, HttpURLConnection> activeConns = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<String> cancelSessions = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private boolean resumed = false;
    private String compareModelB = "";
    private final List<ChatStore.FileAtt> pendingFiles = new ArrayList<>();
    private TextView tvPendingFiles;
    private TextView searchChip;
    private LinearLayout usageChart;
    private TextView tvUsageModels;
    private Switch swLan;
    private TextView tvLanAddr;
    private Switch swWebdavAuto;
    private EditText etWebdavUrl, etWebdavUser, etWebdavPass;
    private EditText etTimeout, etRetries;
    private String pendingExportText = null;
    private final List<ModelInfo> allModels = new ArrayList<>();
    private ChatStore store;
    private SharedPreferences prefs;
    private final List<ChatStore.Img> pendingImages = new ArrayList<>();
    private TextView tvPendingImages;
    private TextToSpeech tts;
    private Switch swAutoRoute;
    private EditText etSystemPrompt;
    private TextView tvUsageReq, tvUsageTok, tvUsageMs;
    private String backupJson = null;
    // 日志页
    private TextView logView;
    // 设置页
    private TextView tvSettingsKey;
    private TextView tvSettingsState;
    private TextView tvSettingsBattery;

    private boolean gatewayRunning = false;
    private String apiKey = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("doubao_agent", MODE_PRIVATE);
        float fscale = prefs.getFloat("font_scale", -1f);
        if (fscale > 0.5f) {
            try {
                Configuration cfg0 = getResources().getConfiguration();
                if (Math.abs(cfg0.fontScale - fscale) > 0.01f) {
                    cfg0.fontScale = fscale;
                    getResources().updateConfiguration(cfg0, getResources().getDisplayMetrics());
                }
            } catch (Exception ignored) {
            }
        }
        P = Palette.of(this);
        setupWindow();
        selectedModel = prefs.getString("selected_model", "doubao-pro");
        store = new ChatStore(this);
        initTts();
        initModelsFallback();
        setContentView(buildRoot());
        renderCurrentSession();
        handleIntent(getIntent());
        ui.postDelayed(this::checkAppSignatureOnStart, 600);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
        ui.postDelayed(this::maybeShowWelcome, 1500);
        startGatewayAndService();
        refreshAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        refreshAll();
        refreshBattery();
        updateSendButton();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
        maybeAutoWebdavBackup();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN) {
            if (resultCode == RESULT_OK) {
                Toast.makeText(this, "账号已保存", Toast.LENGTH_SHORT).show();
            }
            refreshAll();
            return;
        }
        if (resultCode != RESULT_OK || data == null) return;
        final Uri uri = data.getData();
        if (requestCode == REQ_IMAGE && uri != null) {
            handlePickedImage(uri);
        } else if (requestCode == REQ_SPEECH) {
            ArrayList<String> list = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (list != null && !list.isEmpty()) {
                chatInput.setText(list.get(0));
                chatInput.setSelection(chatInput.getText().length());
            }
        } else if (requestCode == REQ_BACKUP_EXPORT && uri != null) {
            writeBackup(uri);
        } else if (requestCode == REQ_BACKUP_IMPORT && uri != null) {
            readBackup(uri);
        } else if (requestCode == REQ_INSTALL_APK && uri != null) {
            installApk(uri);
        } else if (requestCode == REQ_FILE && uri != null) {
            handlePickedFile(uri);
        } else if (requestCode == REQ_EXPORT_TEXT && uri != null) {
            writeTextExport(uri);
        } else if (requestCode == REQ_ROLE_CARD && uri != null) {
            importCharacterCard(uri);
        }
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    private int d(float v) {
        return Ui.dp(this, v);
    }

    private void setupWindow() {
        Window w = getWindow();
        w.setStatusBarColor(P.bg);
        w.setNavigationBarColor(P.surface);
        View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (!P.dark) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        } else {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    private LinearLayout.LayoutParams mt(int topPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topPx;
        return lp;
    }

    private LinearLayout.LayoutParams weighted(int leftPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = leftPx;
        return lp;
    }

    private void addBoxed(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = d(12);
        parent.addView(child, lp);
    }

    // --------------------------------------------------------------------- 外壳

    private View buildRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(P.bg);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(d(16), d(14), d(16), d(8));
        LinearLayout titles = Ui.vbox(this);
        titles.addView(Ui.text(this, "豆包 Agent", 22, P.ink, true));
        titles.addView(Ui.text(this, "本地 AI 助手 · 网关控制台", 12, P.ink3, false));
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topPill = Ui.badge(this, "检查中", P.ink2, P.surface2);
        top.addView(topPill);
        root.addView(top);

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        pages[0] = buildOverview();
        pages[1] = buildAccounts();
        pages[2] = buildAssistant();
        pages[3] = buildLogs();
        pages[4] = buildSettings();
        for (View p : pages) {
            content.addView(p, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(P.surface);
        nav.setElevation(d(6));
        for (int i = 0; i < TAB_LABELS.length; i++) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, d(7), 0, d(6));
            ImageView iv = new ImageView(this);
            iv.setImageResource(TAB_ICONS[i]);
            item.addView(iv, new LinearLayout.LayoutParams(d(22), d(22)));
            TextView tv = Ui.text(this, TAB_LABELS[i], 11, P.ink3, false);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = d(2);
            item.addView(tv, tlp);
            final int idx = i;
            item.setOnClickListener(v -> showTab(idx));
            tabIcons[i] = iv;
            tabLabels[i] = tv;
            nav.addView(item, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        root.addView(nav, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, d(64)));

        showTab(0);
        return root;
    }

    private void showTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 5; i++) {
            pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            int color = i == idx ? P.accent : P.ink3;
            tabIcons[i].setColorFilter(color);
            tabLabels[i].setTextColor(color);
            tabLabels[i].setTypeface(null, i == idx ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (idx == 1) loadAccounts();
        if (idx == 2) scrollChatToBottom();
        if (idx == 3) loadLogs();
    }

    // --------------------------------------------------------------------- 总览

    private View buildOverview() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(d(16), d(6), d(16), d(20));
        sv.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 网关状态卡片
        LinearLayout card = Ui.card(this, P);
        card.addView(Ui.text(this, "本地网关", 13, P.ink2, true));

        LinearLayout statusRow = Ui.hbox(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        tvGatewayState = Ui.text(this, "未启动", 20, P.ink, true);
        statusRow.addView(tvGatewayState);
        TextView portBadge = Ui.badge(this, "127.0.0.1:7865", P.ink2, P.surface2);
        LinearLayout.LayoutParams portLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        portLp.leftMargin = d(8);
        statusRow.addView(portBadge, portLp);
        card.addView(statusRow, mt(d(6)));

        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        TextView baseUrl = Ui.text(this, "Base URL  http://127.0.0.1:7865/v1", 12, P.ink2, false);
        baseUrl.setTextIsSelectable(true);
        card.addView(baseUrl, urlLp);

        tvGatewayKey = Ui.text(this, "API Key  —", 12, P.ink2, false);
        tvGatewayKey.setTextIsSelectable(true);
        card.addView(tvGatewayKey, mt(d(4)));

        LinearLayout actions = Ui.hbox(this);
        TextView bStart = Ui.button(this, "启动网关", P.accent, Color.WHITE, v -> {
            startGatewayAndService();
            ui.postDelayed(this::refreshAll, 1500);
        });
        TextView bStop = Ui.button(this, "停止网关", P.surface2, P.ink, v -> {
            GatewayManager.stop();
            stopService(new Intent(this, GatewayService.class));
            ui.postDelayed(this::refreshAll, 400);
        });
        TextView bCopy = Ui.button(this, "复制 Key", P.surface2, P.ink, v -> copyKey());
        actions.addView(bStart, weighted(0));
        actions.addView(bStop, weighted(d(8)));
        actions.addView(bCopy, weighted(d(8)));
        card.addView(actions, mt(d(12)));
        addBoxed(box, card);

        // 三格统计
        LinearLayout stats = Ui.hbox(this);
        tvStatAccounts = Ui.text(this, "—", 20, P.ink, true);
        tvStatModels = Ui.text(this, String.valueOf(availableModels.size()), 20, P.ink, true);
        tvStatPort = Ui.text(this, "7865", 20, P.ink, true);
        stats.addView(statTile("账号", tvStatAccounts), weighted(0));
        stats.addView(statTile("模型", tvStatModels), weighted(d(8)));
        stats.addView(statTile("端口", tvStatPort), weighted(d(8)));
        addBoxed(box, stats);

        // 今日用量
        LinearLayout usage = Ui.card(this, P);
        usage.addView(Ui.text(this, "今日用量", 15, P.ink, true));
        LinearLayout urow = Ui.hbox(this);
        tvUsageReq = Ui.text(this, "—", 18, P.ink, true);
        tvUsageTok = Ui.text(this, "—", 18, P.ink, true);
        tvUsageMs = Ui.text(this, "—", 18, P.ink, true);
        urow.addView(statTile("请求", tvUsageReq), weighted(0));
        urow.addView(statTile("Tokens", tvUsageTok), weighted(d(8)));
        urow.addView(statTile("平均耗时", tvUsageMs), weighted(d(8)));
        usage.addView(urow, mt(d(10)));
        usageChart = Ui.vbox(this);
        usage.addView(usageChart, mt(d(8)));
        tvUsageModels = Ui.text(this, "", 11, P.ink3, false);
        usage.addView(tvUsageModels, mt(d(4)));
        addBoxed(box, usage);

        // 快速开始
        LinearLayout quick = Ui.card(this, P);
        quick.addView(Ui.text(this, "快速开始", 15, P.ink, true));
        quick.addView(stepLine("1", "在「账号」页登录豆包账号（WebView 登录后保存 Cookie）"), mt(d(10)));
        quick.addView(stepLine("2", "点「启动网关」，等待状态变为运行中"), mt(d(8)));
        quick.addView(stepLine("3", "在「助手」页直接对话，或把 Base URL / Key 填到其它客户端"), mt(d(8)));
        TextView loginBtn = Ui.button(this, "登录豆包账号", P.accent, Color.WHITE,
                v -> startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN));
        quick.addView(loginBtn, mt(d(12)));
        addBoxed(box, quick);

        // 模型卡片
        LinearLayout models = Ui.card(this, P);
        LinearLayout mh = Ui.hbox(this);
        mh.setGravity(Gravity.CENTER_VERTICAL);
        mh.addView(Ui.text(this, "可用模型", 15, P.ink, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvModelsBadge = Ui.badge(this, availableModels.size() + " 个", P.accent, P.accentSoft);
        mh.addView(tvModelsBadge);
        models.addView(mh);
        models.addView(Ui.text(this, "豆包 / DeepSeek / Kimi / Qwen / GLM / MiniMax / MiMo / Step 等多厂商模型；自动同步豆包「工作」清单，上架/下架会自动更新。可在「助手」顶部切换。",
                12, P.ink2, false), mt(d(10)));
        addBoxed(box, models);

        TextView footer = Ui.text(this, "数据仅保存在本机 · 网关只监听 127.0.0.1", 11, P.ink3, false);
        footer.setGravity(Gravity.CENTER);
        box.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private LinearLayout statTile(String label, TextView value) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        int pad = d(12);
        t.setPadding(pad, pad, pad, pad);
        t.setBackground(Ui.roundStroke(P.surface, P.lineSoft, 16, this));
        t.addView(Ui.text(this, label, 12, P.ink3, false));
        t.addView(value);
        return t;
    }

    private LinearLayout stepLine(String num, String text) {
        LinearLayout row = Ui.hbox(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView n = Ui.text(this, num, 12, P.accent, true);
        n.setGravity(Gravity.CENTER);
        n.setBackground(Ui.round(P.accentSoft, 10, this));
        row.addView(n, new LinearLayout.LayoutParams(d(22), d(22)));
        TextView t = Ui.text(this, text, 13, P.ink2, false);
        row.addView(t, Ui.weight(1f, ViewGroup.LayoutParams.WRAP_CONTENT, d(8), 0, 0, 0));
        return row;
    }

    // --------------------------------------------------------------------- 账号

    private View buildAccounts() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(d(16), d(6), d(16), d(20));
        sv.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout head = Ui.card(this, P);
        LinearLayout titleRow = Ui.hbox(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(Ui.text(this, "豆包账号池", 15, P.ink, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView importBtn = Ui.text(this, "导入", 13, P.accent, true);
        importBtn.setPadding(d(8), d(4), d(8), d(4));
        importBtn.setOnClickListener(v -> importAccountsFromClipboard());
        titleRow.addView(importBtn);
        TextView check = Ui.text(this, "检测", 13, P.accent, true);
        check.setPadding(d(8), d(4), d(8), d(4));
        check.setOnClickListener(v -> checkAccounts());
        titleRow.addView(check);
        TextView refresh = Ui.text(this, "刷新", 13, P.accent, true);
        refresh.setPadding(d(8), d(4), d(8), d(4));
        refresh.setOnClickListener(v -> loadAccounts());
        titleRow.addView(refresh);
        head.addView(titleRow);
        head.addView(Ui.text(this, "登录后 Cookie 只保存在本机私有目录，用于网关轮询调用豆包。", 12, P.ink2, false), mt(d(6)));
        TextView login = Ui.button(this, "登录豆包（WebView）", P.accent, Color.WHITE,
                v -> startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN));
        head.addView(login, mt(d(12)));
        addBoxed(box, head);

        tvAccountsCount = Ui.text(this, "", 12, P.ink3, false);
        box.addView(tvAccountsCount, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        accountsList = Ui.vbox(this);
        box.addView(accountsList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private void loadAccounts() {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            ui.post(() -> renderAccounts(null, "网关尚未启动，请先在「总览」里启动网关"));
            return;
        }
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(
                        "http://127.0.0.1:7865/__admin/accounts").openConnection();
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setConnectTimeout(5000);
                c.setReadTimeout(8000);
                int code = c.getResponseCode();
                String body = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                if (code != 200) throw new IOException("HTTP " + code + " " + body);
                JSONArray arr = new JSONObject(body).optJSONArray("accounts");
                List<JSONObject> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) list.add(o);
                    }
                }
                ui.post(() -> renderAccounts(list, null));
            } catch (Exception e) {
                ui.post(() -> renderAccounts(null, "读取账号失败：" + e.getMessage()));
            }
        }, "load-accounts").start();
    }

    private void renderAccounts(List<JSONObject> list, String error) {
        if (accountsList == null) return;
        accountsList.removeAllViews();
        if (error != null) {
            LinearLayout card = Ui.card(this, P);
            card.addView(Ui.text(this, "账号池", 14, P.ink, true));
            card.addView(Ui.text(this, error, 13, P.warn, false), mt(d(6)));
            addBoxed(accountsList, card);
            tvAccountsCount.setText("—");
            if (tvStatAccounts != null) tvStatAccounts.setText("—");
            return;
        }
        int n = list == null ? 0 : list.size();
        tvAccountsCount.setText("共 " + n + " 个账号");
        if (tvStatAccounts != null) tvStatAccounts.setText(String.valueOf(n));
        if (n == 0) {
            LinearLayout card = Ui.card(this, P);
            card.addView(Ui.text(this, "还没有账号", 14, P.ink, true));
            card.addView(Ui.text(this, "点上方「登录豆包（WebView）」，在网页里登录后点右上角「保存登录」。",
                    13, P.ink2, false), mt(d(6)));
            addBoxed(accountsList, card);
            return;
        }
        for (int i = 0; i < n; i++) {
            final JSONObject o = list.get(i);
            final String id = o.optString("id", "acc");
            LinearLayout card = Ui.card(this, P);
            LinearLayout row = Ui.hbox(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(Ui.text(this, "账号 " + id, 14, P.ink, true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(Ui.text(this, "sessionid …" + o.optString("sessionid_tail", ""), 12, P.ink3, false));
            card.addView(row);

            LinearLayout badges = Ui.hbox(this);
            badgeInto(badges, o.optBoolean("has_ttwid"), "ttwid", 0);
            badgeInto(badges, o.optBoolean("has_csrf"), "csrf", d(6));
            badgeInto(badges, o.optBoolean("has_ms_token"), "msToken", d(6));
            int cd = o.optInt("cooldown_seconds", 0);
            if (cd > 0) {
                TextView b = Ui.badge(this, "冷却 " + cd + "s", P.warn, P.warnSoft);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.leftMargin = d(6);
                badges.addView(b, blp);
            }
            String st = o.optString("status", "unknown");
            TextView sb;
            if ("ok".equals(st)) sb = Ui.badge(this, "正常", P.ok, P.okSoft);
            else if ("error".equals(st)) sb = Ui.badge(this, "异常", P.bad, P.badSoft);
            else if ("cooldown".equals(st)) sb = Ui.badge(this, "冷却中", P.warn, P.warnSoft);
            else sb = Ui.badge(this, "未测试", P.ink2, P.surface2);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.leftMargin = d(6);
            badges.addView(sb, slp);
            card.addView(badges, mt(d(8)));

            String lastErr = o.optString("last_error", "");
            if (!lastErr.isEmpty()) {
                TextView et = Ui.text(this, "上次错误：" + lastErr, 11, P.bad, false);
                et.setMaxLines(2);
                card.addView(et, mt(d(6)));
            }
            int lastOk = o.optInt("last_ok_seconds", 0);
            if (lastOk > 0) {
                card.addView(Ui.text(this, "上次成功：" + lastOk + " 秒前", 11, P.ink3, false), mt(d(4)));
            }

            TextView del = Ui.button(this, "删除该账号", P.surface2, P.bad, v -> deleteAccount(id));
            card.addView(del, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, d(10), 0, 0));
            addBoxed(accountsList, card);
        }
    }

    private void badgeInto(LinearLayout row, boolean ok, String label, int leftMargin) {
        TextView b = Ui.badge(this, ok ? label + " ✓" : "缺 " + label,
                ok ? P.ok : P.warn, ok ? P.okSoft : P.warnSoft);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = leftMargin;
        row.addView(b, lp);
    }

    private void deleteAccount(final String id) {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "网关未运行", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:7865/__admin/accounts?id="
                        + URLEncoder.encode(id, "UTF-8"));
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                c.setRequestMethod("DELETE");
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setConnectTimeout(5000);
                c.setReadTimeout(8000);
                int code = c.getResponseCode();
                readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                ui.post(() -> {
                    Toast.makeText(this, code == 200 ? "已删除账号" : "删除失败", Toast.LENGTH_SHORT).show();
                    loadAccounts();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "删除失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "delete-account").start();
    }

    // --------------------------------------------------------------------- 助手

    private View buildAssistant() {
        LinearLayout page = Ui.vbox(this);

        LinearLayout bar = Ui.hbox(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(d(12), d(6), d(12), d(4));
        modelButton = Ui.text(this, modelButtonLabel(selectedModel), 13, P.accent, true);
        modelButton.setPadding(d(10), d(8), d(10), d(8));
        modelButton.setBackground(Ui.round(P.surface2, 12, this));
        modelButton.setSingleLine(true);
        modelButton.setOnClickListener(v -> showModelPicker());
        bar.addView(modelButton, Ui.weight(1f, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, d(6), 0));
        TextView historyBtn = Ui.text(this, "历史", 13, P.accent, true);
        historyBtn.setPadding(d(8), d(6), d(6), d(6));
        historyBtn.setOnClickListener(v -> showHistoryDialog());
        bar.addView(historyBtn);
        TextView newChat = Ui.text(this, "新会话", 13, P.accent, true);
        newChat.setPadding(d(8), d(6), d(4), d(6));
        newChat.setOnClickListener(v -> newSession());
        bar.addView(newChat);
        page.addView(bar);

        chatScroll = new ScrollView(this);
        messagesContainer = Ui.vbox(this);
        messagesContainer.setPadding(d(16), d(6), d(16), d(12));
        chatScroll.addView(messagesContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(chatScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 提示词预设
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout presets = Ui.hbox(this);
        presets.setPadding(d(14), 0, d(14), d(2));
        final String[][] items = {
                {"总结", "请总结以下内容：\n"},
                {"翻译", "请把以下内容翻译成英文：\n"},
                {"改写", "请改写以下内容，使其更通顺：\n"},
                {"解释", "请解释以下内容：\n"},
                {"写代码", "请帮我写代码实现：\n"},
        };
        for (final String[] it : items) {
            TextView chip = Ui.text(this, it[0], 12, P.accent, true);
            chip.setPadding(d(10), d(6), d(10), d(6));
            chip.setBackground(Ui.round(P.surface2, 12, this));
            chip.setOnClickListener(v -> applyPreset(it[1]));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.rightMargin = d(8);
            presets.addView(chip, clp);
        }
        searchChip = Ui.text(this, "联网：关", 12, P.ink2, true);
        searchChip.setPadding(d(10), d(6), d(10), d(6));
        searchChip.setOnClickListener(v -> {
            boolean nv = !prefs.getBoolean("web_search", false);
            prefs.edit().putBoolean("web_search", nv).apply();
            bindSearchChip();
        });
        presets.addView(searchChip, chipLp());
        TextView fileChip = Ui.text(this, "文件", 12, P.accent, true);
        fileChip.setPadding(d(10), d(6), d(10), d(6));
        fileChip.setBackground(Ui.round(P.surface2, 12, this));
        fileChip.setOnClickListener(v -> pickFile());
        presets.addView(fileChip, chipLp());
        TextView drawChip = Ui.text(this, "画图", 12, P.accent, true);
        drawChip.setPadding(d(10), d(6), d(10), d(6));
        drawChip.setBackground(Ui.round(P.surface2, 12, this));
        drawChip.setOnClickListener(v -> showImageGenDialog());
        presets.addView(drawChip, chipLp());
        TextView compareChip = Ui.text(this, "对比", 12, P.accent, true);
        compareChip.setPadding(d(10), d(6), d(10), d(6));
        compareChip.setBackground(Ui.round(P.surface2, 12, this));
        compareChip.setOnClickListener(v -> showCompareDialog());
        presets.addView(compareChip, chipLp());
        bindSearchChip();
        hsv.addView(presets);
        page.addView(hsv);

        tvPendingImages = Ui.text(this, "", 12, P.accent, true);
        tvPendingImages.setPadding(d(16), d(4), d(16), 0);
        tvPendingImages.setVisibility(View.GONE);
        tvPendingImages.setOnClickListener(v -> {
            pendingImages.clear();
            updatePendingImagesUi();
        });
        page.addView(tvPendingImages);

        tvPendingFiles = Ui.text(this, "", 12, P.accent, true);
        tvPendingFiles.setPadding(d(16), 0, d(16), 0);
        tvPendingFiles.setVisibility(View.GONE);
        tvPendingFiles.setOnClickListener(v -> {
            pendingFiles.clear();
            updatePendingFilesUi();
        });
        page.addView(tvPendingFiles);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(d(8), d(6), d(8), d(10));

        TextView picBtn = Ui.text(this, "图", 14, P.accent, true);
        picBtn.setGravity(Gravity.CENTER);
        picBtn.setBackground(Ui.round(P.surface2, 18, this));
        picBtn.setPadding(d(5), d(9), d(5), d(9));
        picBtn.setOnClickListener(v -> pickImage());
        inputRow.addView(picBtn, new LinearLayout.LayoutParams(d(36), d(40)));

        TextView micBtn = Ui.text(this, "🎤", 16, P.accent, true);
        micBtn.setGravity(Gravity.CENTER);
        micBtn.setBackground(Ui.round(P.surface2, 18, this));
        micBtn.setPadding(0, d(7), 0, d(7));
        micBtn.setOnClickListener(v -> startVoiceInput());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(d(36), d(40));
        mlp.leftMargin = d(4);
        inputRow.addView(micBtn, mlp);

        chatInput = new EditText(this);
        chatInput.setHint("发消息给豆包…");
        chatInput.setTextSize(15);
        chatInput.setTextColor(P.ink);
        chatInput.setHintTextColor(P.ink3);
        chatInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        chatInput.setMaxLines(4);
        chatInput.setBackground(Ui.round(P.surface2, 22, this));
        chatInput.setPadding(d(12), d(10), d(12), d(10));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ilp.leftMargin = d(6);
        inputRow.addView(chatInput, ilp);
        sendBtn = Ui.button(this, "发送", P.accent, Color.WHITE, v -> onSendButton());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = d(6);
        inputRow.addView(sendBtn, slp);
        page.addView(inputRow);

        return page;
    }

    private void initModelsFallback() {
        availableModels.clear();
        for (int i = 0; i < Models.IDS.length; i++) {
            ModelInfo m = new ModelInfo();
            m.id = Models.IDS[i];
            m.name = Models.NAMES[i];
            m.provider = "doubao";
            availableModels.add(m);
        }
        allModels.clear();
        allModels.addAll(availableModels);
    }

    private String modelNameOf(String id) {
        for (ModelInfo m : availableModels) {
            if (m.id.equals(id)) return m.name;
        }
        return Models.nameOf(id);
    }

    private String modelButtonLabel(String id) {
        String name = modelNameOf(id);
        ModelInfo m = null;
        for (ModelInfo x : availableModels) {
            if (x.id.equals(id)) {
                m = x;
                break;
            }
        }
        int eff = effortFor(id);
        if (m != null && m.hasEffort() && eff > 0) {
            name = name + " · " + m.effortName(eff);
        }
        return name + " ▾";
    }

    private void loadModels(final boolean refresh, final Runnable after) {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            if (after != null) ui.post(after);
            return;
        }
        new Thread(() -> {
            try {
                String url = "http://127.0.0.1:7865/v1/models" + (refresh ? "?refresh=1" : "");
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setConnectTimeout(5000);
                c.setReadTimeout(refresh ? 25000 : 8000);
                int code = c.getResponseCode();
                String body = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                if (code == 200) {
                    JSONArray arr = new JSONObject(body).optJSONArray("data");
                    if (arr != null) {
                        List<ModelInfo> list = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            ModelInfo m = ModelInfo.fromJson(o);
                            if (m.id.isEmpty()) continue;
                            list.add(m);
                        }
                        if (!list.isEmpty()) {
                            ui.post(() -> {
                                allModels.clear();
                                allModels.addAll(list);
                                applyModelFilters();
                                if (after != null) after.run();
                            });
                            return;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            if (after != null) ui.post(after);
        }, "load-models").start();
    }

    private void showModelPicker() {
        Toast.makeText(this, "正在刷新模型列表…", Toast.LENGTH_SHORT).show();
        loadModels(true, this::showModelPickerDialog);
    }

    private void showModelPickerDialog() {
        int n = availableModels.size();
        if (n == 0) return;
        Set<String> fav = prefs.getStringSet("fav_models", new HashSet<String>());
        final String[] names = new String[n];
        int checked = 0;
        for (int i = 0; i < n; i++) {
            ModelInfo mi = availableModels.get(i);
            String label = mi.name;
            if (!mi.contextWindow.isEmpty()) label += " · " + fmtWindow(mi.contextWindow);
            if (fav.contains(mi.id)) label = "★ " + label;
            names[i] = label;
            if (mi.id.equals(selectedModel)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择模型（" + n + "）")
                .setSingleChoiceItems(names, checked, (dialog, which) -> {
                    ModelInfo picked = availableModels.get(which);
                    selectedModel = picked.id;
                    prefs.edit().putString("selected_model", selectedModel).apply();
                    if (modelButton != null) modelButton.setText(modelButtonLabel(selectedModel));
                    dialog.dismiss();
                    if (picked.hasEffort()) showEffortPicker(picked);
                })
                .setPositiveButton("管理", (d, w) -> showModelManageMenu())
                .setNegativeButton("取消", null)
                .show();
    }

    private void applyModelFilters() {
        Set<String> fav = prefs.getStringSet("fav_models", new HashSet<String>());
        Set<String> hid = prefs.getStringSet("hidden_models", new HashSet<String>());
        List<ModelInfo> visible = new ArrayList<>();
        for (ModelInfo m : allModels) {
            if (!hid.contains(m.id)) visible.add(m);
        }
        if (visible.isEmpty()) visible.addAll(allModels);
        List<ModelInfo> sorted = new ArrayList<>();
        for (ModelInfo m : visible) if (fav.contains(m.id)) sorted.add(m);
        for (ModelInfo m : visible) if (!fav.contains(m.id)) sorted.add(m);
        availableModels.clear();
        availableModels.addAll(sorted);
        boolean still = false;
        for (ModelInfo m : availableModels) {
            if (m.id.equals(selectedModel)) {
                still = true;
                break;
            }
        }
        if (!still) {
            String pick = availableModels.isEmpty() ? "doubao-pro" : availableModels.get(0).id;
            for (ModelInfo m : availableModels) {
                if (m.id.equals("doubao-pro")) {
                    pick = m.id;
                    break;
                }
            }
            selectedModel = pick;
            prefs.edit().putString("selected_model", selectedModel).apply();
        }
        if (modelButton != null) modelButton.setText(modelButtonLabel(selectedModel));
        if (tvModelsBadge != null) tvModelsBadge.setText(availableModels.size() + " 个");
        if (tvStatModels != null) tvStatModels.setText(String.valueOf(availableModels.size()));
    }

    private static String fmtWindow(String s) {
        try {
            long v = Long.parseLong(s.trim());
            if (v >= 1000) return (v / 1000) + "k";
            return String.valueOf(v);
        } catch (Exception e) {
            return s;
        }
    }

    private void showModelManageMenu() {
        new AlertDialog.Builder(this)
                .setTitle("模型管理")
                .setItems(new String[]{"收藏管理（置顶）", "隐藏管理（不显示）"}, (d, which) -> {
                    if (which == 0) showModelSetManager("fav_models", "收藏模型");
                    else showModelSetManager("hidden_models", "隐藏模型");
                })
                .show();
    }

    private void showModelSetManager(final String prefKey, String title) {
        int n = allModels.size();
        if (n == 0) return;
        final String[] names = new String[n];
        final boolean[] checked = new boolean[n];
        Set<String> cur = prefs.getStringSet(prefKey, new HashSet<String>());
        for (int i = 0; i < n; i++) {
            names[i] = allModels.get(i).name;
            checked[i] = cur.contains(allModels.get(i).id);
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMultiChoiceItems(names, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("保存", (d, w) -> {
                    Set<String> set = new HashSet<>();
                    for (int i = 0; i < n; i++) if (checked[i]) set.add(allModels.get(i).id);
                    prefs.edit().putStringSet(prefKey, set).apply();
                    applyModelFilters();
                    Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showEffortPicker(final ModelInfo m) {
        final String[] labels = new String[m.effortNames.length + 1];
        final int[] levels = new int[m.effortNames.length + 1];
        labels[0] = "默认（" + (m.effortDefault > 0 ? m.effortName(m.effortDefault) : "自动") + "）";
        levels[0] = 0;
        int cur = prefs.getInt("effort_" + m.id, 0);
        int checked = 0;
        for (int i = 0; i < m.effortNames.length; i++) {
            labels[i + 1] = m.effortNames[i];
            levels[i + 1] = m.effortLevels[i];
            if (levels[i + 1] == cur) checked = i + 1;
        }
        new AlertDialog.Builder(this)
                .setTitle(m.name + " · 推理强度")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    prefs.edit().putInt("effort_" + m.id, levels[which]).apply();
                    if (modelButton != null) modelButton.setText(modelButtonLabel(m.id));
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int effortFor(String modelId) {
        return prefs.getInt("effort_" + modelId, 0);
    }

    private TextView addBubble(boolean user, String text) {
        TextView tv = Ui.text(this, text, 15, user ? Color.WHITE : P.ink, false);
        if (!user) tv.setTextIsSelectable(true);
        tv.setPadding(d(12), d(10), d(12), d(10));
        tv.setBackground(user
                ? Ui.round(P.accent, 16, this)
                : Ui.roundStroke(P.surface, P.lineSoft, 16, this));
        tv.setLineSpacing(0f, 1.25f);
        int maxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.78f);
        tv.setMaxWidth(maxW);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = user ? Gravity.END : Gravity.START;
        lp.topMargin = d(8);
        if (user) lp.leftMargin = d(40); else lp.rightMargin = d(40);
        messagesContainer.addView(tv, lp);
        scrollChatToBottom();
        return tv;
    }

    private void scrollChatToBottom() {
        if (chatScroll == null) return;
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private boolean isSending(String sessionId) {
        return sessionId != null && sendingSessions.contains(sessionId);
    }

    private boolean isSendingCurrent() {
        ChatStore.Session s = store.current();
        return s != null && sendingSessions.contains(s.id);
    }

    private void updateSendButton() {
        if (sendBtn != null) sendBtn.setText(isSendingCurrent() ? "停止" : "发送");
    }

    private void newSession() {
        store.newSession();
        renderCurrentSession();
    }

    private void uiAppend(final TextView bubble, final String s) {
        ui.post(() -> {
            if (bubble != null) {
                bubble.append(s);
                scrollChatToBottom();
            }
        });
    }

    private static String extractError(String body) {
        if (body == null) return "";
        try {
            JSONObject obj = new JSONObject(body);
            JSONObject err = obj.optJSONObject("error");
            if (err != null) return err.optString("message", body);
        } catch (Exception ignored) {
        }
        return body.length() > 400 ? body.substring(0, 400) : body;
    }

    private void applyPreset(String prefix) {
        String cur = chatInput.getText().toString();
        if (cur.trim().isEmpty()) chatInput.setText(prefix);
        else chatInput.setText(prefix + cur);
        chatInput.setSelection(chatInput.getText().length());
        chatInput.requestFocus();
    }

    private void onSendButton() {
        if (isSendingCurrent()) stopGeneration();
        else sendChat();
    }

    private void stopGeneration() {
        ChatStore.Session s = store.current();
        if (s == null) return;
        final String sid = s.id;
        cancelSessions.add(sid);
        final HttpURLConnection c = activeConns.get(sid);
        if (c != null) {
            new Thread(() -> {
                try {
                    c.disconnect();
                } catch (Exception ignored) {
                }
            }, "stop-chat").start();
        }
        Toast.makeText(this, "已停止生成", Toast.LENGTH_SHORT).show();
    }

    private String resolveModelForSend(String text) {
        if (!prefs.getBoolean("auto_route", false)) return selectedModel;
        String t = text == null ? "" : text;
        boolean complex = t.length() > 100
                || t.contains("代码") || t.contains("实现") || t.contains("算法")
                || t.contains("详细") || t.contains("分析") || t.contains("设计")
                || t.contains("比较") || t.contains("推理") || t.contains("证明");
        String[] heavy = {
                "person-deepseek-v4-pro-ga-260813", "deepseek-v4-pro",
                "person-qwen4-max", "qwen4-max",
                "person-glm-5-4", "glm-5.4",
                "person-kimi-k3-1-pro-261111", "kimi-k3.1-pro"
        };
        String[] light = {"seed-lite-7b", "doubao-2.1-lite", "doubao-pro"};
        String want = complex ? pickAvailable(heavy) : pickAvailable(light);
        return want != null ? want : selectedModel;
    }

    private String pickAvailable(String[] candidates) {
        for (String c : candidates) {
            for (ModelInfo m : availableModels) {
                if (m.id.equals(c)) return c;
            }
        }
        return null;
    }

    private void sendChat() {
        ChatStore.Session cur = store.current();
        if (cur == null) return;
        if (isSending(cur.id)) return;
        final String text = chatInput.getText().toString().trim();
        if (text.isEmpty() && pendingImages.isEmpty() && pendingFiles.isEmpty()) return;
        if (!gatewayRunning) {
            Toast.makeText(this, "网关未运行，请先在「总览」里启动网关", Toast.LENGTH_SHORT).show();
            return;
        }
        ChatStore.Msg m = new ChatStore.Msg();
        m.role = "user";
        m.content = text;
        if (!pendingImages.isEmpty()) {
            m.images = new ArrayList<>();
            for (ChatStore.Img im : pendingImages) {
                ChatStore.Img cp = new ChatStore.Img();
                cp.name = im.name;
                cp.mime = im.mime;
                cp.b64 = im.b64;
                m.images.add(cp);
            }
        }
        if (!pendingFiles.isEmpty()) {
            m.files = new ArrayList<>();
            for (ChatStore.FileAtt fa : pendingFiles) {
                ChatStore.FileAtt cp = new ChatStore.FileAtt();
                cp.name = fa.name;
                cp.mime = fa.mime;
                cp.b64 = fa.b64;
                m.files.add(cp);
            }
        }
        store.addMsgTo(cur.id, m);
        pendingImages.clear();
        pendingFiles.clear();
        updatePendingImagesUi();
        updatePendingFilesUi();
        chatInput.setText("");
        renderCurrentSession();
        if (!compareModelB.isEmpty() && !compareModelB.equals(selectedModel)) {
            startCompare(cur.id);
        } else {
            startRequest(cur.id);
        }
    }

    private JSONArray buildMessagesJson(ChatStore.Session session) {
        JSONArray msgs = new JSONArray();
        try {
            String sys = prefs.getString("system_prompt", "").trim();
            if (!sys.isEmpty()) {
                JSONObject sm = new JSONObject();
                sm.put("role", "system");
                sm.put("content", sys);
                msgs.put(sm);
            }
            for (ChatStore.Msg mm : session.msgs) {
                JSONObject o = new JSONObject();
                o.put("role", mm.role);
                boolean hasImg = mm.images != null && !mm.images.isEmpty();
                boolean hasFile = mm.files != null && !mm.files.isEmpty();
                if (hasImg || hasFile) {
                    JSONArray parts = new JSONArray();
                    JSONObject tx = new JSONObject();
                    tx.put("type", "text");
                    tx.put("text", mm.content == null ? "" : mm.content);
                    parts.put(tx);
                    if (hasImg) {
                        for (ChatStore.Img im : mm.images) {
                            JSONObject iu = new JSONObject();
                            JSONObject url = new JSONObject();
                            url.put("url", "data:" + im.mime + ";base64," + im.b64);
                            iu.put("type", "image_url");
                            iu.put("image_url", url);
                            parts.put(iu);
                        }
                    }
                    if (hasFile) {
                        for (ChatStore.FileAtt fa : mm.files) {
                            JSONObject fu = new JSONObject();
                            JSONObject file = new JSONObject();
                            file.put("name", fa.name);
                            file.put("data", "data:" + fa.mime + ";base64," + fa.b64);
                            fu.put("type", "file");
                            fu.put("file", file);
                            parts.put(fu);
                        }
                    }
                    o.put("content", parts);
                } else {
                    o.put("content", mm.content == null ? "" : mm.content);
                }
                msgs.put(o);
            }
        } catch (Exception ignored) {
        }
        return msgs;
    }

    private String lastUserText(ChatStore.Session session) {
        if (session == null) return "";
        for (int i = session.msgs.size() - 1; i >= 0; i--) {
            ChatStore.Msg m = session.msgs.get(i);
            if ("user".equals(m.role)) return m.content == null ? "" : m.content;
        }
        return "";
    }

    private static String lastLine(String s) {
        if (s == null) return "";
        String t = s.replace("\r", "").trim();
        int i = t.lastIndexOf('\n');
        if (i >= 0) t = t.substring(i + 1);
        if (t.length() > 80) t = t.substring(0, 80) + "…";
        return t;
    }

    private void startRequest(final String sessionId) {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "网关未运行", Toast.LENGTH_SHORT).show();
            return;
        }
        final ChatStore.Session session = store.byId(sessionId);
        if (session == null || session.msgs.isEmpty()) return;
        ChatStore.Msg lastUser = null;
        for (int i = session.msgs.size() - 1; i >= 0; i--) {
            if ("user".equals(session.msgs.get(i).role)) {
                lastUser = session.msgs.get(i);
                break;
            }
        }
        if (lastUser == null) return;
        final String model = resolveModelForSend(lastUser.content);
        final int effort = effortFor(model);
        final boolean webSearch = prefs.getBoolean("web_search", false);
        final int timeoutSec = prefs.getInt("chat_timeout_sec", 0);
        final int retries = Math.max(0, Math.min(3, prefs.getInt("chat_retries", 0)));
        sendingSessions.add(sessionId);
        cancelSessions.remove(sessionId);
        updateSendButton();

        final JSONArray msgs = buildMessagesJson(session);
        final boolean isCurrent = store.current() != null && sessionId.equals(store.current().id);
        final TextView bubble = isCurrent ? makeBubble(false, "") : null;
        if (isCurrent && bubble != null) {
            messagesContainer.addView(bubble, bubbleLp(false));
            scrollChatToBottom();
        }
        final StringBuilder answer = new StringBuilder();
        final StringBuilder reasoningBuf = new StringBuilder();
        final boolean[] contentStarted = {false};
        final String[] finalError = {""};
        final Map<String, String> sourceMap = new LinkedHashMap<>();

        new Thread(() -> {
            Exception lastExc = null;
            for (int attempt = 0; attempt <= retries; attempt++) {
                if (cancelSessions.contains(sessionId)) break;
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(GatewayManager.BASE_URL + "/chat/completions");
                    conn = (HttpURLConnection) url.openConnection();
                    activeConns.put(sessionId, conn);
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(timeoutSec > 0 ? timeoutSec * 1000 : 0);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    conn.setRequestProperty("Authorization", "Bearer " + key);
                    JSONObject body = new JSONObject();
                    body.put("model", model);
                    body.put("stream", true);
                    body.put("messages", msgs);
                    if (effort > 0) body.put("reasoning_effort", effort);
                    if (webSearch) body.put("web_search", true);
                    byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(out);
                        os.flush();
                    }
                    int code = conn.getResponseCode();
                    InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                    if (is == null) {
                        finalError[0] = "请求失败：HTTP " + code;
                        break;
                    }
                    BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8), 8192);
                    String line;
                    StringBuilder rawErr = new StringBuilder();
                    while ((line = br.readLine()) != null) {
                        if (cancelSessions.contains(sessionId)) break;
                        if (code >= 400) {
                            rawErr.append(line);
                            continue;
                        }
                        if (!line.startsWith("data:")) continue;
                        String data = line.substring(5).trim();
                        if (data.isEmpty()) continue;
                        if (data.equals("[DONE]")) break;
                        try {
                            JSONObject obj = new JSONObject(data);
                            if (obj.has("error")) {
                                JSONObject e = obj.optJSONObject("error");
                                finalError[0] = e != null ? e.optString("message", data) : data;
                                break;
                            }
                            JSONArray srcs = obj.optJSONArray("sources");
                            if (srcs != null) {
                                for (int i = 0; i < srcs.length(); i++) {
                                    JSONObject so = srcs.optJSONObject(i);
                                    if (so == null) continue;
                                    String u = so.optString("url", "");
                                    String t = so.optString("title", "");
                                    if (u.isEmpty() && t.isEmpty()) continue;
                                    String k = u.isEmpty() ? t : u;
                                    if (!sourceMap.containsKey(k)) sourceMap.put(k, t + "\n" + u);
                                }
                            }
                            JSONArray choices = obj.optJSONArray("choices");
                            if (choices == null || choices.length() == 0) continue;
                            JSONObject ch = choices.optJSONObject(0);
                            if (ch == null) continue;
                            JSONObject delta = ch.optJSONObject("delta");
                            if (delta == null) continue;
                            String reasoning = delta.optString("reasoning_content", "");
                            String content = delta.optString("content", "");
                            if (!reasoning.isEmpty()) {
                                if (reasoningBuf.length() == 0 && bubble != null) uiAppend(bubble, "【思考】");
                                reasoningBuf.append(reasoning);
                                if (bubble != null) uiAppend(bubble, reasoning);
                            }
                            if (!content.isEmpty()) {
                                if (!contentStarted[0]) {
                                    if (reasoningBuf.length() > 0 && bubble != null) uiAppend(bubble, "\n\n");
                                    contentStarted[0] = true;
                                }
                                answer.append(content);
                                if (bubble != null) uiAppend(bubble, content);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    if (code >= 400) {
                        finalError[0] = "HTTP " + code + " " + extractError(rawErr.toString());
                    }
                    lastExc = null;
                    break;
                } catch (Exception e) {
                    lastExc = e;
                    if (cancelSessions.contains(sessionId) || answer.length() > 0) break;
                } finally {
                    activeConns.remove(sessionId);
                    if (conn != null) conn.disconnect();
                }
            }
            if (lastExc != null && answer.length() == 0 && !cancelSessions.contains(sessionId)) {
                String m = lastExc.getMessage();
                finalError[0] = m == null ? lastExc.toString() : m;
            }
            if (!sourceMap.isEmpty() && answer.length() > 0) {
                StringBuilder sb = new StringBuilder(answer.toString());
                sb.append("\n\n来源：\n");
                for (String v : sourceMap.values()) {
                    String[] parts = v.split("\n", 2);
                    String t = parts.length > 0 ? parts[0] : "";
                    String u = parts.length > 1 ? parts[1] : "";
                    sb.append("- ").append(t.isEmpty() ? u : t);
                    if (!t.isEmpty() && !u.isEmpty()) sb.append(" - ").append(u);
                    sb.append('\n');
                }
                answer.setLength(0);
                answer.append(sb);
            }
            final boolean cancelled = cancelSessions.contains(sessionId);
            final String err = finalError[0];
            final String ansText = answer.toString();
            ui.post(() -> {
                sendingSessions.remove(sessionId);
                cancelSessions.remove(sessionId);
                activeConns.remove(sessionId);
                if (!ansText.isEmpty()) {
                    ChatStore.Msg am = new ChatStore.Msg();
                    am.role = "assistant";
                    am.model = model;
                    am.content = ansText;
                    store.addMsgTo(sessionId, am);
                } else if (!cancelled) {
                    ChatStore.Msg am = new ChatStore.Msg();
                    am.role = "assistant";
                    am.model = model;
                    am.content = "[错误] " + (err == null || err.isEmpty() ? "请求失败" : err);
                    store.addMsgTo(sessionId, am);
                }
                ChatStore.Session cur = store.current();
                if (cur != null && sessionId.equals(cur.id)) {
                    renderCurrentSession();
                } else if (!ansText.isEmpty() || (!cancelled && err != null && !err.isEmpty())) {
                    ChatStore.Session target = store.byId(sessionId);
                    notifyIfBackground(sessionId,
                            target == null ? "豆包回复完成" : target.title,
                            lastLine(ansText.isEmpty() ? err : ansText));
                }
                updateSendButton();
                maybeAutoWebdavBackup();
            });
        }, "chat-send").start();
    }

    private void startCompare(final String sessionId) {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "网关未运行", Toast.LENGTH_SHORT).show();
            return;
        }
        final ChatStore.Session session = store.byId(sessionId);
        if (session == null || session.msgs.isEmpty()) return;
        if (isSending(sessionId)) return;
        final String modelA = resolveModelForSend(lastUserText(session));
        final String modelB = compareModelB;
        final boolean webSearch = prefs.getBoolean("web_search", false);
        final JSONArray msgs = buildMessagesJson(session);
        sendingSessions.add(sessionId);
        cancelSessions.remove(sessionId);
        updateSendButton();
        final boolean isCurrent = store.current() != null && sessionId.equals(store.current().id);
        if (isCurrent) {
            TextView bubble = makeBubble(false, "正在对比两个模型…");
            messagesContainer.addView(bubble, bubbleLp(false));
            scrollChatToBottom();
        }
        new Thread(() -> {
            String a = callModelSync(key, msgs, modelA, effortFor(modelA), webSearch);
            String b = "";
            if (!cancelSessions.contains(sessionId)) {
                b = callModelSync(key, msgs, modelB, effortFor(modelB), webSearch);
            }
            final boolean cancelled = cancelSessions.contains(sessionId);
            final String content = "【模型 A：" + modelNameOf(modelA) + "】\n" + a
                    + "\n\n────────────\n\n【模型 B：" + modelNameOf(modelB) + "】\n" + b;
            ui.post(() -> {
                sendingSessions.remove(sessionId);
                cancelSessions.remove(sessionId);
                if (!cancelled) {
                    ChatStore.Msg am = new ChatStore.Msg();
                    am.role = "assistant";
                    am.model = "";
                    am.content = content;
                    store.addMsgTo(sessionId, am);
                }
                ChatStore.Session cur = store.current();
                if (cur != null && sessionId.equals(cur.id)) {
                    renderCurrentSession();
                } else if (!cancelled) {
                    notifyIfBackground(sessionId, "模型对比完成", lastLine(content));
                }
                updateSendButton();
                maybeAutoWebdavBackup();
            });
        }, "compare").start();
    }

    private String callModelSync(String key, JSONArray msgs, String model, int effort, boolean webSearch) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(GatewayManager.BASE_URL + "/chat/completions");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(0);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + key);
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("stream", false);
            body.put("messages", msgs);
            if (effort > 0) body.put("reasoning_effort", effort);
            if (webSearch) body.put("web_search", true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            int code = conn.getResponseCode();
            String respText = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code >= 400) return "请求失败：HTTP " + code + " " + extractError(respText);
            JSONObject obj = new JSONObject(respText);
            JSONArray choices = obj.optJSONArray("choices");
            String content = "";
            if (choices != null && choices.length() > 0) {
                JSONObject c0 = choices.optJSONObject(0);
                JSONObject msg = c0 == null ? null : c0.optJSONObject("message");
                if (msg != null) content = msg.optString("content", "");
            }
            JSONArray sources = obj.optJSONArray("sources");
            if (sources != null && sources.length() > 0 && !content.isEmpty()) {
                StringBuilder sb = new StringBuilder(content);
                sb.append("\n\n来源：\n");
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject so = sources.optJSONObject(i);
                    if (so == null) continue;
                    String t = so.optString("title", "");
                    String u = so.optString("url", "");
                    sb.append("- ").append(t.isEmpty() ? u : t);
                    if (!t.isEmpty() && !u.isEmpty()) sb.append(" - ").append(u);
                    sb.append('\n');
                }
                content = sb.toString();
            }
            return content.isEmpty() ? "（空回复）" : content;
        } catch (Exception e) {
            return "请求失败：" + (e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void notifyIfBackground(String sessionId, String title, String text) {
        if (resumed && currentTab == 2) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel("doubao_chat", "对话回复", NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            open.putExtra("session_id", sessionId);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(this, sessionId.hashCode(), open, flags);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, "doubao_chat");
            else b = new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle(title == null || title.isEmpty() ? "豆包回复完成" : title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(sessionId.hashCode(), b.build());
        } catch (Exception ignored) {
        }
    }

    private LinearLayout.LayoutParams bubbleLp(boolean user) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = user ? Gravity.END : Gravity.START;
        lp.topMargin = d(8);
        if (user) lp.leftMargin = d(40);
        else lp.rightMargin = d(30);
        return lp;
    }

    private TextView makeBubble(boolean user, String text) {
        TextView tv = Ui.text(this, text, 15, user ? Color.WHITE : P.ink, false);
        if (!user) tv.setTextIsSelectable(true);
        tv.setPadding(d(12), d(10), d(12), d(10));
        tv.setBackground(user
                ? Ui.round(P.accent, 16, this)
                : Ui.roundStroke(P.surface, P.lineSoft, 16, this));
        tv.setLineSpacing(0f, 1.25f);
        int maxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.78f);
        tv.setMaxWidth(maxW);
        return tv;
    }

    private void renderCurrentSession() {
        if (messagesContainer == null || store == null) return;
        messagesContainer.removeAllViews();
        ChatStore.Session s = store.current();
        if (s == null || s.msgs.isEmpty()) {
            TextView hint = Ui.text(this, "开始和豆包对话吧。顶部可切换模型，「历史」查看会话。", 13, P.ink3, false);
            messagesContainer.addView(hint);
            updateSendButton();
            return;
        }
        for (int i = 0; i < s.msgs.size(); i++) {
            ChatStore.Msg m = s.msgs.get(i);
            boolean user = "user".equals(m.role);
            if (user) {
                String text = m.content == null ? "" : m.content;
                if (m.images != null && !m.images.isEmpty()) {
                    text = text + (text.isEmpty() ? "" : "\n") + "[图片×" + m.images.size() + "]";
                }
                if (m.files != null && !m.files.isEmpty()) {
                    StringBuilder fb = new StringBuilder();
                    for (int k = 0; k < m.files.size(); k++) {
                        if (k > 0) fb.append("、");
                        fb.append(m.files.get(k).name);
                    }
                    text = text + (text.isEmpty() ? "" : "\n") + "[文件：" + fb + "]";
                }
                TextView tv = makeBubble(true, text);
                attachMessageMenu(tv, text);
                messagesContainer.addView(tv, bubbleLp(true));
            } else {
                boolean isLast = i == s.msgs.size() - 1;
                messagesContainer.addView(buildAssistantMessage(m, isLast), bubbleLp(false));
            }
        }
        scrollChatToBottom();
        updateSendButton();
    }

    private LinearLayout buildAssistantMessage(final ChatStore.Msg m, final boolean isLast) {
        LinearLayout wrap = Ui.vbox(this);
        if (m.model != null && !m.model.isEmpty()) {
            TextView label = Ui.text(this, modelNameOf(m.model), 10, P.ink3, false);
            wrap.addView(label);
        }
        TextView tv = makeBubble(false, "");
        tv.setText(Md.render(m.content == null ? "" : m.content, P.surface2));
        try {
            Linkify.addLinks(tv, Linkify.WEB_URLS);
        } catch (Exception ignored) {
        }
        attachMessageMenu(tv, m.content == null ? "" : m.content);
        wrap.addView(tv);

        LinearLayout actions = Ui.hbox(this);
        addAction(actions, "复制", v -> {
            copy("assistant", m.content == null ? "" : m.content);
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
        });
        if (Md.hasCode(m.content)) {
            addAction(actions, "复制代码", v -> {
                copy("code", Md.firstCodeBlock(m.content));
                Toast.makeText(this, "已复制代码块", Toast.LENGTH_SHORT).show();
            });
        }
        addAction(actions, "朗读", v -> speak(m.content == null ? "" : m.content));
        addAction(actions, "分享", v -> shareText(m.content == null ? "" : m.content));
        if (isLast) {
            addAction(actions, "重新生成", v -> regenerateLast());
        }
        wrap.addView(actions);
        return wrap;
    }

    private void addAction(LinearLayout row, String label, View.OnClickListener click) {
        TextView b = Ui.text(this, label, 11, P.accent, true);
        b.setPadding(d(6), d(4), d(8), d(2));
        b.setOnClickListener(click);
        row.addView(b);
    }

    private void attachMessageMenu(View view, final String text) {
        view.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setItems(new String[]{"复制", "分享"}, (d, which) -> {
                        if (which == 0) {
                            copy("message", text);
                            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                        } else {
                            shareText(text);
                        }
                    })
                    .show();
            return true;
        });
    }

    private void shareText(String text) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(i, "分享"));
        } catch (Exception e) {
            Toast.makeText(this, "分享失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void regenerateLast() {
        ChatStore.Session cur = store.current();
        if (cur == null) return;
        if (isSending(cur.id)) {
            Toast.makeText(this, "还在回复中", Toast.LENGTH_SHORT).show();
            return;
        }
        store.removeTrailingAssistant(cur.id);
        renderCurrentSession();
        if (!compareModelB.isEmpty() && !compareModelB.equals(selectedModel)) {
            startCompare(cur.id);
        } else {
            startRequest(cur.id);
        }
    }

    private void showCompareDialog() {
        int n = availableModels.size();
        if (n == 0) return;
        final String[] names = new String[n + 1];
        names[0] = compareModelB.isEmpty()
                ? "关闭对比（当前未开启）"
                : "关闭对比（当前：" + modelNameOf(compareModelB) + "）";
        for (int i = 0; i < n; i++) {
            names[i + 1] = "对比：" + availableModels.get(i).name;
        }
        new AlertDialog.Builder(this)
                .setTitle("双模型对比（A：当前模型 " + modelNameOf(selectedModel) + "）")
                .setItems(names, (d, which) -> {
                    if (which == 0) {
                        compareModelB = "";
                        Toast.makeText(this, "已关闭对比", Toast.LENGTH_SHORT).show();
                    } else {
                        ModelInfo m = availableModels.get(which - 1);
                        compareModelB = m.id;
                        Toast.makeText(this, "对比已开启：" + modelNameOf(selectedModel) + " vs " + m.name, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showHistoryDialog() {
        final Dialog dlg = new Dialog(this);
        LinearLayout box = Ui.vbox(this);
        int pad = d(16);
        box.setPadding(pad, d(14), pad, d(10));
        box.setBackground(Ui.round(P.surface, 20, this));
        box.addView(Ui.text(this, "会话历史（" + store.all().size() + "）", 16, P.ink, true));

        final EditText search = new EditText(this);
        search.setHint("搜索会话或消息…");
        search.setTextSize(13);
        search.setTextColor(P.ink);
        search.setHintTextColor(P.ink3);
        search.setBackground(Ui.round(P.surface2, 12, this));
        search.setPadding(d(10), d(6), d(10), d(6));
        box.addView(search, mt(d(8)));

        ScrollView sv = new ScrollView(this);
        final LinearLayout list = Ui.vbox(this);
        final List<ChatStore.Session> sessions = new ArrayList<>(store.all());
        final List<ChatStore.Session> ordered = new ArrayList<>();
        for (ChatStore.Session s : sessions) if (s.starred) ordered.add(s);
        for (ChatStore.Session s : sessions) if (!s.starred) ordered.add(s);

        final List<LinearLayout> rows = new ArrayList<>();
        final List<ChatStore.Session> rowSessions = new ArrayList<>();
        for (final ChatStore.Session s : ordered) {
            LinearLayout row = Ui.hbox(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            final TextView title = Ui.text(this, (s.starred ? "★ " : "") + s.title, 14, P.ink, false);
            title.setMaxLines(1);
            final TextView star = Ui.text(this, s.starred ? "★" : "☆", 14, s.starred ? P.warn : P.ink3, true);
            star.setPadding(d(4), d(8), d(6), d(8));
            star.setOnClickListener(v -> {
                boolean nv = !s.starred;
                s.starred = nv;
                store.setStarred(s.id, nv);
                star.setText(nv ? "★" : "☆");
                star.setTextColor(nv ? P.warn : P.ink3);
                title.setText((nv ? "★ " : "") + s.title);
            });
            row.addView(star);
            row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            title.setOnClickListener(v -> {
                store.switchTo(s.id);
                renderCurrentSession();
                dlg.dismiss();
            });
            TextView rename = Ui.text(this, "改名", 12, P.accent, true);
            rename.setPadding(d(6), d(8), d(6), d(8));
            rename.setOnClickListener(v -> promptRenameSession(s, dlg));
            row.addView(rename);
            TextView del = Ui.text(this, "删除", 12, P.bad, true);
            del.setPadding(d(6), d(8), d(2), d(8));
            del.setOnClickListener(v -> confirmDeleteSession(s, dlg));
            row.addView(del);
            list.addView(row);
            rows.add(row);
            rowSessions.add(s);
        }
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence ch, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence ch, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable ed) {
                String q = ed.toString().trim().toLowerCase(Locale.CHINA);
                for (int i = 0; i < rows.size(); i++) {
                    ChatStore.Session s = rowSessions.get(i);
                    boolean match = q.isEmpty() || s.title.toLowerCase(Locale.CHINA).contains(q);
                    if (!match) {
                        for (ChatStore.Msg m : s.msgs) {
                            if (m.content != null && m.content.toLowerCase(Locale.CHINA).contains(q)) {
                                match = true;
                                break;
                            }
                        }
                    }
                    rows.get(i).setVisibility(match ? View.VISIBLE : View.GONE);
                }
            }
        });
        sv.addView(list);
        box.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, d(250)));

        LinearLayout btnRow = Ui.hbox(this);
        TextView exportCopy = Ui.text(this, "复制会话", 12, P.accent, true);
        exportCopy.setPadding(d(8), d(10), d(8), d(6));
        exportCopy.setOnClickListener(v -> {
            copy("chat", ChatStore.exportText(store.current()));
            Toast.makeText(this, "已复制当前会话", Toast.LENGTH_SHORT).show();
            dlg.dismiss();
        });
        btnRow.addView(exportCopy);
        TextView exportMd = Ui.text(this, "导出 .md 文件", 12, P.accent, true);
        exportMd.setPadding(d(8), d(10), d(8), d(6));
        exportMd.setOnClickListener(v -> exportCurrentSessionMd());
        btnRow.addView(exportMd);
        box.addView(btnRow);

        TextView close = Ui.text(this, "关闭", 14, P.ink2, true);
        close.setGravity(Gravity.CENTER);
        close.setPadding(d(8), d(10), d(8), d(6));
        close.setOnClickListener(v -> dlg.dismiss());
        box.addView(close);

        dlg.setContentView(box);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dlg.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void promptRenameSession(final ChatStore.Session s, final Dialog parent) {
        final EditText input = new EditText(this);
        input.setText(s.title);
        input.setSelection(s.title.length());
        new AlertDialog.Builder(this)
                .setTitle("重命名会话")
                .setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    store.rename(s.id, input.getText().toString());
                    if (parent != null) parent.dismiss();
                    showHistoryDialog();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteSession(final ChatStore.Session s, final Dialog parent) {
        new AlertDialog.Builder(this)
                .setTitle("删除会话")
                .setMessage("确定删除「" + s.title + "」吗？")
                .setPositiveButton("删除", (d, w) -> {
                    store.delete(s.id);
                    renderCurrentSession();
                    if (parent != null) parent.dismiss();
                    showHistoryDialog();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportCurrentSessionMd() {
        ChatStore.Session s = store.current();
        if (s == null) return;
        StringBuilder b = new StringBuilder();
        b.append("# ").append(s.title).append("\n\n");
        for (ChatStore.Msg m : s.msgs) {
            b.append("user".equals(m.role) ? "**我：**\n\n" : "**豆包：**\n\n");
            b.append(m.content == null ? "" : m.content).append("\n\n");
            if (m.images != null && !m.images.isEmpty()) {
                b.append("[图片×").append(m.images.size()).append("]\n\n");
            }
            if (m.files != null && !m.files.isEmpty()) {
                b.append("[文件：");
                for (int i = 0; i < m.files.size(); i++) {
                    if (i > 0) b.append("、");
                    b.append(m.files.get(i).name);
                }
                b.append("]\n\n");
            }
        }
        pendingExportText = b.toString();
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("text/markdown");
            i.putExtra(Intent.EXTRA_TITLE, "doubao-chat-"
                    + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".md");
            startActivityForResult(i, REQ_EXPORT_TEXT);
        } catch (Exception e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void pickImage() {
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(i, "选择图片"), REQ_IMAGE);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开图片选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void handlePickedImage(Uri uri) {
        try {
            byte[] data = readBytes(uri, 8 << 20);
            if (data == null || data.length == 0) {
                Toast.makeText(this, "读取图片失败", Toast.LENGTH_SHORT).show();
                return;
            }
            String mime = getContentResolver().getType(uri);
            if (mime == null || !mime.startsWith("image/")) mime = "image/jpeg";
            String format = mime.contains("png") ? "png" : (mime.contains("gif") ? "gif" : "jpg");
            ChatStore.Img im = new ChatStore.Img();
            im.name = "image." + format;
            im.mime = mime;
            im.b64 = Base64.encodeToString(data, Base64.NO_WRAP);
            pendingImages.add(im);
            updatePendingImagesUi();
        } catch (Exception e) {
            Toast.makeText(this, "读取图片失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void pickFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/pdf", "text/plain", "text/csv", "text/markdown",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-powerpoint",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/json"
            });
            startActivityForResult(i, REQ_FILE);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void handlePickedFile(Uri uri) {
        try {
            byte[] data = readBytes(uri, 12 << 20);
            if (data == null || data.length == 0) {
                Toast.makeText(this, "读取文件失败", Toast.LENGTH_SHORT).show();
                return;
            }
            String mime = getContentResolver().getType(uri);
            if (mime == null) mime = "application/octet-stream";
            String name = uri.getLastPathSegment();
            if (name == null || name.isEmpty()) name = "file";
            int p = name.lastIndexOf('/');
            if (p >= 0) name = name.substring(p + 1);
            if (!name.contains(".")) {
                if ("application/pdf".equals(mime)) name += ".pdf";
                else if (mime.startsWith("text/")) name += ".txt";
                else name += ".bin";
            }
            ChatStore.FileAtt fa = new ChatStore.FileAtt();
            fa.name = name;
            fa.mime = mime;
            fa.b64 = Base64.encodeToString(data, Base64.NO_WRAP);
            pendingFiles.add(fa);
            updatePendingFilesUi();
        } catch (Exception e) {
            Toast.makeText(this, "读取文件失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void updatePendingImagesUi() {
        if (tvPendingImages == null) return;
        if (pendingImages.isEmpty()) {
            tvPendingImages.setVisibility(View.GONE);
        } else {
            tvPendingImages.setVisibility(View.VISIBLE);
            tvPendingImages.setText("已选 " + pendingImages.size() + " 张图片（点击清除）");
        }
    }

    private void updatePendingFilesUi() {
        if (tvPendingFiles == null) return;
        if (pendingFiles.isEmpty()) {
            tvPendingFiles.setVisibility(View.GONE);
        } else {
            StringBuilder sb = new StringBuilder("已选文件：");
            for (int i = 0; i < pendingFiles.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(pendingFiles.get(i).name);
            }
            sb.append("（点击清除）");
            tvPendingFiles.setVisibility(View.VISIBLE);
            tvPendingFiles.setText(sb.toString());
        }
    }

    private byte[] readBytes(Uri uri, int max) throws IOException {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) return null;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() + n > max) throw new IOException("文件太大（最大 12MB）");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    private void bindSearchChip() {
        if (searchChip == null) return;
        boolean on = prefs.getBoolean("web_search", false);
        searchChip.setText(on ? "联网：开" : "联网：关");
        searchChip.setTextColor(on ? P.accent : P.ink2);
        searchChip.setBackground(Ui.round(on ? P.accentSoft : P.surface2, 12, this));
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = d(8);
        return lp;
    }

    private void initTts() {
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS && tts != null) {
                try {
                    tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void speak(String text) {
        if (tts == null || text == null || text.isEmpty()) return;
        try {
            tts.stop();
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "doubao");
        } catch (Exception ignored) {
        }
    }

    private void startVoiceInput() {
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "请说话…");
            startActivityForResult(i, REQ_SPEECH);
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的语音识别服务", Toast.LENGTH_SHORT).show();
        }
    }

    private void showImageGenDialog() {
        final EditText input = new EditText(this);
        input.setHint("描述想画的图，例如：一只在月球上钓鱼的猫");
        input.setText(chatInput.getText().toString().trim());
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("画图")
                .setView(input)
                .setPositiveButton("下一步", (d, w) -> {
                    String p = input.getText().toString().trim();
                    if (p.isEmpty()) {
                        Toast.makeText(this, "请先输入画面描述", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    showRatioPicker(p);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showRatioPicker(final String prompt) {
        final String[] ratios = {"1:1", "16:9", "9:16", "4:3", "3:4"};
        new AlertDialog.Builder(this)
                .setTitle("选择比例")
                .setItems(ratios, (d, which) -> generateImage(prompt, ratios[which]))
                .setNegativeButton("取消", null)
                .show();
    }

    private void generateImage(final String prompt, final String ratio) {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty() || !gatewayRunning) {
            Toast.makeText(this, "网关未运行，请先在「总览」里启动网关", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在画图，请稍候…", Toast.LENGTH_SHORT).show();
        final ChatStore.Session cur = store.current();
        final String sid = cur == null ? null : cur.id;
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(GatewayManager.BASE_URL + "/images/generations");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(0);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Authorization", "Bearer " + key);
                JSONObject body = new JSONObject();
                body.put("prompt", prompt);
                body.put("size", ratio);
                body.put("n", 1);
                body.put("response_format", "b64_json");
                if (!pendingImages.isEmpty()) {
                    ChatStore.Img ref = pendingImages.get(0);
                    body.put("image", "data:" + ref.mime + ";base64," + ref.b64);
                    body.put("image_name", ref.name);
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
                int code = conn.getResponseCode();
                String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                if (code != 200) {
                    final String msg = extractError(text);
                    ui.post(() -> Toast.makeText(this, "画图失败：" + msg, Toast.LENGTH_LONG).show());
                    return;
                }
                JSONArray data = new JSONObject(text).optJSONArray("data");
                Bitmap bmp = null;
                String urlStr = "";
                if (data != null && data.length() > 0) {
                    JSONObject item = data.optJSONObject(0);
                    if (item != null) {
                        String b64 = item.optString("b64_json", "");
                        urlStr = item.optString("url", "");
                        if (!b64.isEmpty()) {
                            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                            bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                        }
                    }
                }
                if (bmp == null && !urlStr.isEmpty()) {
                    HttpURLConnection c2 = null;
                    try {
                        c2 = (HttpURLConnection) new URL(urlStr).openConnection();
                        c2.setConnectTimeout(10000);
                        c2.setReadTimeout(30000);
                        if (c2.getResponseCode() == 200) {
                            byte[] bytes = readAllBytes(c2.getInputStream(), 20 << 20);
                            bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (c2 != null) c2.disconnect();
                    }
                }
                final Bitmap fb = bmp;
                final String furl = urlStr;
                final String note = "🎨 图片生成\n提示词：" + prompt + "\n比例：" + ratio
                        + (furl.isEmpty() ? "" : "\n" + furl);
                ui.post(() -> {
                    if (sid != null) {
                        ChatStore.Msg am = new ChatStore.Msg();
                        am.role = "assistant";
                        am.model = "";
                        am.content = note;
                        store.addMsgTo(sid, am);
                        ChatStore.Session curNow = store.current();
                        if (curNow != null && sid.equals(curNow.id)) renderCurrentSession();
                    }
                    if (fb != null) {
                        showImageResultDialog(prompt, ratio, fb, furl);
                    } else if (!furl.isEmpty()) {
                        copy("image_url", furl);
                        Toast.makeText(this, "已复制图片链接", Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(this, "图片解码失败", Toast.LENGTH_SHORT).show();
                    }
                    maybeAutoWebdavBackup();
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                ui.post(() -> Toast.makeText(this, "画图失败：" + msg, Toast.LENGTH_LONG).show());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "image-gen").start();
    }

    private static byte[] readAllBytes(InputStream is, int max) throws IOException {
        if (is == null) return null;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                if (bos.size() + n > max) throw new IOException("内容过大");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            is.close();
        }
    }

    private void showImageResultDialog(final String prompt, final String ratio, final Bitmap bmp, final String url) {
        final Dialog dlg = new Dialog(this);
        LinearLayout box = Ui.vbox(this);
        int pad = d(14);
        box.setPadding(pad, pad, pad, d(8));
        box.setBackground(Ui.round(P.surface, 20, this));
        box.addView(Ui.text(this, "🎨 " + prompt, 14, P.ink, true));
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageBitmap(bmp);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.55f);
        box.addView(iv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        LinearLayout row = Ui.hbox(this);
        TextView save = Ui.button(this, "保存到相册", P.accent, Color.WHITE, v -> saveBitmapToGallery(bmp));
        row.addView(save, weighted(0));
        if (!url.isEmpty()) {
            TextView cp = Ui.button(this, "复制链接", P.surface2, P.accent, v -> {
                copy("image_url", url);
                Toast.makeText(this, "已复制链接", Toast.LENGTH_SHORT).show();
            });
            row.addView(cp, weighted(d(8)));
        }
        box.addView(row, mt(d(10)));
        TextView close = Ui.text(this, "关闭", 14, P.ink2, true);
        close.setGravity(Gravity.CENTER);
        close.setPadding(d(8), d(10), d(8), d(4));
        close.setOnClickListener(v -> dlg.dismiss());
        box.addView(close);
        dlg.setContentView(box);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dlg.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void saveBitmapToGallery(Bitmap bmp) {
        try {
            String name = "doubao_" + System.currentTimeMillis() + ".png";
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            if (Build.VERSION.SDK_INT >= 29) {
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DoubaoAgent");
            }
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) {
                Toast.makeText(this, "无法创建图片文件", Toast.LENGTH_SHORT).show();
                return;
            }
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new IOException("无法写入");
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
            }
            Toast.makeText(this, "已保存到相册 Pictures/DoubaoAgent", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void writeTextExport(Uri uri) {
        if (pendingExportText == null) return;
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            if (os == null) throw new IOException("无法写入文件");
            os.write(pendingExportText.getBytes(StandardCharsets.UTF_8));
            Toast.makeText(this, "已导出", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // --------------------------------------------------------------------- 日志

    private View buildLogs() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(d(16), d(6), d(16), d(20));
        sv.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card = Ui.card(this, P);
        LinearLayout row = Ui.hbox(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(Ui.text(this, "网关日志", 15, P.ink, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView bRefresh = Ui.text(this, "刷新", 13, P.accent, true);
        bRefresh.setPadding(d(8), d(4), d(8), d(4));
        bRefresh.setOnClickListener(v -> loadLogs());
        row.addView(bRefresh);
        TextView bCopy = Ui.text(this, "复制", 13, P.accent, true);
        bCopy.setPadding(d(8), d(4), d(8), d(4));
        bCopy.setOnClickListener(v -> {
            String t = logView.getText().toString();
            if (!t.isEmpty()) {
                copy("gateway_log", t);
                Toast.makeText(this, "已复制日志", Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(bCopy);
        card.addView(row);

        logView = Ui.text(this, "暂无日志", 12, P.ink2, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setBackground(Ui.round(P.surface2, 12, this));
        logView.setPadding(d(10), d(10), d(10), d(10));
        card.addView(logView, mt(d(10)));
        addBoxed(box, card);

        TextView hint = Ui.text(this, "日志文件：files/gateway/gateway.log", 11, P.ink3, false);
        box.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private void loadLogs() {
        new Thread(() -> {
            String text;
            try {
                File f = GatewayManager.logFile(this);
                if (!f.exists()) {
                    text = "暂无日志";
                } else {
                    String all = GatewayManager.readAll(f);
                    if (all.trim().isEmpty()) text = "网关日志为空";
                    else text = all.length() > 24000 ? all.substring(all.length() - 24000) : all;
                }
            } catch (Exception e) {
                text = "读取日志失败：" + e.getMessage();
            }
            final String out = text;
            ui.post(() -> {
                if (logView != null) logView.setText(out);
            });
        }, "load-logs").start();
    }

    // --------------------------------------------------------------------- 设置

    private View buildSettings() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(d(16), d(6), d(16), d(20));
        sv.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 接口信息
        LinearLayout api = Ui.card(this, P);
        api.addView(Ui.text(this, "接口信息", 15, P.ink, true));
        TextView baseValue = Ui.text(this, "http://127.0.0.1:7865/v1", 12, P.ink2, false);
        baseValue.setTextIsSelectable(true);
        api.addView(kvRow("Base URL", baseValue, "复制", v -> {
            copy("base_url", "http://127.0.0.1:7865/v1");
            Toast.makeText(this, "已复制 Base URL", Toast.LENGTH_SHORT).show();
        }), mt(d(6)));
        tvSettingsKey = Ui.text(this, "—", 12, P.ink2, false);
        tvSettingsKey.setTextIsSelectable(true);
        api.addView(kvRow("API Key", tvSettingsKey, "复制", v -> copyKey()), mt(d(2)));
        api.addView(Ui.text(this, "把上面两项填到支持 OpenAI 接口的客户端即可使用；Key 只在 App 里显示。",
                12, P.ink3, false), mt(d(8)));
        addBoxed(box, api);

        // 网关
        LinearLayout gw = Ui.card(this, P);
        gw.addView(Ui.text(this, "网关", 15, P.ink, true));
        TextView addr = Ui.text(this, "127.0.0.1:7865（仅本机回环，跨设备请用 adb forward）", 12, P.ink2, false);
        gw.addView(kvRow("监听地址", addr, "", null), mt(d(6)));
        tvSettingsState = Ui.text(this, "—", 12, P.ink2, false);
        gw.addView(kvRow("运行状态", tvSettingsState, "", null), mt(d(2)));
        LinearLayout bts = Ui.hbox(this);
        TextView s1 = Ui.button(this, "启动网关", P.accent, Color.WHITE, v -> {
            startGatewayAndService();
            ui.postDelayed(this::refreshAll, 1500);
        });
        TextView s2 = Ui.button(this, "停止网关", P.surface2, P.ink, v -> {
            GatewayManager.stop();
            stopService(new Intent(this, GatewayService.class));
            ui.postDelayed(this::refreshAll, 400);
        });
        bts.addView(s1, weighted(0));
        bts.addView(s2, weighted(d(8)));
        gw.addView(bts, mt(d(12)));
        gw.addView(Ui.text(this, "前台服务 + PARTIAL_WAKE_LOCK 保活，锁屏后网关继续运行。",
                12, P.ink3, false), mt(d(8)));
        tvSettingsBattery = Ui.text(this, batteryText(), 12, P.ink2, false);
        gw.addView(kvRow("电池优化", tvSettingsBattery, "去忽略", v -> requestIgnoreBattery()), mt(d(4)));
        TextView sysBtn = Ui.button(this, "打开系统设置（自启动 / 电池）", P.surface2, P.ink,
                v -> openAppSettings());
        gw.addView(sysBtn, mt(d(10)));
        addBoxed(box, gw);

        // 对话设置
        LinearLayout pref = Ui.card(this, P);
        pref.addView(Ui.text(this, "对话设置", 15, P.ink, true));
        pref.addView(Ui.text(this, "系统提示词（每次请求自动放在最前面）", 12, P.ink3, false), mt(d(8)));
        etSystemPrompt = new EditText(this);
        etSystemPrompt.setText(prefs.getString("system_prompt", ""));
        etSystemPrompt.setHint("例如：你是一个简洁专业的中文助手");
        etSystemPrompt.setTextSize(13);
        etSystemPrompt.setTextColor(P.ink);
        etSystemPrompt.setHintTextColor(P.ink3);
        etSystemPrompt.setBackground(Ui.round(P.surface2, 12, this));
        etSystemPrompt.setPadding(d(10), d(8), d(10), d(8));
        etSystemPrompt.setMaxLines(4);
        pref.addView(etSystemPrompt, mt(d(6)));
        TextView savePrompt = Ui.button(this, "保存系统提示词", P.surface2, P.accent, v -> {
            prefs.edit().putString("system_prompt", etSystemPrompt.getText().toString()).apply();
            Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        });
        pref.addView(savePrompt, mt(d(8)));
        LinearLayout ar = Ui.hbox(this);
        ar.setGravity(Gravity.CENTER_VERTICAL);
        ar.addView(Ui.text(this, "自动路由（简单问题用轻量模型，复杂问题用大型模型）", 13, P.ink2, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        swAutoRoute = new Switch(this);
        swAutoRoute.setChecked(prefs.getBoolean("auto_route", false));
        swAutoRoute.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("auto_route", on).apply());
        ar.addView(swAutoRoute);
        pref.addView(ar, mt(d(10)));
        addBoxed(box, pref);

        // Web 控制台
        LinearLayout web = Ui.card(this, P);
        web.addView(Ui.text(this, "本地 Web 控制台", 15, P.ink, true));
        web.addView(Ui.text(this, "网关自带浏览器聊天页：本机打开 http://127.0.0.1:7865/ ；电脑上可先 adb forward tcp:7865 tcp:7865 再访问同一地址。",
                12, P.ink2, false), mt(d(8)));
        TextView openWeb = Ui.button(this, "打开 Web 控制台", P.accent, Color.WHITE,
                v -> openUrl("http://127.0.0.1:7865/"));
        web.addView(openWeb, mt(d(10)));
        addBoxed(box, web);

        // 数据与备份
        LinearLayout backup = Ui.card(this, P);
        backup.addView(Ui.text(this, "数据与备份", 15, P.ink, true));
        backup.addView(Ui.text(this, "导出对话、设置；可选是否包含账号 Cookie（文件请妥善保管）。",
                12, P.ink2, false), mt(d(8)));
        LinearLayout brow = Ui.hbox(this);
        TextView exp = Ui.button(this, "导出备份", P.surface2, P.accent, v -> startExportBackup());
        TextView imp = Ui.button(this, "导入备份", P.surface2, P.accent, v -> startImportBackup());
        brow.addView(exp, weighted(0));
        brow.addView(imp, weighted(d(8)));
        backup.addView(brow, mt(d(10)));
        addBoxed(box, backup);

        // 外观
        LinearLayout look = Ui.card(this, P);
        look.addView(Ui.text(this, "外观", 15, P.ink, true));
        LinearLayout lookRow = Ui.hbox(this);
        TextView themeBtn = Ui.button(this, "主题：" + themeLabel(), P.surface2, P.accent, v -> showThemeDialog());
        TextView fontBtn = Ui.button(this, "字号：" + fontLabel(), P.surface2, P.accent, v -> showFontDialog());
        lookRow.addView(themeBtn, weighted(0));
        lookRow.addView(fontBtn, weighted(d(8)));
        look.addView(lookRow, mt(d(10)));
        addBoxed(box, look);

        // 请求设置
        LinearLayout reqCard = Ui.card(this, P);
        reqCard.addView(Ui.text(this, "请求设置", 15, P.ink, true));
        reqCard.addView(Ui.text(this, "读取超时（秒，0 = 不限）；重试次数（0–3）", 12, P.ink3, false), mt(d(6)));
        LinearLayout reqRow = Ui.hbox(this);
        etTimeout = makeSmallInput("超时(秒)", String.valueOf(prefs.getInt("chat_timeout_sec", 0)));
        etRetries = makeSmallInput("重试次数", String.valueOf(prefs.getInt("chat_retries", 0)));
        etTimeout.setInputType(InputType.TYPE_CLASS_NUMBER);
        etRetries.setInputType(InputType.TYPE_CLASS_NUMBER);
        reqRow.addView(etTimeout, weighted(0));
        reqRow.addView(etRetries, weighted(d(8)));
        reqCard.addView(reqRow, mt(d(8)));
        TextView saveReq = Ui.button(this, "保存请求设置", P.surface2, P.accent, v -> saveRequestSettings());
        reqCard.addView(saveReq, mt(d(8)));
        addBoxed(box, reqCard);

        // 提示词库 / 角色卡
        LinearLayout plib = Ui.card(this, P);
        plib.addView(Ui.text(this, "提示词库 / 角色卡", 15, P.ink, true));
        plib.addView(Ui.text(this, "保存多套系统提示词，可导入 SillyTavern 角色卡（JSON / PNG）。", 12, P.ink2, false), mt(d(6)));
        LinearLayout prow = Ui.hbox(this);
        TextView savePreset = Ui.button(this, "保存为预设", P.surface2, P.accent, v -> promptSavePreset());
        TextView libBtn = Ui.button(this, "提示词库", P.surface2, P.accent, v -> showPromptLibrary());
        prow.addView(savePreset, weighted(0));
        prow.addView(libBtn, weighted(d(8)));
        plib.addView(prow, mt(d(10)));
        TextView importCardBtn = Ui.button(this, "导入角色卡（JSON / PNG）", P.surface2, P.accent, v -> pickRoleCard());
        plib.addView(importCardBtn, mt(d(8)));
        addBoxed(box, plib);

        // 局域网
        LinearLayout lanCard = Ui.card(this, P);
        lanCard.addView(Ui.text(this, "局域网模式", 15, P.ink, true));
        lanCard.addView(Ui.text(this, "开启后同一 Wi-Fi 下的电脑 / 平板可用 http://手机IP:7866/v1（同一个 API Key）。关闭则只监听本机。",
                12, P.ink2, false), mt(d(6)));
        LinearLayout lanRow = Ui.hbox(this);
        lanRow.setGravity(Gravity.CENTER_VERTICAL);
        lanRow.addView(Ui.text(this, "允许局域网访问", 13, P.ink2, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        swLan = new Switch(this);
        swLan.setChecked(false);
        swLan.setOnCheckedChangeListener((b, on) -> toggleLan(on));
        lanRow.addView(swLan);
        lanCard.addView(lanRow, mt(d(10)));
        tvLanAddr = Ui.text(this, "—", 12, P.ink2, false);
        tvLanAddr.setTextIsSelectable(true);
        lanCard.addView(tvLanAddr, mt(d(8)));
        addBoxed(box, lanCard);

        // WebDAV
        LinearLayout davCard = Ui.card(this, P);
        davCard.addView(Ui.text(this, "WebDAV 备份", 15, P.ink, true));
        davCard.addView(Ui.text(this, "填写 WebDAV 文件地址，例如 https://dav.example.com/doubao-backup.json", 12, P.ink2, false), mt(d(6)));
        etWebdavUrl = makeSmallInput("WebDAV 地址", prefs.getString("webdav_url", ""));
        davCard.addView(etWebdavUrl, mt(d(8)));
        etWebdavUser = makeSmallInput("用户名", prefs.getString("webdav_user", ""));
        davCard.addView(etWebdavUser, mt(d(6)));
        etWebdavPass = makeSmallInput("密码", prefs.getString("webdav_pass", ""));
        etWebdavPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        davCard.addView(etWebdavPass, mt(d(6)));
        LinearLayout davAutoRow = Ui.hbox(this);
        davAutoRow.setGravity(Gravity.CENTER_VERTICAL);
        davAutoRow.addView(Ui.text(this, "自动备份（回复完成后，最多 5 分钟一次）", 12, P.ink2, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        swWebdavAuto = new Switch(this);
        swWebdavAuto.setChecked(prefs.getBoolean("webdav_auto", false));
        swWebdavAuto.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("webdav_auto", on).apply());
        davAutoRow.addView(swWebdavAuto);
        davCard.addView(davAutoRow, mt(d(8)));
        LinearLayout davBtnRow = Ui.hbox(this);
        TextView davSave = Ui.button(this, "保存并立即备份", P.accent, Color.WHITE, v -> saveWebdavAndBackup());
        TextView davRestore = Ui.button(this, "从 WebDAV 恢复", P.surface2, P.accent, v -> webdavRestore());
        davBtnRow.addView(davSave, weighted(0));
        davBtnRow.addView(davRestore, weighted(d(8)));
        davCard.addView(davBtnRow, mt(d(10)));
        addBoxed(box, davCard);

        // 诊断
        LinearLayout diagCard = Ui.card(this, P);
        diagCard.addView(Ui.text(this, "诊断", 15, P.ink, true));
        diagCard.addView(Ui.text(this, "导出版本、设备、网关状态、账号数量与最近日志（不包含完整 API Key 与 Cookie）。",
                12, P.ink2, false), mt(d(6)));
        TextView diagBtn = Ui.button(this, "导出诊断日志", P.surface2, P.accent, v -> exportDiagnostics());
        diagCard.addView(diagBtn, mt(d(10)));
        addBoxed(box, diagCard);

        // 应用更新
        LinearLayout upd = Ui.card(this, P);
        upd.addView(Ui.text(this, "应用更新", 15, P.ink, true));
        upd.addView(Ui.text(this, "当前版本 v" + currentVersionName(), 12, P.ink2, false), mt(d(6)));
        LinearLayout urow2 = Ui.hbox(this);
        TextView chk = Ui.button(this, "检查更新", P.surface2, P.accent, v -> checkUpdate());
        TextView pick = Ui.button(this, "选择 APK 安装", P.surface2, P.accent, v -> pickLocalApk());
        urow2.addView(chk, weighted(0));
        urow2.addView(pick, weighted(d(8)));
        upd.addView(urow2, mt(d(10)));
        addBoxed(box, upd);

        // 关于
        LinearLayout about = Ui.card(this, P);
        about.addView(Ui.text(this, "关于", 15, P.ink, true));
        about.addView(Ui.text(this, "豆包 Agent v0.4.1\n本地 OpenAI 兼容网关，上游为豆包网页端。\n文件上传 / 图片生成 / 联网搜索来源 / 双模型对比 / 后台生成通知 / 多会话 / 语音 / Markdown / 用量图表 / 局域网 / WebDAV 备份 / 提示词库与角色卡。",
                12, P.ink2, false), mt(d(8)));
        String fp = AppIdentity.certSha256(this);
        boolean sigOk = AppIdentity.verify(this);
        String sigText = (sigOk ? "签名校验：通过（官方签名）" : "签名校验：失败（安装包可能被篡改）")
                + "\n包名：" + getPackageName()
                + "\n签名指纹 SHA-256：\n" + AppIdentity.grouped(fp);
        TextView sigView = Ui.text(this, sigText, 11, sigOk ? P.ok : P.bad, false);
        sigView.setTextIsSelectable(true);
        about.addView(sigView, mt(d(8)));
        about.addView(Ui.text(this, "Cookie 与 API Key 只保存在本机私有目录；包含账号的备份文件会带 Cookie，请妥善保管。",
                12, P.ink3, false), mt(d(8)));
        addBoxed(box, about);
        return sv;
    }

    private LinearLayout kvRow(String label, TextView value, String actionLabel, View.OnClickListener click) {
        LinearLayout row = Ui.hbox(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView lab = Ui.text(this, label, 13, P.ink3, false);
        lab.setLayoutParams(new LinearLayout.LayoutParams(d(78), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(lab);
        row.addView(value, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (actionLabel != null && !actionLabel.isEmpty() && click != null) {
            TextView b = Ui.text(this, actionLabel, 13, P.accent, true);
            b.setPadding(d(8), d(6), d(4), d(6));
            b.setOnClickListener(click);
            row.addView(b);
        }
        return row;
    }

    // --------------------------------------------------------------------- 状态与公共操作

    private void startGatewayAndService() {
        Intent svc = new Intent(this, GatewayService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        new Thread(() -> {
            GatewayManager.start(getApplicationContext());
            GatewayManager.waitForHealth(30000);
            refreshAll();
        }, "gw-main-start").start();
    }

    private void refreshAll() {
        new Thread(() -> {
            boolean proc = GatewayManager.isRunning();
            String key = GatewayManager.apiKey(this);
            boolean healthy = false;
            if (proc) {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL("http://127.0.0.1:7865/healthz").openConnection();
                    c.setConnectTimeout(900);
                    c.setReadTimeout(900);
                    healthy = c.getResponseCode() == 200;
                } catch (Exception ignored) {
                } finally {
                    if (c != null) c.disconnect();
                }
            }
            final boolean fProc = proc;
            final boolean fHealthy = healthy;
            final String fKey = key;
            ui.post(() -> applyStatus(fProc, fHealthy, fKey));
            if (proc && healthy) {
                loadAccounts();
                loadModels(false, null);
                loadUsage();
                loadLan();
                if (currentTab == 3) loadLogs();
            }
        }, "refresh-all").start();
    }

    private void applyStatus(boolean running, boolean healthy, String key) {
        gatewayRunning = running && healthy;
        apiKey = key;
        if (gatewayRunning) {
            tvGatewayState.setText("运行中");
            tvGatewayState.setTextColor(P.ok);
            topPill.setText("运行中");
            topPill.setTextColor(P.ok);
            topPill.setBackground(Ui.round(P.okSoft, 8, this));
        } else if (running) {
            tvGatewayState.setText("启动中…");
            tvGatewayState.setTextColor(P.warn);
            topPill.setText("启动中");
            topPill.setTextColor(P.warn);
            topPill.setBackground(Ui.round(P.warnSoft, 8, this));
        } else {
            tvGatewayState.setText("未启动");
            tvGatewayState.setTextColor(P.ink);
            topPill.setText("未启动");
            topPill.setTextColor(P.ink2);
            topPill.setBackground(Ui.round(P.surface2, 8, this));
        }
        tvGatewayKey.setText("API Key  " + (key.isEmpty() ? "—" : key));
        if (tvSettingsKey != null) {
            tvSettingsKey.setText(key.isEmpty() ? "—" : key);
        }
        if (tvSettingsState != null) {
            tvSettingsState.setText(gatewayRunning ? "运行中" : (running ? "启动中…" : "未启动"));
            tvSettingsState.setTextColor(gatewayRunning ? P.ok : (running ? P.warn : P.ink2));
        }
        try {
            GatewayWidgetProvider.refresh(this);
        } catch (Exception ignored) {
        }
    }

    private void copyKey() {
        String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "还没有 API Key（先启动网关）", Toast.LENGTH_SHORT).show();
            return;
        }
        copy("api_key", key);
        Toast.makeText(this, "API Key 已复制", Toast.LENGTH_SHORT).show();
    }

    private void copy(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }

    // --------------------------------------------------------------------- 首次欢迎弹窗 / 电池优化

    private void checkAppSignatureOnStart() {
        try {
            if (!AppIdentity.verify(this)) {
                new AlertDialog.Builder(this)
                        .setTitle("应用签名校验失败")
                        .setMessage("当前安装包与本应用的官方签名不一致，可能被二次打包或修改。\n请从可信渠道重新下载安装。")
                        .setPositiveButton("我已知晓", null)
                        .show();
            }
        } catch (Exception ignored) {
        }
    }

    private void maybeShowWelcome() {
        SharedPreferences sp = getSharedPreferences("doubao_agent", MODE_PRIVATE);
        if (sp.getBoolean("welcome_star_shown", false)) return;
        sp.edit().putBoolean("welcome_star_shown", true).apply();
        showWelcomeDialog();
    }

    private void showWelcomeDialog() {
        final Dialog dlg = new Dialog(this);
        LinearLayout box = Ui.vbox(this);
        int pad = d(20);
        box.setPadding(pad, d(18), pad, d(10));
        box.setBackground(Ui.round(P.surface, 20, this));

        TextView star = Ui.text(this, "⭐", 36, P.ink, false);
        star.setGravity(Gravity.CENTER);
        box.addView(star);

        TextView title = Ui.text(this, "欢迎使用豆包 Agent~", 18, P.ink, true);
        title.setGravity(Gravity.CENTER);
        box.addView(title, mt(d(4)));

        TextView body = Ui.text(this,
                "这是一个免费开源的小工具。如果它让你的手机多了一点方便，欢迎到 GitHub 给项目点个 Star，这对开发者是很大的鼓励！",
                14, P.ink2, false);
        body.setLineSpacing(0f, 1.3f);
        box.addView(body, mt(d(10)));

        TextView plea = Ui.text(this, "就差你这一颗星星啦~", 14, P.accent, true);
        plea.setGravity(Gravity.CENTER);
        box.addView(plea, mt(d(8)));

        TextView go = Ui.button(this, "去 GitHub 点 Star", P.accent, Color.WHITE, v -> {
            dlg.dismiss();
            openUrl("https://github.com/xiaoyuaizaolian/dsh-go-plugins");
        });
        box.addView(go, mt(d(14)));

        LinearLayout row = Ui.hbox(this);
        row.setGravity(Gravity.CENTER);
        TextView supporters = Ui.text(this, "查看支持者", 13, P.accent, true);
        supporters.setPadding(d(10), d(10), d(10), d(6));
        supporters.setOnClickListener(v -> {
            dlg.dismiss();
            openUrl("https://github.com/xiaoyuaizaolian/dsh-go-plugins/stargazers");
        });
        TextView later = Ui.text(this, "下次再说", 13, P.ink3, true);
        later.setPadding(d(10), d(10), d(10), d(6));
        later.setOnClickListener(v -> dlg.dismiss());
        row.addView(supporters);
        row.addView(later);
        box.addView(row, mt(d(2)));

        dlg.setContentView(box);
        dlg.setCanceledOnTouchOutside(true);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dlg.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.88f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, "没有可用浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    private String batteryText() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            boolean ok = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            return ok ? "已忽略" : "未忽略";
        } catch (Exception e) {
            return "—";
        }
    }

    private void refreshBattery() {
        if (tvSettingsBattery == null) return;
        String t = batteryText();
        tvSettingsBattery.setText(t);
        if ("已忽略".equals(t)) tvSettingsBattery.setTextColor(P.ok);
        else if ("未忽略".equals(t)) tvSettingsBattery.setTextColor(P.warn);
        else tvSettingsBattery.setTextColor(P.ink2);
    }

    private void requestIgnoreBattery() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                Toast.makeText(this, "无法打开电池优化设置", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    // --------------------------------------------------------------- 用量 / 账号检测

    private void loadUsage() {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) return;
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:7865/__admin/usage").openConnection();
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setConnectTimeout(4000);
                c.setReadTimeout(6000);
                int code = c.getResponseCode();
                String body = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                if (code != 200) return;
                JSONObject root = new JSONObject(body);
                JSONObject today = root.optJSONObject("today");
                if (today == null) return;
                final int req = today.optInt("requests", 0);
                final int tokens = today.optInt("total_tokens", 0);
                final long ms = today.optLong("avg_ms", 0);
                final JSONArray days = root.optJSONArray("days");
                JSONArray marr = root.optJSONArray("by_model");
                StringBuilder mb = new StringBuilder();
                if (marr != null) {
                    for (int i = 0; i < marr.length() && i < 5; i++) {
                        JSONObject mo = marr.optJSONObject(i);
                        if (mo == null) continue;
                        if (mb.length() > 0) mb.append(" · ");
                        mb.append(modelNameOf(mo.optString("model", "")))
                                .append(" ").append(mo.optInt("requests", 0)).append("次");
                    }
                }
                final String fmb = mb.toString();
                ui.post(() -> {
                    if (tvUsageReq != null) tvUsageReq.setText(String.valueOf(req));
                    if (tvUsageTok != null) {
                        tvUsageTok.setText(tokens > 9999
                                ? String.format(Locale.US, "%.1fk", tokens / 1000.0)
                                : String.valueOf(tokens));
                    }
                    if (tvUsageMs != null) {
                        tvUsageMs.setText(ms > 0
                                ? (ms >= 1000 ? String.format(Locale.US, "%.1fs", ms / 1000.0) : ms + "ms")
                                : "—");
                    }
                    renderUsageChart(days);
                    if (tvUsageModels != null) {
                        tvUsageModels.setText(fmb.isEmpty() ? "" : "今日模型：" + fmb);
                    }
                });
            } catch (Exception ignored) {
            }
        }, "load-usage").start();
    }

    private void renderUsageChart(JSONArray days) {
        if (usageChart == null) return;
        usageChart.removeAllViews();
        if (days == null || days.length() == 0) return;
        int max = 1;
        for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            if (d != null) max = Math.max(max, d.optInt("requests", 0));
        }
        for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            if (d == null) continue;
            String date = d.optString("date", "");
            if (date.length() >= 10) date = date.substring(5);
            int req = d.optInt("requests", 0);
            int tok = d.optInt("total_tokens", 0);
            LinearLayout row = Ui.hbox(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(Ui.text(this, date, 10, P.ink3, false),
                    new LinearLayout.LayoutParams(d(40), ViewGroup.LayoutParams.WRAP_CONTENT));
            StringBuilder bar = new StringBuilder();
            int n = req <= 0 ? 1 : Math.max(1, Math.round(10f * req / max));
            for (int k = 0; k < n; k++) bar.append(req > 0 ? "█" : "·");
            row.addView(Ui.text(this, bar.toString(), 6, req > 0 ? P.accent : P.ink3, false));
            row.addView(Ui.text(this, " " + req + "次/" + tok + "tok", 10, P.ink3, false));
            usageChart.addView(row, mt(d(3)));
        }
    }

    private void checkAccounts() {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "网关未运行", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在检测账号…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:7865/__admin/accounts/check").openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(8000);
                c.setReadTimeout(180000);
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = c.getOutputStream()) {
                    os.write("{}".getBytes(StandardCharsets.UTF_8));
                }
                int code = c.getResponseCode();
                String body = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                int okN = 0, badN = 0;
                if (code == 200) {
                    try {
                        JSONArray results = new JSONObject(body).optJSONArray("results");
                        if (results != null) {
                            for (int i = 0; i < results.length(); i++) {
                                JSONObject o = results.optJSONObject(i);
                                if (o == null) continue;
                                if (o.optBoolean("ok", false)) okN++;
                                else badN++;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
                final int fok = okN;
                final int fbad = badN;
                ui.post(() -> {
                    if (code == 200) {
                        Toast.makeText(this, "检测完成：正常 " + fok + " / 异常 " + fbad, Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(this, "检测失败", Toast.LENGTH_SHORT).show();
                    }
                    loadAccounts();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    Toast.makeText(this, "检测失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                    loadAccounts();
                });
            }
        }, "check-accounts").start();
    }

    // --------------------------------------------------------------- 局域网 / 账号导入

    private void loadLan() {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) return;
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:7865/__admin/lan").openConnection();
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setConnectTimeout(4000);
                c.setReadTimeout(6000);
                int code = c.getResponseCode();
                String body = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                if (code != 200) return;
                JSONObject j = new JSONObject(body);
                final boolean en = j.optBoolean("enabled", false);
                JSONArray urls = j.optJSONArray("urls");
                StringBuilder sb = new StringBuilder();
                if (urls != null) {
                    for (int i = 0; i < urls.length(); i++) {
                        if (sb.length() > 0) sb.append("\n");
                        sb.append(urls.optString(i, ""));
                    }
                }
                final String text = sb.length() == 0 ? ("监听 " + j.optString("listen", "—")) : sb.toString();
                ui.post(() -> {
                    if (swLan != null) {
                        swLan.setOnCheckedChangeListener(null);
                        swLan.setChecked(en);
                        swLan.setOnCheckedChangeListener((b, on) -> toggleLan(on));
                    }
                    if (tvLanAddr != null) tvLanAddr.setText(text);
                });
            } catch (Exception ignored) {
            }
        }, "load-lan").start();
    }

    private void toggleLan(final boolean enable) {
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "网关未运行", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, enable ? "正在开启局域网访问…" : "正在关闭…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:7865/__admin/lan").openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(5000);
                c.setReadTimeout(10000);
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = c.getOutputStream()) {
                    os.write(("{\"enabled\":" + enable + "}").getBytes(StandardCharsets.UTF_8));
                }
                int code = c.getResponseCode();
                readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                ui.post(() -> {
                    Toast.makeText(this, code == 200 ? "已更新局域网设置" : "设置失败", Toast.LENGTH_SHORT).show();
                    loadLan();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    Toast.makeText(this, "设置失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                    loadLan();
                });
            }
        }, "toggle-lan").start();
    }

    private void importAccountsFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        String text = cs == null ? "" : cs.toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        final String key = GatewayManager.apiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "网关未运行", Toast.LENGTH_SHORT).show();
            return;
        }
        final String body;
        if (text.startsWith("[") || text.startsWith("{")) {
            body = text;
        } else if (!text.contains(" ") && text.length() > 20) {
            body = "{\"sessionid\":\"" + text.replace("\"", "") + "\"}";
        } else {
            Toast.makeText(this, "剪贴板内容需要是账号 JSON 或 sessionid", Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:7865/__admin/accounts").openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setRequestProperty("Content-Type", "application/json");
                c.setConnectTimeout(6000);
                c.setReadTimeout(10000);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
                int code = c.getResponseCode();
                readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                ui.post(() -> {
                    Toast.makeText(this, code == 200 ? "账号已导入" : "导入失败", Toast.LENGTH_SHORT).show();
                    loadAccounts();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "导入失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "import-accounts-clip").start();
    }

    // --------------------------------------------------------------- 备份 / 恢复

    private void startExportBackup() {
        new AlertDialog.Builder(this)
                .setTitle("导出备份")
                .setItems(new String[]{"包含账号（会导出 Cookie）", "仅对话与设置（不含账号）"}, (d, which) -> {
                    doExportBackup(which == 0);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String buildBackupString(boolean includeAccounts) {
        try {
            JSONObject out = new JSONObject();
            out.put("app", "doubao-agent");
            out.put("version", 1);
            out.put("exported_at", System.currentTimeMillis());
            out.put("chats", store.toJson());
            JSONObject pj = new JSONObject();
            pj.put("system_prompt", prefs.getString("system_prompt", ""));
            pj.put("auto_route", prefs.getBoolean("auto_route", false));
            pj.put("selected_model", selectedModel);
            out.put("prefs", pj);
            if (includeAccounts) {
                File cfg = GatewayManager.configFile(this);
                if (cfg.exists()) {
                    JSONObject cj = new JSONObject(GatewayManager.readAll(cfg));
                    JSONArray accs = cj.optJSONArray("accounts");
                    if (accs != null) out.put("accounts", accs);
                }
            }
            return out.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void doExportBackup(boolean includeAccounts) {
        backupJson = buildBackupString(includeAccounts);
        if (backupJson == null) {
            Toast.makeText(this, "生成备份失败", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE, "doubao-agent-backup-"
                    + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".json");
            startActivityForResult(i, REQ_BACKUP_EXPORT);
        } catch (Exception e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void writeBackup(Uri uri) {
        if (backupJson == null) return;
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            if (os == null) throw new IOException("无法写入文件");
            os.write(backupJson.getBytes(StandardCharsets.UTF_8));
            Toast.makeText(this, "备份已导出", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "写入备份失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void startImportBackup() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_BACKUP_IMPORT);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void readBackup(Uri uri) {
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) throw new IOException("无法读取文件");
            String text = readAll(in);
            in.close();
            applyBackupJson(text);
        } catch (Exception e) {
            Toast.makeText(this, "导入失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void applyBackupJson(String text) {
        try {
            JSONObject j = new JSONObject(text);
            JSONObject chats = j.optJSONObject("chats");
            if (chats != null) {
                store.fromJson(chats);
            }
            JSONObject pj = j.optJSONObject("prefs");
            if (pj != null) {
                prefs.edit()
                        .putString("system_prompt", pj.optString("system_prompt", ""))
                        .putBoolean("auto_route", pj.optBoolean("auto_route", false))
                        .apply();
            }
            if (etSystemPrompt != null) etSystemPrompt.setText(prefs.getString("system_prompt", ""));
            if (swAutoRoute != null) swAutoRoute.setChecked(prefs.getBoolean("auto_route", false));
            renderCurrentSession();
            JSONArray accs = j.optJSONArray("accounts");
            if (accs != null && accs.length() > 0) {
                final String key = GatewayManager.apiKey(this);
                if (!key.isEmpty()) {
                    final String body = accs.toString();
                    new Thread(() -> {
                        try {
                            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:7865/__admin/accounts").openConnection();
                            c.setRequestMethod("POST");
                            c.setDoOutput(true);
                            c.setRequestProperty("Authorization", "Bearer " + key);
                            c.setRequestProperty("Content-Type", "application/json");
                            c.setConnectTimeout(6000);
                            c.setReadTimeout(10000);
                            try (OutputStream os = c.getOutputStream()) {
                                os.write(body.getBytes(StandardCharsets.UTF_8));
                            }
                            int code = c.getResponseCode();
                            readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                            c.disconnect();
                            ui.post(this::refreshAll);
                        } catch (Exception ignored) {
                        }
                    }, "import-accounts").start();
                }
            }
            refreshAll();
            Toast.makeText(this, "备份已导入", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "导入失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // --------------------------------------------------------------- WebDAV 备份

    private void saveWebdavSettings() {
        prefs.edit()
                .putString("webdav_url", etWebdavUrl == null ? "" : etWebdavUrl.getText().toString().trim())
                .putString("webdav_user", etWebdavUser == null ? "" : etWebdavUser.getText().toString().trim())
                .putString("webdav_pass", etWebdavPass == null ? "" : etWebdavPass.getText().toString())
                .apply();
    }

    private void saveWebdavAndBackup() {
        saveWebdavSettings();
        Toast.makeText(this, "已保存，开始备份…", Toast.LENGTH_SHORT).show();
        webdavBackupNow(true);
    }

    private static String basicAuth(String user, String pass) {
        return "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private void webdavBackupNow(final boolean toast) {
        final String url = prefs.getString("webdav_url", "").trim();
        if (url.isEmpty()) {
            if (toast) Toast.makeText(this, "请先填写 WebDAV 地址", Toast.LENGTH_SHORT).show();
            return;
        }
        final String user = prefs.getString("webdav_user", "");
        final String pass = prefs.getString("webdav_pass", "");
        final String body = buildBackupString(true);
        if (body == null) return;
        if (toast) Toast.makeText(this, "正在上传备份…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = false;
            String err = "";
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestMethod("PUT");
                c.setDoOutput(true);
                c.setConnectTimeout(10000);
                c.setReadTimeout(60000);
                c.setRequestProperty("Authorization", basicAuth(user, pass));
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
                int code = c.getResponseCode();
                ok = code >= 200 && code < 300;
                if (!ok) err = "HTTP " + code;
            } catch (Exception e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                if (c != null) c.disconnect();
            }
            final boolean fok = ok;
            final String ferr = err;
            if (fok) prefs.edit().putLong("webdav_last", System.currentTimeMillis()).apply();
            if (toast) {
                ui.post(() -> Toast.makeText(this, fok ? "WebDAV 备份成功" : "备份失败：" + ferr, Toast.LENGTH_LONG).show());
            }
        }, "webdav-backup").start();
    }

    private void webdavRestore() {
        final String url = prefs.getString("webdav_url", "").trim();
        if (url.isEmpty()) {
            Toast.makeText(this, "请先填写 WebDAV 地址", Toast.LENGTH_SHORT).show();
            return;
        }
        final String user = prefs.getString("webdav_user", "");
        final String pass = prefs.getString("webdav_pass", "");
        Toast.makeText(this, "正在从 WebDAV 读取…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestProperty("Authorization", basicAuth(user, pass));
                c.setConnectTimeout(10000);
                c.setReadTimeout(60000);
                int code = c.getResponseCode();
                String text = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                if (code != 200) {
                    ui.post(() -> Toast.makeText(this, "读取失败：HTTP " + code, Toast.LENGTH_LONG).show());
                    return;
                }
                ui.post(() -> {
                    applyBackupJson(text);
                    Toast.makeText(this, "已从 WebDAV 恢复", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "读取失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            } finally {
                if (c != null) c.disconnect();
            }
        }, "webdav-restore").start();
    }

    private void maybeAutoWebdavBackup() {
        if (!prefs.getBoolean("webdav_auto", false)) return;
        String url = prefs.getString("webdav_url", "").trim();
        if (url.isEmpty()) return;
        long last = prefs.getLong("webdav_last", 0);
        if (System.currentTimeMillis() - last < 5 * 60 * 1000L) return;
        webdavBackupNow(false);
    }

    // --------------------------------------------------------------- 应用更新

    private String currentVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0.0.0";
        }
    }

    private void checkUpdate() {
        Toast.makeText(this, "正在检查更新…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            String apkUrl = null;
            String ver = "";
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(
                        "https://api.github.com/repos/xiaoyuaizaolian/dsh-go-plugins/releases/latest").openConnection();
                c.setRequestProperty("User-Agent", "doubao-agent");
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setConnectTimeout(8000);
                c.setReadTimeout(12000);
                int code = c.getResponseCode();
                String body = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                c.disconnect();
                if (code == 200) {
                    JSONObject j = new JSONObject(body);
                    ver = j.optString("tag_name", "");
                    JSONArray assets = j.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject a = assets.optJSONObject(i);
                            if (a == null) continue;
                            String name = a.optString("name", "");
                            String url = a.optString("browser_download_url", "");
                            if (name.toLowerCase(Locale.US).endsWith(".apk") && !url.isEmpty()) {
                                apkUrl = url;
                                break;
                            }
                        }
                    }
                    if (apkUrl == null) {
                        msg = "GitHub 最新 Release 里没有 APK 资源";
                    } else if (ver.contains(currentVersionName())) {
                        msg = "已是最新版本（" + currentVersionName() + "）";
                        apkUrl = null;
                    } else {
                        msg = "发现新版本：" + ver;
                    }
                } else if (code == 404) {
                    msg = "暂无发布版本（可把新 APK 放到手机，用「选择 APK 安装」）";
                } else {
                    msg = "检查更新失败（HTTP " + code + "）";
                }
            } catch (Exception e) {
                msg = "检查更新失败：" + e.getMessage();
            }
            final String fm = msg;
            final String furl = apkUrl;
            ui.post(() -> {
                if (furl == null) {
                    Toast.makeText(this, fm, Toast.LENGTH_LONG).show();
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle("发现新版本")
                        .setMessage(fm + "\n\n是否下载并安装？")
                        .setPositiveButton("下载安装", (d, w) -> downloadUpdate(furl))
                        .setNegativeButton("取消", null)
                        .show();
            });
        }, "check-update").start();
    }

    private void pickLocalApk() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/vnd.android.package-archive"});
            startActivityForResult(i, REQ_INSTALL_APK);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void downloadUpdate(final String url) {
        try {
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (dm == null) return;
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle("豆包 Agent 更新");
            req.setDescription("正在下载新版本…");
            req.setMimeType("application/vnd.android.package-archive");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "DSH-Go/doubao-agent-update.apk");
            final long id = dm.enqueue(req);
            Toast.makeText(this, "开始下载更新…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                for (int i = 0; i < 900; i++) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    Cursor cur = null;
                    try {
                        cur = dm.query(new DownloadManager.Query().setFilterById(id));
                        if (!cur.moveToFirst()) continue;
                        int st = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        if (st == DownloadManager.STATUS_SUCCESSFUL) {
                            final Uri u = dm.getUriForDownloadedFile(id);
                            ui.post(() -> installApk(u));
                            return;
                        }
                        if (st == DownloadManager.STATUS_FAILED) {
                            ui.post(() -> Toast.makeText(this, "下载失败", Toast.LENGTH_SHORT).show());
                            return;
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (cur != null) cur.close();
                    }
                }
            }, "wait-update").start();
        } catch (Exception e) {
            Toast.makeText(this, "下载失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void installApk(Uri uri) {
        if (uri == null) {
            Toast.makeText(this, "没有安装包", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, "请先允许安装未知应用，再重新点击安装", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "无法启动安装器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // --------------------------------------------------------------- 快捷方式 / 分享 / 外观

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        try {
            String action = intent.getAction();
            if (Intent.ACTION_SEND.equals(action)) {
                String text = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (text != null && chatInput != null) {
                    showTab(2);
                    chatInput.setText(text);
                    chatInput.setSelection(chatInput.getText().length());
                }
            } else if ("com.doubao2api.agent.ACTION_NEW_CHAT".equals(action)) {
                if (store != null) {
                    store.newSession();
                    renderCurrentSession();
                }
                showTab(2);
            } else if ("com.doubao2api.agent.ACTION_DRAW".equals(action)) {
                showTab(2);
                showImageGenDialog();
            } else if ("com.doubao2api.agent.ACTION_ASSISTANT".equals(action)) {
                showTab(2);
            } else if (intent.hasExtra("session_id")) {
                String sid = intent.getStringExtra("session_id");
                if (sid != null && store != null) {
                    ChatStore.Session s = store.byId(sid);
                    if (s != null) {
                        store.switchTo(sid);
                        renderCurrentSession();
                    }
                    showTab(2);
                }
            }
        } catch (Exception ignored) {
        }
        try {
            intent.removeExtra("session_id");
            intent.setAction(null);
        } catch (Exception ignored) {
        }
    }

    private String themeLabel() {
        String m = prefs.getString("theme_mode", "system");
        if ("light".equals(m)) return "浅色";
        if ("dark".equals(m)) return "深色";
        return "跟随系统";
    }

    private String fontLabel() {
        float f = prefs.getFloat("font_scale", 1f);
        if (f >= 1.2f) return "特大";
        if (f >= 1.08f) return "大";
        return "标准";
    }

    private void showThemeDialog() {
        final String[] modes = {"system", "light", "dark"};
        final String[] labels = {"跟随系统", "浅色", "深色"};
        int checked = 0;
        String cur = prefs.getString("theme_mode", "system");
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("主题")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    prefs.edit().putString("theme_mode", modes[which]).apply();
                    d.dismiss();
                    recreate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFontDialog() {
        final float[] scales = {1.0f, 1.12f, 1.25f};
        final String[] labels = {"标准", "大", "特大"};
        int checked = 0;
        float cur = prefs.getFloat("font_scale", 1f);
        for (int i = 0; i < scales.length; i++) {
            if (Math.abs(scales[i] - cur) < 0.05f) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("字号")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    prefs.edit().putFloat("font_scale", scales[which]).apply();
                    d.dismiss();
                    recreate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveRequestSettings() {
        try {
            int t = Integer.parseInt(etTimeout.getText().toString().trim());
            if (t < 0) t = 0;
            int r = Integer.parseInt(etRetries.getText().toString().trim());
            if (r < 0) r = 0;
            if (r > 3) r = 3;
            prefs.edit().putInt("chat_timeout_sec", t).putInt("chat_retries", r).apply();
            Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "请输入数字", Toast.LENGTH_SHORT).show();
        }
    }

    private EditText makeSmallInput(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        if (value != null) e.setText(value);
        e.setTextSize(13);
        e.setTextColor(P.ink);
        e.setHintTextColor(P.ink3);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setBackground(Ui.round(P.surface2, 12, this));
        e.setPadding(d(10), d(8), d(10), d(8));
        return e;
    }

    // --------------------------------------------------------------- 提示词库 / 角色卡

    private JSONArray loadPromptPresets() {
        try {
            String s = prefs.getString("prompt_presets", "");
            if (!s.isEmpty()) return new JSONArray(s);
        } catch (Exception ignored) {
        }
        return new JSONArray();
    }

    private void savePromptPresets(JSONArray arr) {
        prefs.edit().putString("prompt_presets", arr.toString()).apply();
    }

    private void promptSavePreset() {
        final String current = etSystemPrompt == null ? "" : etSystemPrompt.getText().toString().trim();
        if (current.isEmpty()) {
            Toast.makeText(this, "先写系统提示词再保存", Toast.LENGTH_SHORT).show();
            return;
        }
        final EditText name = new EditText(this);
        name.setHint("预设名称");
        new AlertDialog.Builder(this)
                .setTitle("保存为预设")
                .setView(name)
                .setPositiveButton("保存", (d, w) -> {
                    String nm = name.getText().toString().trim();
                    if (nm.isEmpty()) nm = "未命名预设";
                    JSONArray arr = loadPromptPresets();
                    try {
                        JSONObject o = new JSONObject();
                        o.put("name", nm);
                        o.put("prompt", current);
                        arr.put(o);
                    } catch (Exception ignored) {
                    }
                    savePromptPresets(arr);
                    Toast.makeText(this, "已保存预设", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void applySystemPrompt(String prompt) {
        String p = prompt == null ? "" : prompt;
        prefs.edit().putString("system_prompt", p).apply();
        if (etSystemPrompt != null) etSystemPrompt.setText(p);
    }

    private void showPromptLibrary() {
        final JSONArray arr = loadPromptPresets();
        if (arr.length() == 0) {
            Toast.makeText(this, "还没有预设，先写提示词点「保存为预设」", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] names = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            names[i] = o == null ? "?" : o.optString("name", "?");
        }
        new AlertDialog.Builder(this)
                .setTitle("选择提示词预设")
                .setItems(names, (d, which) -> {
                    JSONObject o = arr.optJSONObject(which);
                    if (o != null) applySystemPrompt(o.optString("prompt", ""));
                    Toast.makeText(this, "已应用预设", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("删除预设", (d, w) -> deletePromptPresetDialog())
                .setNegativeButton("关闭", null)
                .show();
    }

    private void deletePromptPresetDialog() {
        final JSONArray arr = loadPromptPresets();
        if (arr.length() == 0) return;
        final String[] names = new String[arr.length()];
        final boolean[] checked = new boolean[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            names[i] = o == null ? "?" : o.optString("name", "?");
        }
        new AlertDialog.Builder(this)
                .setTitle("选择要删除的预设")
                .setMultiChoiceItems(names, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("删除", (d, w) -> {
                    JSONArray keep = new JSONArray();
                    for (int i = 0; i < arr.length(); i++) {
                        if (!checked[i]) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o != null) keep.put(o);
                        }
                    }
                    savePromptPresets(keep);
                    Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickRoleCard() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "image/png"});
            startActivityForResult(i, REQ_ROLE_CARD);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void importCharacterCard(Uri uri) {
        try {
            byte[] data = readBytes(uri, 16 << 20);
            if (data == null) {
                Toast.makeText(this, "读取失败", Toast.LENGTH_SHORT).show();
                return;
            }
            String mime = getContentResolver().getType(uri);
            JSONObject card = null;
            if (mime != null && mime.contains("png")) {
                card = cardFromPng(data);
            } else {
                if (data.length >= 8 && (data[0] & 0xff) == 0x89 && data[1] == 'P') {
                    card = cardFromPng(data);
                }
                if (card == null) {
                    card = new JSONObject(new String(data, StandardCharsets.UTF_8));
                }
            }
            if (card == null) {
                Toast.makeText(this, "没有找到角色卡数据", Toast.LENGTH_SHORT).show();
                return;
            }
            JSONObject root = card;
            JSONObject d = card.optJSONObject("data");
            if (d != null) root = d;
            String name = root.optString("name", "角色卡");
            StringBuilder sb = new StringBuilder();
            sb.append("你正在扮演").append(name).append("。\n");
            if (!root.optString("description", "").isEmpty()) sb.append("角色描述：").append(root.optString("description")).append("\n");
            if (!root.optString("personality", "").isEmpty()) sb.append("性格：").append(root.optString("personality")).append("\n");
            if (!root.optString("scenario", "").isEmpty()) sb.append("场景：").append(root.optString("scenario")).append("\n");
            if (!root.optString("system_prompt", "").isEmpty()) sb.append(root.optString("system_prompt")).append("\n");
            if (!root.optString("mes_example", "").isEmpty()) sb.append("对话示例：\n").append(root.optString("mes_example")).append("\n");
            if (!root.optString("first_mes", "").isEmpty()) sb.append("开场白：").append(root.optString("first_mes")).append("\n");
            String prompt = sb.toString().trim();
            JSONArray arr = loadPromptPresets();
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("prompt", prompt);
            arr.put(o);
            savePromptPresets(arr);
            applySystemPrompt(prompt);
            Toast.makeText(this, "已导入角色卡：" + name, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "导入失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static JSONObject cardFromPng(byte[] data) {
        try {
            int pos = 8;
            while (pos + 12 <= data.length) {
                long len = ((long) (data[pos] & 0xff) << 24) | ((long) (data[pos + 1] & 0xff) << 16)
                        | ((long) (data[pos + 2] & 0xff) << 8) | (data[pos + 3] & 0xff);
                if (len <= 0 || len > data.length - pos - 12) break;
                String type = new String(data, pos + 4, 4, StandardCharsets.US_ASCII);
                int dataStart = pos + 8;
                int dataEnd = dataStart + (int) len;
                if ("tEXt".equals(type) || "iTXt".equals(type)) {
                    int zero = -1;
                    for (int i = dataStart; i < dataEnd; i++) {
                        if (data[i] == 0) {
                            zero = i;
                            break;
                        }
                    }
                    if (zero > dataStart) {
                        String keyword = new String(data, dataStart, zero - dataStart, StandardCharsets.US_ASCII);
                        if ("chara".equalsIgnoreCase(keyword)) {
                            String text;
                            if ("tEXt".equals(type)) {
                                text = new String(data, zero + 1, dataEnd - zero - 1, StandardCharsets.ISO_8859_1);
                            } else {
                                int p2 = zero + 1;
                                if (p2 + 2 >= dataEnd) {
                                    pos = dataEnd + 4;
                                    continue;
                                }
                                int compFlag = data[p2] & 0xff;
                                p2 += 2;
                                int langEnd = p2;
                                while (langEnd < dataEnd && data[langEnd] != 0) langEnd++;
                                p2 = Math.min(langEnd + 1, dataEnd);
                                int transEnd = p2;
                                while (transEnd < dataEnd && data[transEnd] != 0) transEnd++;
                                p2 = Math.min(transEnd + 1, dataEnd);
                                if (compFlag == 0) {
                                    text = new String(data, p2, dataEnd - p2, StandardCharsets.UTF_8);
                                } else {
                                    text = new String(data, p2, dataEnd - p2, StandardCharsets.ISO_8859_1);
                                }
                            }
                            try {
                                byte[] decoded = Base64.decode(text.trim(), Base64.DEFAULT);
                                return new JSONObject(new String(decoded, StandardCharsets.UTF_8));
                            } catch (Exception e) {
                                try {
                                    return new JSONObject(text);
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                }
                pos = dataEnd + 4;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // --------------------------------------------------------------- 诊断

    private void exportDiagnostics() {
        StringBuilder b = new StringBuilder();
        try {
            b.append("豆包 Agent 诊断日志\n");
            b.append("时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date())).append("\n");
            b.append("版本: ").append(currentVersionName()).append(" (").append(getPackageName()).append(")\n");
            b.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                    .append(" Android ").append(Build.VERSION.RELEASE).append(" SDK ").append(Build.VERSION.SDK_INT).append("\n");
            b.append("网关运行: ").append(gatewayRunning).append("\n");
            String key = GatewayManager.apiKey(this);
            if (key.length() > 10) {
                b.append("API Key: ").append(key, 0, 6).append("…").append(key.substring(key.length() - 4)).append("\n");
            }
            b.append("会话数: ").append(store.all().size()).append("\n");
            int accCount = 0;
            try {
                File cfg = GatewayManager.configFile(this);
                if (cfg.exists()) {
                    JSONArray accs = new JSONObject(GatewayManager.readAll(cfg)).optJSONArray("accounts");
                    if (accs != null) accCount = accs.length();
                }
            } catch (Exception ignored) {
            }
            b.append("账号数: ").append(accCount).append("\n");
            b.append("系统提示词长度: ").append(prefs.getString("system_prompt", "").length()).append("\n");
            b.append("自动路由: ").append(prefs.getBoolean("auto_route", false)).append("\n\n");
            b.append("=== 最近网关日志 ===\n");
            File log = GatewayManager.logFile(this);
            if (log.exists()) {
                String all = GatewayManager.readAll(log);
                b.append(all.length() > 6000 ? all.substring(all.length() - 6000) : all);
            } else {
                b.append("(无日志)\n");
            }
        } catch (Exception e) {
            b.append("\n生成诊断失败: ").append(e);
        }
        pendingExportText = b.toString();
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TITLE, "doubao-agent-diagnostics-"
                    + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".txt");
            startActivityForResult(i, REQ_EXPORT_TEXT);
        } catch (Exception e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }
}
