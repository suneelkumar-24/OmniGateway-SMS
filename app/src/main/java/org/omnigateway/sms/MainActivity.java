package org.omnigateway.sms;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import okhttp3.Response;

public class MainActivity extends AppCompatActivity implements SmsGatewayService.StatusListener {

    private static final int PERMISSION_REQ_CODE = 101;

    public static final String DEFAULT_SERVER_URL = "";
    public static final int DEFAULT_DELAY = 5;

    private static final String[] AUTH_TYPES = {
            PortalHttp.AUTH_GATEWAY, PortalHttp.AUTH_BEARER, PortalHttp.AUTH_API_KEY};
    private static final String[] AUTH_LABELS = {
            "X-Gateway-Token header", "Bearer token (Authorization)", "X-API-Key header"};

    private static final int[] NAV_IDS = {
            R.id.nav_home, R.id.nav_connect, R.id.nav_bulk, R.id.nav_history, R.id.nav_settings};
    private static final int[] PAGE_IDS = {
            R.id.pageHome, R.id.pageConnect, R.id.pageBulk, R.id.pageHistory, R.id.pageSettings};

    // Home
    private TextView tvStatus, tvStatusDetail, tvSim1, tvSim2, tvSentCount, tvFailedCount, tvLastPhone;
    private MaterialButton btnToggleService;

    // Connect
    private EditText etServerUrl, etToken, etDeviceName;
    private MaterialAutoCompleteTextView ddAuth;
    private CompoundButton swTokenInUrl;
    private MaterialButton btnTestConnection;
    private TextView tvConnectionStatus;

    // Excel
    private TextView tvFileInfo, tvNumberPreview, tvCampaignStatus, tvMessagePreview;
    private EditText etCampaignMessage;
    private LinearProgressIndicator campaignProgress;

    // Settings
    private EditText etWindow1Mins, etWindow1Limit, etWindow2Hours, etWindow2Limit, etWindow3Hours, etWindow3Limit;
    private EditText etDelaySeconds, etCooldown;
    private CompoundButton cbJitter;
    private RadioButton rbRoundRobin, rbSim1, rbSim2, rbSimDefault;
    private MaterialAutoCompleteTextView ddCountry;
    private TextView tvCountryExample;
    private String selectedCountry = "";

    // History
    private Chip btnFilterAll, btnFilterSent, btnFilterFailed;
    private TextView tvEmptyLogs;
    private LinearLayout layoutLogItems;

    private BottomNavigationView bottomNav;
    private SharedPreferences prefs;
    private String currentFilter = "all";

    private final ActivityResultLauncher<ScanOptions> qrScanLauncher = registerForActivityResult(
            new ScanContract(),
            result -> {
                if (result.getContents() != null) handleQrScanResult(result.getContents());
            }
    );

    private final ActivityResultLauncher<String> filePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(),
            uri -> {
                if (uri != null) loadCampaignFile(uri);
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences("SmsGatewayPrefs", MODE_PRIVATE);
        SmsGatewayService.getDeviceId(this);
        CountryLimits.applyOnce(this);

        initViews();
        setupDropdowns();
        setupListeners();
        populateFieldsFromPrefs();

        // Respect the user's own Stop: opening the app does not restart the gateway
        if (!prefs.getBoolean("user_stopped", false)) checkAndStart();
    }

    @Override
    protected void onPostCreate(Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        showPage(bottomNav.getSelectedItemId());
    }

    private void initViews() {
        bottomNav = findViewById(R.id.bottomNav);

        tvStatus = findViewById(R.id.tvStatus);
        tvStatusDetail = findViewById(R.id.tvStatusDetail);
        tvSim1 = findViewById(R.id.tvSim1);
        tvSim2 = findViewById(R.id.tvSim2);
        tvSentCount = findViewById(R.id.tvSentCount);
        tvFailedCount = findViewById(R.id.tvFailedCount);
        tvLastPhone = findViewById(R.id.tvLastPhone);
        btnToggleService = findViewById(R.id.btnToggleService);

        etServerUrl = findViewById(R.id.etServerUrl);
        etToken = findViewById(R.id.etToken);
        etDeviceName = findViewById(R.id.etDeviceName);
        ddAuth = findViewById(R.id.ddAuth);
        swTokenInUrl = findViewById(R.id.swTokenInUrl);
        btnTestConnection = findViewById(R.id.btnTestConnection);
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus);

        tvFileInfo = findViewById(R.id.tvFileInfo);
        tvNumberPreview = findViewById(R.id.tvNumberPreview);
        tvCampaignStatus = findViewById(R.id.tvCampaignStatus);
        tvMessagePreview = findViewById(R.id.tvMessagePreview);
        etCampaignMessage = findViewById(R.id.etCampaignMessage);
        campaignProgress = findViewById(R.id.campaignProgress);

        etWindow1Mins = findViewById(R.id.etWindow1Mins);
        etWindow1Limit = findViewById(R.id.etWindow1Limit);
        etWindow2Hours = findViewById(R.id.etWindow2Hours);
        etWindow2Limit = findViewById(R.id.etWindow2Limit);
        etWindow3Hours = findViewById(R.id.etWindow3Hours);
        etWindow3Limit = findViewById(R.id.etWindow3Limit);
        etDelaySeconds = findViewById(R.id.etDelaySeconds);
        etCooldown = findViewById(R.id.etCooldown);
        cbJitter = findViewById(R.id.cbJitter);
        rbRoundRobin = findViewById(R.id.rbRoundRobin);
        rbSim1 = findViewById(R.id.rbSim1);
        rbSim2 = findViewById(R.id.rbSim2);
        rbSimDefault = findViewById(R.id.rbSimDefault);
        ddCountry = findViewById(R.id.ddCountry);
        tvCountryExample = findViewById(R.id.tvCountryExample);

        btnFilterAll = findViewById(R.id.btnFilterAll);
        btnFilterSent = findViewById(R.id.btnFilterSent);
        btnFilterFailed = findViewById(R.id.btnFilterFailed);
        tvEmptyLogs = findViewById(R.id.tvEmptyLogs);
        layoutLogItems = findViewById(R.id.layoutLogItems);

        try {
            ((TextView) findViewById(R.id.tvVersion)).setText("OmniGateway SMS "
                    + getPackageManager().getPackageInfo(getPackageName(), 0).versionName + ". Free and open source.");
        } catch (PackageManager.NameNotFoundException ignored) {}
    }

    private void showPage(int navId) {
        for (int i = 0; i < NAV_IDS.length; i++) {
            findViewById(PAGE_IDS[i]).setVisibility(NAV_IDS[i] == navId ? View.VISIBLE : View.GONE);
        }
    }

    private void setupDropdowns() {
        ddAuth.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, AUTH_LABELS));

        String[] codes = Locale.getISOCountries();
        Collator collator = Collator.getInstance();
        Arrays.sort(codes, (a, b) -> collator.compare(countryName(a), countryName(b)));
        List<String> labels = new ArrayList<>();
        labels.add("Automatic, from your SIM");
        for (String code : codes) labels.add(countryName(code) + " (" + code + ")");
        ddCountry.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
        ddCountry.setOnItemClickListener((parent, view, position, id) -> {
            selectedCountry = position == 0 ? "" : codes[position - 1];
            fillLimitsForCountry();
        });
    }

    private static String countryName(String iso) {
        return new Locale("", iso).getDisplayCountry();
    }

    /** The chosen country, or the one found from the SIM when set to automatic. */
    private String effectiveCountry() {
        if (!selectedCountry.isEmpty()) return selectedCountry;
        String saved = prefs.getString(PhoneFormat.PREF_COUNTRY, "");
        if (saved.isEmpty()) return PhoneFormat.country(this);
        return PhoneFormat.detected(this);
    }

    private void fillLimitsForCountry() {
        String iso = effectiveCountry();
        CountryLimits limits = CountryLimits.forCountry(this, iso);
        etWindow1Mins.setText("15");
        etWindow1Limit.setText(String.valueOf(limits.per15Minutes));
        etWindow2Hours.setText("1");
        etWindow2Limit.setText(String.valueOf(limits.perHour));
        etWindow3Hours.setText("24");
        etWindow3Limit.setText(String.valueOf(limits.perDay));
        showCountryNote();
        toast(limits.specific
                ? "Starting limits for " + countryName(iso) + " filled in. Tap Save."
                : "Careful limits filled in. Check the rules for " + countryName(iso) + ", then tap Save.");
    }

    private void showCountryNote() {
        String iso = effectiveCountry();
        tvCountryExample.setText("Local numbers are sent as " + countryName(iso)
                + " numbers. Numbers starting with + go to any country.");
        ((TextView) findViewById(R.id.tvLimitsTitle)).setText("SMS limits for " + countryName(iso));
    }

    private void populateFieldsFromPrefs() {
        etDeviceName.setText(prefs.getString("device_name", SmsGatewayService.getDeviceName(this)));
        etServerUrl.setText(prefs.getString("server_url", ""));
        etToken.setText(prefs.getString("token", ""));
        int auth = Arrays.asList(AUTH_TYPES).indexOf(prefs.getString(PortalHttp.PREF_AUTH, PortalHttp.AUTH_GATEWAY));
        ddAuth.setText(AUTH_LABELS[Math.max(0, auth)], false);
        swTokenInUrl.setChecked(prefs.getBoolean(PortalHttp.PREF_TOKEN_IN_URL, false));

        etWindow1Mins.setText(String.valueOf(prefs.getInt("window1_mins", RateLimitManager.DEFAULT_W1_MINS)));
        etWindow1Limit.setText(String.valueOf(prefs.getInt("window1_limit", RateLimitManager.DEFAULT_W1_LIMIT)));
        etWindow2Hours.setText(String.valueOf(prefs.getInt("window2_hours", RateLimitManager.DEFAULT_W2_HOURS)));
        etWindow2Limit.setText(String.valueOf(prefs.getInt("window2_limit", RateLimitManager.DEFAULT_W2_LIMIT)));
        etWindow3Hours.setText(String.valueOf(prefs.getInt("window3_hours", RateLimitManager.DEFAULT_W3_HOURS)));
        etWindow3Limit.setText(String.valueOf(prefs.getInt("window3_limit", RateLimitManager.DEFAULT_W3_LIMIT)));
        etDelaySeconds.setText(String.valueOf(prefs.getInt("delay_seconds", DEFAULT_DELAY)));
        etCooldown.setText(String.valueOf(prefs.getInt("cooldown_minutes", RateLimitManager.DEFAULT_COOLDOWN_MINUTES)));
        cbJitter.setChecked(prefs.getBoolean("enable_jitter", RateLimitManager.DEFAULT_JITTER));

        selectedCountry = prefs.getString(PhoneFormat.PREF_COUNTRY, "");
        ddCountry.setText(selectedCountry.isEmpty() ? "Automatic, from your SIM"
                : countryName(selectedCountry) + " (" + selectedCountry + ")", false);
        showCountryNote();

        syncSimModeRadios(prefs.getString("sim_selection_mode", DualSimManager.MODE_ROUND_ROBIN));
        showSavedConnection();
        refreshStatusInfo();
    }

    private boolean hasServer() {
        return PortalUrlHelper.isValidHttpUrl(prefs.getString("server_url", ""));
    }

    private void showSavedConnection() {
        showManualSetup(false);
        if (hasServer()) {
            showConnection("This phone checks " + Uri.parse(prefs.getString("server_url", "")).getHost() + " for SMS.",
                    R.color.tint, R.color.ink);
        } else {
            showConnection("Not connected yet.", R.color.tint, R.color.ink);
        }
    }

    private void showConnection(String text, int background, int color) {
        tvConnectionStatus.setText(text);
        tvConnectionStatus.setBackgroundColor(ContextCompat.getColor(this, background));
        tvConnectionStatus.setTextColor(ContextCompat.getColor(this, color));
    }

    private void showConnectionError(String text) {
        showConnection(text, R.color.bad_bg, R.color.bad_text);
    }

    private void refreshStatusInfo() {
        List<DualSimManager.SimCardInfo> sims = DualSimManager.getActiveSimCards(this);
        tvSim1.setText(sims.isEmpty() ? "SIM not read yet" : "SIM 1  " + sims.get(0).carrierName);
        tvSim2.setVisibility(sims.size() > 1 ? View.VISIBLE : View.GONE);
        if (sims.size() > 1) tvSim2.setText("SIM 2  " + sims.get(1).carrierName);
        rbSim1.setText(simLabel(sims, 0));
        rbSim2.setText(simLabel(sims, 1));

        tvSentCount.setText(String.valueOf(SmsGatewayService.sentTodayCount));
        tvFailedCount.setText(String.valueOf(SmsGatewayService.failedTodayCount));
        tvLastPhone.setText(SmsGatewayService.lastSentRecipient);

        RateLimitManager.TelemetrySnapshot t = RateLimitManager.getDynamicTelemetry(this);
        showMeter(R.id.tvMeter1, R.id.meter1, t.w1Mins + " minutes", t.countW1, t.w1Limit);
        showMeter(R.id.tvMeter2, R.id.meter2, t.w2Hours + (t.w2Hours == 1 ? " hour" : " hours"), t.countW2, t.w2Limit);
        showMeter(R.id.tvMeter3, R.id.meter3, t.w3Hours + (t.w3Hours == 1 ? " hour" : " hours"), t.countW3, t.w3Limit);

        findViewById(R.id.cardSetup).setVisibility(hasServer() ? View.GONE : View.VISIBLE);
        findViewById(R.id.cardBattery).setVisibility(isBatteryUnrestricted() ? View.GONE : View.VISIBLE);
        renderServiceState();
    }

    private static String simLabel(List<DualSimManager.SimCardInfo> sims, int index) {
        String name = "SIM " + (index + 1);
        if (index < sims.size()) return name + " (" + sims.get(index).carrierName + ")";
        return sims.isEmpty() ? name : name + " (not found)";
    }

    private void showMeter(int textId, int barId, String period, int used, int limit) {
        ((TextView) findViewById(textId)).setText(period + ": " + used + " of " + limit);
        LinearProgressIndicator bar = findViewById(barId);
        bar.setMax(Math.max(1, limit));
        bar.setProgress(Math.min(used, limit));
    }

    private void renderServiceState() {
        boolean on = SmsGatewayService.isServiceActive;
        tvStatus.setText(on ? "Running" : "Stopped");
        if (!on) tvStatusDetail.setText("No SMS will be sent from your server.");
        else if (tvStatusDetail.length() == 0) tvStatusDetail.setText("Starting...");
        btnToggleService.setText(on ? "Stop gateway" : "Start gateway");
    }

    private boolean isBatteryUnrestricted() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void setupListeners() {
        bottomNav.setOnItemSelectedListener(item -> {
            showPage(item.getItemId());
            return true;
        });

        btnToggleService.setOnClickListener(v -> toggleGatewayService());
        click(R.id.btnBatteryOpt, this::requestUnrestrictedBattery);
        click(R.id.btnGoConnect, () -> {
            bottomNav.setSelectedItemId(R.id.nav_connect);
            scanQr();
        });
        click(R.id.btnGoBulk, () -> bottomNav.setSelectedItemId(R.id.nav_bulk));

        click(R.id.btnScanQr, this::scanQr);
        click(R.id.btnManual, () -> showManualSetup(findViewById(R.id.manualSetup).getVisibility() != View.VISIBLE));
        click(R.id.btnGenerateToken, this::generateSecureToken);
        click(R.id.btnSaveConfig, this::saveConfiguration);
        btnTestConnection.setOnClickListener(v -> testPortalConnection());
        click(R.id.btnDownloadDocs, this::downloadPortalDocs);
        click(R.id.btnApiGuide, this::showApiDocsDialog);
        click(R.id.btnTestSms, this::showQuickTestDialog);

        click(R.id.btnSaveLimits, this::saveCustomLimits);

        click(R.id.btnPickFile, () -> filePickerLauncher.launch("*/*"));
        click(R.id.btnSampleFile, this::saveSampleFile);
        click(R.id.btnStartCampaign, this::startBulkCampaign);
        click(R.id.btnStopCampaign, OfflineCampaignManager::stopCampaign);
        etCampaignMessage.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { showMessagePreview(); }
        });

        OfflineCampaignManager.setCallback(new OfflineCampaignManager.CampaignCallback() {
            @Override
            public void onProgress(int sent, int failed, int total, String currentPhone) {
                runOnUiThread(() -> {
                    campaignProgress.setVisibility(View.VISIBLE);
                    campaignProgress.setMax(Math.max(1, total));
                    campaignProgress.setProgress(sent + failed);
                    refreshStatusInfo();
                    refreshLogsUi();
                });
            }

            @Override
            public void onCampaignStatus(String statusText) {
                runOnUiThread(() -> tvCampaignStatus.setText(statusText));
            }

            @Override
            public void onCampaignCompleted(int sent, int failed, int total) {
                runOnUiThread(() -> {
                    campaignProgress.setVisibility(View.GONE);
                    refreshStatusInfo();
                    refreshLogsUi();
                });
            }
        });

        btnFilterAll.setOnClickListener(v -> setFilter("all"));
        btnFilterSent.setOnClickListener(v -> setFilter("sent"));
        btnFilterFailed.setOnClickListener(v -> setFilter("failed"));
        click(R.id.btnClearLogs, () -> new MaterialAlertDialogBuilder(this)
                .setTitle("Clear history?")
                .setMessage("This removes the SMS list from this phone. It cannot be undone.")
                .setPositiveButton("Clear", (d, w) -> {
                    LocalLogManager.clearLogs(this);
                    refreshLogsUi();
                })
                .setNegativeButton("Keep", null)
                .show());
    }

    private void scanQr() {
        qrScanLauncher.launch(new ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Point the camera at the QR code from your server")
                .setBeepEnabled(false));
    }

    private void showManualSetup(boolean show) {
        findViewById(R.id.manualSetup).setVisibility(show ? View.VISIBLE : View.GONE);
        ((MaterialButton) findViewById(R.id.btnManual)).setText(show ? "Hide details" : hasServer() ? "Change details" : "Enter details myself");
    }

    private void click(int id, Runnable action) {
        findViewById(id).setOnClickListener(v -> action.run());
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            ClipData clip = ClipData.newPlainText(label, text);
            cm.setPrimaryClip(clip);
            Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show();
        }
    }

    private void syncSimModeRadios(String simMode) {
        if (DualSimManager.MODE_SIM1.equals(simMode)) rbSim1.setChecked(true);
        else if (DualSimManager.MODE_SIM2.equals(simMode)) rbSim2.setChecked(true);
        else if (DualSimManager.MODE_DEFAULT.equals(simMode)) rbSimDefault.setChecked(true);
        else rbRoundRobin.setChecked(true);
    }

    private interface SimPickCallback {
        void onSimPicked(String simMode);
    }

    private void showSimPickerDialog(String title, String confirm, SimPickCallback callback) {
        List<DualSimManager.SimCardInfo> sims = DualSimManager.getActiveSimCards(this);
        String[] modes = {DualSimManager.MODE_SIM1, DualSimManager.MODE_SIM2, DualSimManager.MODE_ROUND_ROBIN};
        String[] labels = {simLabel(sims, 0), simLabel(sims, 1), "Both SIMs, shared equally"};
        int current = Arrays.asList(modes).indexOf(prefs.getString("sim_selection_mode", DualSimManager.MODE_ROUND_ROBIN));
        int[] selected = {current < 0 ? 2 : current};

        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setSingleChoiceItems(labels, selected[0], (dialog, which) -> selected[0] = which)
                .setPositiveButton(confirm, (dialog, which) -> {
                    String chosen = modes[selected[0]];
                    prefs.edit().putString("sim_selection_mode", chosen).apply();
                    syncSimModeRadios(chosen);
                    callback.onSimPicked(chosen);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void generateSecureToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        StringBuilder token = new StringBuilder("ogw_");
        for (byte b : bytes) token.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        etToken.setText(token);
        copyToClipboard("Secret token", token.toString());
        showConnection("New token copied. Put the same token on your server, then tap Save and connect.",
                R.color.tint, R.color.ink);
    }

    private String selectedAuth() {
        int index = Arrays.asList(AUTH_LABELS).indexOf(ddAuth.getText().toString());
        return AUTH_TYPES[Math.max(0, index)];
    }

    private void downloadPortalDocs() {
        String name = text(etDeviceName);
        String html = PortalDocsGenerator.generateHtml(text(etServerUrl), selectedAuth(),
                name.isEmpty() ? SmsGatewayService.getDeviceName(this) : name);
        saveToDownloads("OmniGateway_Server_Guide.html", "text/html", html);
    }

    private void saveSampleFile() {
        // Numbers from ranges reserved for examples, so they never reach a real person
        saveToDownloads("omnigateway-sample.csv", "text/csv",
                "phone,name,order\n+447700900123,Sara,A-101\n+12025550123,Ali,A-102\n");
    }

    private void saveToDownloads(String fileName, String mimeType, String content) {
        byte[] data = content.getBytes(StandardCharsets.UTF_8);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new IllegalStateException("no access to Downloads");
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new IllegalStateException("no access to Downloads");
                    os.write(data);
                }
                toast("Saved in Downloads: " + fileName);
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if ((!dir.exists() && !dir.mkdirs()) || !dir.canWrite()) {
                    dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                }
                if (dir == null) throw new IllegalStateException("storage is not ready");
                File file = new File(dir, fileName);
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(data);
                }
                toast("Saved: " + file.getAbsolutePath());
            }
        } catch (Exception e) {
            toast("Could not save the file: " + e.getMessage());
        }
    }

    private static String text(EditText field) {
        return field.getText().toString().trim();
    }

    private void saveConfiguration() {
        String url = text(etServerUrl);
        String token = text(etToken);
        String name = text(etDeviceName).isEmpty() ? Build.MANUFACTURER + " " + Build.MODEL : text(etDeviceName);

        if (url.isEmpty()) {
            prefs.edit().putString("server_url", "").putString("token", token).putString("device_name", name).apply();
            populateFieldsFromPrefs();
            toast("Server removed. You can still send from Excel.");
            return;
        }
        if (!checkConnectionFields(url, token)) return;

        showSimPickerDialog("Which SIM should send the SMS?", "Connect", mode -> {
            prefs.edit()
                    .putString("device_name", name)
                    .putString("server_url", url)
                    .putString("token", token)
                    .putString(PortalHttp.PREF_AUTH, selectedAuth())
                    .putBoolean(PortalHttp.PREF_TOKEN_IN_URL, swTokenInUrl.isChecked())
                    .apply();
            populateFieldsFromPrefs();
            startGatewayService();
            testPortalConnection();
        });
    }

    private boolean checkConnectionFields(String url, String token) {
        if (!PortalUrlHelper.isValidHttpUrl(url)) {
            showManualSetup(true);
            showConnectionError("Enter the full server URL, starting with https:// or http://");
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            if (token.charAt(i) <= ' ' || token.charAt(i) > '~') {
                showConnectionError("The token can only have English letters, numbers and symbols, with no spaces.");
                return false;
            }
        }
        return true;
    }

    private void testPortalConnection() {
        String url = text(etServerUrl);
        String token = text(etToken);
        String auth = selectedAuth();
        boolean tokenInUrl = swTokenInUrl.isChecked();
        if (!checkConnectionFields(url, token)) return;

        showConnection("Testing...", R.color.tint, R.color.ink);
        btnTestConnection.setEnabled(false);
        new Thread(() -> {
            String problem;
            try {
                String query = "test=1&device_id=" + URLEncoder.encode(SmsGatewayService.getDeviceId(this), "UTF-8")
                        + (tokenInUrl ? "&token=" + URLEncoder.encode(token, "UTF-8") : "");
                try (Response res = PortalHttp.CLIENT.newCall(
                        PortalHttp.request(PortalUrlHelper.appendQueryParam(url, query), token, auth).get().build()).execute()) {
                    problem = describeTestResult(res.code(), res.header("Location"),
                            res.body() != null ? res.body().string() : "");
                }
            } catch (Exception e) {
                problem = "Could not reach the server. Check the URL and the internet. (" + e.getMessage() + ")";
            }
            String result = problem;
            runOnUiThread(() -> {
                btnTestConnection.setEnabled(true);
                if (result == null) {
                    showConnection(token.isEmpty() ? "Connected, but without a token anyone can use your server. Add one."
                                    : "Connected. Your server is ready.",
                            token.isEmpty() ? R.color.warn_bg : R.color.ok_bg,
                            token.isEmpty() ? R.color.warn_text : R.color.ok_text);
                } else {
                    showConnectionError(result);
                }
            });
        }).start();
    }

    /** Null when the server answered correctly, otherwise what is wrong and how to fix it. */
    static String describeTestResult(int code, String location, String body) {
        if (code == 401 || code == 403) return "The server refused the token (HTTP " + code + "). Check the token and login method.";
        if (code >= 300 && code < 400) return "The server moved this address. Use the final URL" + (location != null ? ": " + location : ".");
        if (code == 404) return "Nothing found at this URL (HTTP 404). Check the full address.";
        if (code < 200 || code >= 300) return "The server returned an error (HTTP " + code + ").";
        try {
            JsonParser.parseString(body).getAsJsonObject();
            return null;
        } catch (Exception e) {
            return "The server answered, but not with JSON. Check that this is the SMS gateway URL.";
        }
    }

    private void showApiDocsDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("How it works")
                .setMessage("1. This phone asks your URL for the next SMS (GET).\n\n"
                        + "2. Your server answers:\n"
                        + "{\"has_job\": true, \"job\": {\"id\": 101, \"recipient\": \"+447700900123\", \"message\": \"Hello\"}}\n\n"
                        + "or, when there is nothing to send:\n{\"has_job\": false}\n\n"
                        + "3. After sending, the phone reports back to the same URL (POST):\n"
                        + "{\"job_id\": 101, \"status\": \"sent\"}\n\n"
                        + "The token is sent with every request. Your server must check it.")
                .setPositiveButton("Close", null)
                .setNeutralButton("Save full guide", (d, w) -> downloadPortalDocs())
                .show();
    }

    private void showQuickTestDialog() {
        if (!hasSmsPermissions()) {
            checkAndStart();
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_test_sms, null);
        EditText etPhone = view.findViewById(R.id.etTestPhone);
        EditText etMsg = view.findViewById(R.id.etTestMessage);
        RadioButton rbS1 = view.findViewById(R.id.rbTestSim1);
        RadioButton rbS2 = view.findViewById(R.id.rbTestSim2);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Send a test SMS")
                .setView(view)
                .setPositiveButton("Send", (d, w) -> {
                    String phone = text(etPhone);
                    String msg = text(etMsg);
                    if (phone.isEmpty() || msg.isEmpty()) {
                        toast("Enter a phone number and a message.");
                        return;
                    }
                    sendTestSms(phone, msg, rbS1.isChecked() ? Integer.valueOf(1) : rbS2.isChecked() ? Integer.valueOf(2) : null);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void sendTestSms(String phone, String msg, Integer sim) {
        RateLimitManager.LimitResult check = RateLimitManager.canSendNow(this);
        if (!check.allowed) {
            toast(check.reason);
            return;
        }
        toast("Sending...");
        Context app = getApplicationContext();
        new Thread(() -> {
            int jobId = JobIds.newOfflineId();
            StringBuilder err = new StringBuilder();
            boolean sent = SmsGatewayService.sendDirectSms(app, jobId, phone, msg, sim, err) == 0;
            String now = new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(new Date());
            LocalLogManager.addLog(app, new SmsLogItem(jobId, phone, msg, sent, sent ? null : err.toString(), now));
            if (sent) RateLimitManager.recordSent(app);
            runOnUiThread(() -> {
                if (sent) {
                    SmsGatewayService.sentTodayCount++;
                    SmsGatewayService.lastSentRecipient = phone;
                } else {
                    SmsGatewayService.failedTodayCount++;
                }
                toast(sent ? "Test SMS sent." : "Not sent: " + err);
                refreshStatusInfo();
                refreshLogsUi();
            });
        }).start();
    }

    /** A QR code can point the phone at any server, so always show where before saving. */
    void handleQrScanResult(String raw) {
        JsonObject config;
        try {
            if (raw.trim().startsWith("{")) {
                config = JsonParser.parseString(raw).getAsJsonObject();
                if (!config.has("server_url") && config.has("url")) config.add("server_url", config.get("url"));
            } else {
                config = new JsonObject();
                config.addProperty("server_url", raw.trim());
            }
            String url = config.get("server_url").getAsString().trim();
            if (!PortalUrlHelper.isValidHttpUrl(url)) throw new IllegalArgumentException();
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Connect to this server?")
                    .setMessage(url + "\n\nThis server will be able to send SMS from your SIM. Continue only if it is yours or you trust it.")
                    .setPositiveButton("Connect", (d, w) -> applyQrConfig(config, url))
                    .setNegativeButton("Cancel", null)
                    .show();
        } catch (Exception e) {
            toast("This QR code is not a server setup code.");
        }
    }

    private void applyQrConfig(JsonObject config, String url) {
        try {
            // Login details always come from the new QR code: an old token must never reach a new server
            String auth = config.has("auth_type") ? config.get("auth_type").getAsString() : PortalHttp.AUTH_GATEWAY;
            if (!Arrays.asList(AUTH_TYPES).contains(auth)) throw new IllegalArgumentException("auth_type");
            SharedPreferences.Editor editor = prefs.edit()
                    .putString("server_url", url)
                    .putString("token", config.has("token") ? config.get("token").getAsString().trim() : "")
                    .putString(PortalHttp.PREF_AUTH, auth)
                    .putBoolean(PortalHttp.PREF_TOKEN_IN_URL, false);
            if (config.has("device_name")) editor.putString("device_name", config.get("device_name").getAsString().trim());
            if (config.has("country")) {
                String iso = config.get("country").getAsString().trim().toUpperCase(Locale.ROOT);
                if (Arrays.asList(Locale.getISOCountries()).contains(iso)) editor.putString(PhoneFormat.PREF_COUNTRY, iso);
            }
            for (String key : new String[]{"window1_mins", "window1_limit", "window2_hours", "window2_limit",
                    "window3_hours", "window3_limit", "delay_seconds"}) {
                if (config.has(key)) editor.putInt(key, Math.max("delay_seconds".equals(key) ? 2 : 1, config.get(key).getAsInt()));
            }
            editor.apply();
        } catch (Exception e) {
            toast("This QR code has a wrong value.");
            return;
        }
        populateFieldsFromPrefs();
        startGatewayService();
        testPortalConnection();
        if (hasSmsPermissions() && !isBatteryUnrestricted()) requestUnrestrictedBattery();
    }

    void loadCampaignFile(Uri uri) {
        try {
            int count = OfflineCampaignManager.loadFromUri(this, uri);
            tvFileInfo.setText(OfflineCampaignManager.resolveDisplayName(this, uri));
            if (count == 0) {
                tvNumberPreview.setText("No phone numbers found in column A.");
            } else {
                String numbers = android.text.TextUtils.join(", ", OfflineCampaignManager.getPreviewNumbers(3));
                tvNumberPreview.setText(count + (count == 1 ? " number: " : " numbers: ") + numbers + (count > 3 ? "..." : ""));
            }
        } catch (Exception e) {
            tvFileInfo.setText("Could not read this file");
            tvNumberPreview.setText(e.getMessage());
        }
        showColumns();
        showMessagePreview();
    }

    /** One button per Excel column; tapping it puts {column} into the message. */
    private void showColumns() {
        ChipGroup group = findViewById(R.id.chipColumns);
        group.removeAllViews();
        List<String> headers = OfflineCampaignManager.getAvailableHeaders();
        findViewById(R.id.tvColumnsHint).setVisibility(headers.isEmpty() ? View.GONE : View.VISIBLE);
        for (String header : headers) {
            Chip chip = new Chip(this);
            String field = "{" + header + "}";
            chip.setText(field);
            chip.setOnClickListener(v -> {
                int at = etCampaignMessage.getSelectionStart();
                etCampaignMessage.getText().insert(at < 0 ? etCampaignMessage.length() : at, field);
            });
            group.addView(chip);
        }
    }

    private void showMessagePreview() {
        Map<String, String> row = OfflineCampaignManager.firstRow();
        String template = text(etCampaignMessage);
        if (row == null || template.isEmpty()) {
            tvMessagePreview.setVisibility(View.GONE);
            return;
        }
        Set<String> unknown = MessageTemplate.unknownFields(template, OfflineCampaignManager.getAvailableHeaders());
        boolean bad = !unknown.isEmpty();
        tvMessagePreview.setVisibility(View.VISIBLE);
        tvMessagePreview.setText(bad ? noColumnText(unknown) : "First SMS will be:\n" + MessageTemplate.fill(template, row));
        tvMessagePreview.setBackgroundColor(ContextCompat.getColor(this, bad ? R.color.bad_bg : R.color.tint));
        tvMessagePreview.setTextColor(ContextCompat.getColor(this, bad ? R.color.bad_text : R.color.ink));
    }

    private static String noColumnText(Set<String> unknown) {
        return "Your file has no column named " + android.text.TextUtils.join(", ", unknown) + ".";
    }

    private void startBulkCampaign() {
        if (!hasSmsPermissions()) {
            checkAndStart();
            return;
        }
        if (OfflineCampaignManager.isRunning()) {
            toast("Already sending. Stop it first to start again.");
            return;
        }
        int count = OfflineCampaignManager.getRecipientsCount();
        String template = text(etCampaignMessage);
        if (count == 0) {
            toast("Choose an Excel or CSV file first.");
            return;
        }
        if (template.isEmpty()) {
            toast("Write your message first.");
            return;
        }
        Set<String> unknown = MessageTemplate.unknownFields(template, OfflineCampaignManager.getAvailableHeaders());
        if (!unknown.isEmpty()) {
            toast(noColumnText(unknown));
            return;
        }
        int blank = OfflineCampaignManager.rowsWithBlank(template);
        if (blank > 0) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Some details are missing")
                    .setMessage(blank + " of " + count + " people have an empty cell that your message uses. Their SMS will have a gap there.")
                    .setPositiveButton("Continue", (d, w) -> pickSimAndStart(count, template))
                    .setNegativeButton("Go back", null)
                    .show();
        } else {
            pickSimAndStart(count, template);
        }
    }

    private void pickSimAndStart(int count, String template) {
        showSimPickerDialog("Send " + count + " SMS using", "Start sending",
                mode -> OfflineCampaignManager.startCampaign(this, template, mode));
    }

    private void saveCustomLimits() {
        EditText[] fields = {etWindow1Mins, etWindow1Limit, etWindow2Hours, etWindow2Limit,
                etWindow3Hours, etWindow3Limit, etDelaySeconds, etCooldown};
        String[] keys = {"window1_mins", "window1_limit", "window2_hours", "window2_limit",
                "window3_hours", "window3_limit", "delay_seconds", "cooldown_minutes"};
        SharedPreferences.Editor editor = prefs.edit();
        for (int i = 0; i < fields.length; i++) {
            int min = fields[i] == etDelaySeconds ? 2 : 1;
            int value;
            try {
                value = Integer.parseInt(text(fields[i]));
            } catch (NumberFormatException e) {
                value = 0;
            }
            if (value < min) {
                fields[i].setError("Enter " + min + " or more");
                fields[i].requestFocus();
                return;
            }
            editor.putInt(keys[i], value);
        }
        String simMode = rbSim1.isChecked() ? DualSimManager.MODE_SIM1
                : rbSim2.isChecked() ? DualSimManager.MODE_SIM2
                : rbSimDefault.isChecked() ? DualSimManager.MODE_DEFAULT
                : DualSimManager.MODE_ROUND_ROBIN;
        editor.putBoolean("enable_jitter", cbJitter.isChecked())
                .putString("sim_selection_mode", simMode)
                .putString(PhoneFormat.PREF_COUNTRY, selectedCountry)
                .apply();
        toast("Settings saved.");
        refreshStatusInfo();
    }

    private void toggleGatewayService() {
        if (!SmsGatewayService.isServiceActive) {
            startGatewayService();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Stop the gateway?")
                .setMessage("SMS from your server will wait until you start it again.")
                .setPositiveButton("Stop", (d, w) -> stopGatewayService())
                .setNegativeButton("Keep running", null)
                .show();
    }

    private void startGatewayService() {
        if (!hasSmsPermissions()) {
            checkAndStart();
            return;
        }
        prefs.edit().putBoolean("user_stopped", false).apply();
        ContextCompat.startForegroundService(this, new Intent(this, SmsGatewayService.class));
        SmsGatewayService.statusListener = this;
        SmsGatewayService.isServiceActive = true;
        tvStatusDetail.setText("");
        renderServiceState();
    }

    private void stopGatewayService() {
        prefs.edit().putBoolean("user_stopped", true).apply();
        stopService(new Intent(this, SmsGatewayService.class));
        SmsGatewayService.isServiceActive = false;
        renderServiceState();
    }

    private void checkAndStart() {
        if (hasSmsPermissions()) {
            startGatewayService();
            return;
        }
        List<String> perms = new ArrayList<>(Arrays.asList(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms.add(Manifest.permission.POST_NOTIFICATIONS);
        ActivityCompat.requestPermissions(this, perms.toArray(new String[0]), PERMISSION_REQ_CODE);
    }

    private boolean hasSmsPermissions() {
        boolean sms = ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
        boolean phone = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
        return sms && phone;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != PERMISSION_REQ_CODE || grantResults.length == 0) return;
        refreshStatusInfo();
        if (hasSmsPermissions()) {
            startGatewayService();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("SMS permission needed")
                .setMessage("The app cannot send SMS without the SMS and Phone permissions. You can allow them in the phone's app settings.")
                .setPositiveButton("Open settings", (d, w) -> startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))))
                .setNegativeButton("Not now", null)
                .show();
    }

    private void requestUnrestrictedBattery() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public void onStatusUpdate(String status, int sentCount, int failedCount, String lastPhone) {
        runOnUiThread(() -> {
            tvStatusDetail.setText(status);
            refreshStatusInfo();
        });
    }

    @Override
    public void onMessageDispatched(SmsLogItem logItem) {
        runOnUiThread(() -> {
            refreshStatusInfo();
            refreshLogsUi();
        });
    }

    private void setFilter(String filter) {
        currentFilter = filter;
        refreshLogsUi();
    }

    private void refreshLogsUi() {
        List<SmsLogItem> all = LocalLogManager.getLogs(this);
        List<SmsLogItem> shown = new ArrayList<>();
        int sent = 0;
        for (SmsLogItem item : all) {
            if (item.success) sent++;
            if ("all".equals(currentFilter) || item.success == "sent".equals(currentFilter)) shown.add(item);
        }
        btnFilterAll.setText("All " + all.size());
        btnFilterSent.setText("Sent " + sent);
        btnFilterFailed.setText("Failed " + (all.size() - sent));
        findViewById(R.id.btnClearLogs).setVisibility(all.isEmpty() ? View.GONE : View.VISIBLE);
        tvEmptyLogs.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);

        layoutLogItems.removeAllViews();
        for (SmsLogItem item : shown.subList(0, Math.min(shown.size(), 50))) {
            View row = getLayoutInflater().inflate(R.layout.item_log, layoutLogItems, false);
            ((TextView) row.findViewById(R.id.logPhone)).setText(item.recipient);
            ((TextView) row.findViewById(R.id.logMessage)).setText(item.message);
            ((TextView) row.findViewById(R.id.logTime)).setText(item.timestamp);
            TextView status = row.findViewById(R.id.logStatus);
            boolean waiting = "unconfirmed".equals(item.delivery);
            status.setText(waiting ? "Not confirmed" : !item.success ? "Failed"
                    : "delivered".equals(item.delivery) ? "Delivered"
                    : "not_delivered".equals(item.delivery) ? "Not delivered" : "Sent");
            status.setTextColor(ContextCompat.getColor(this,
                    waiting ? R.color.warn_text : item.isProblem() ? R.color.danger : R.color.primary));
            String error = item.error != null ? item.error : item.deliveryError;
            if (error != null) {
                TextView logError = row.findViewById(R.id.logError);
                logError.setText(error);
                logError.setVisibility(View.VISIBLE);
            }
            layoutLogItems.addView(row);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        SmsGatewayService.statusListener = this;
        refreshStatusInfo();
        refreshLogsUi();
    }

    @Override
    protected void onDestroy() {
        if (SmsGatewayService.statusListener == this) SmsGatewayService.statusListener = null;
        super.onDestroy();
    }
}
