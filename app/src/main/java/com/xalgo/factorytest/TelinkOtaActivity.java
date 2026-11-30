package com.xalgo.factorytest;

import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.text.TextUtils;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.telink.ota.ble.Command;
import com.telink.ota.ble.GattConnection;
import com.telink.ota.ble.Peripheral;
import com.telink.ota.ble.UuidInfo;
import com.telink.ota.cmd.OtaCommand;
import com.telink.ota.foundation.BootOtaController;
import com.telink.ota.foundation.OtaChannel;
import com.telink.ota.foundation.OtaStatusCode;
import com.telink.ota.util.Arrays;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Telink Boot OTA page based on telink_boot_ota_android-V0.2.2. */
public class TelinkOtaActivity extends Activity {
    public static final String EXTRA_DEVICE_ADDRESS = "device_address";
    public static final String EXTRA_DEVICE_NAME = "device_name";
    private static final int REQUEST_BIN = 1001;
    private static final String PREFS = "telink_ota";
    private static final String KEY_BIN_URI = "bin_uri";

    private final Handler handler = new Handler();
    private TextView status;
    private TextView fileText;
    private TextView log;
    private ScrollView logScroll;
    private ProgressBar progress;
    private Button selectButton;
    private Button startButton;
    private GattConnection connection;
    private BootOtaController controller;
    private BluetoothDevice device;
    private byte[] firmware;
    private boolean connected;
    private boolean otaStarted;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("OTA升级");
        buildUi();
        restoreSavedFirmware();
        String address = getIntent().getStringExtra(EXTRA_DEVICE_ADDRESS);
        if (address == null || address.isEmpty()) {
            finishWithMessage("未选择设备");
            return;
        }
        try {
            device = getSystemService(android.bluetooth.BluetoothManager.class).getAdapter().getRemoteDevice(address);
        } catch (Exception e) {
            finishWithMessage("设备地址无效");
            return;
        }
        initOta();
        connection.connect(device);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // Leave room below the status bar so the first connection status line
        // is fully visible.  The extra 48px is about three OTA text heights.
        root.setPadding(24, 72, 24, 24);
        root.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFF5FBFF, 0xFFE4F5FB, 0xFFDDEBFA}));
        status = new TextView(this); status.setText("正在连接 OTA 服务…"); status.setTextColor(0xFF173B55); status.setPadding(12, 8, 12, 8);
        status.setBackground(glassBackground());
        fileText = new TextView(this); fileText.setText("未选择固件"); fileText.setTextColor(0xFF234B65); fileText.setPadding(12, 16, 12, 16);
        fileText.setBackground(glassBackground());
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); progress.setMax(100);
        log = new TextView(this); log.setTextIsSelectable(true); log.setTextSize(12); log.setTextColor(0xFF294D63); log.setPadding(10, 8, 10, 8); log.setBackgroundColor(Color.TRANSPARENT);
        selectButton = new Button(this); selectButton.setText("选择 OTA BIN"); styleButton(selectButton); selectButton.setOnClickListener(v -> selectBin());
        startButton = new Button(this); startButton.setText("开始升级"); styleButton(startButton); startButton.setEnabled(false); startButton.setOnClickListener(v -> startOta());
        Button close = new Button(this); close.setText("关闭"); styleButton(close); close.setOnClickListener(v -> finish());
        root.addView(status, spaced(status));
        root.addView(fileText, spaced(fileText));
        root.addView(progress, spaced(progress));
        root.addView(selectButton, spaced(selectButton));
        root.addView(startButton, spaced(startButton));
        root.addView(close, spaced(close));
        logScroll = new ScrollView(this);
        logScroll.setFillViewport(true);
        logScroll.addView(log, new ScrollView.LayoutParams(-1, -2));
        // Keep the log compact so the OTA controls remain visible.  The log
        // occupies about one third of the screen height.
        int logHeight = Math.max(120, getResources().getDisplayMetrics().heightPixels / 3);
        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(-1, logHeight);
        // Leave a visibly larger gap after the close button before the log.
        logParams.topMargin = 40;
        root.addView(logScroll, logParams);
        setContentView(root);
    }

    private LinearLayout.LayoutParams spaced(View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = 8;
        params.bottomMargin = 8;
        return params;
    }

    private GradientDrawable glassBackground() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(0xBFFFFFFF);
        drawable.setStroke(1, 0xFF8DBDD2);
        drawable.setCornerRadius(10);
        return drawable;
    }

    private void styleButton(Button button) {
        button.setTextColor(Color.BLACK);
        GradientDrawable drawable = new GradientDrawable();
        // Match the main page action tiles: rounded translucent surface with
        // a soft blue outline and black text.
        drawable.setColor(0xB8FFFFFF);
        drawable.setStroke(1, 0xFF78AFC7);
        drawable.setCornerRadius(6);
        button.setBackground(drawable);
        button.setAllCaps(false);
    }

    private void initOta() {
        connection = new GattConnection(this);
        connection.setConnectionCallback(new GattConnection.ConnectionCallback() {
            @Override public void onConnectionStateChange(int state, GattConnection c, int code) {
                connected = state == BluetoothGatt.STATE_CONNECTED;
                if (connected) {
                    append("BLE 已连接，启用 OTA 通知");
                    c.enableNotification(UuidInfo.OTA_SERVICE_UUID, UuidInfo.OTA_CHARACTERISTIC_UUID);
                    c.updateMtu(247);
                    status.setText("已连接，等待 OTA 服务…");
                    handler.postDelayed(() -> maybeStartAfterConnection(), 1200);
                } else if (state == BluetoothGatt.STATE_DISCONNECTED) {
                    connected = false;
                    if (otaStarted) status.setText("OTA 失败：设备断开"); else status.setText("设备已断开");
                }
            }
            @Override public void onNotify(byte[] data, UUID service, UUID characteristic, GattConnection c) {
                if (UuidInfo.OTA_SERVICE_UUID.equals(service) && UuidInfo.OTA_CHARACTERISTIC_UUID.equals(characteristic)) {
                    if (controller != null) controller.pushNotification(data);
                }
            }
            @Override public void onMtuChanged(int mtu, GattConnection c) { append("MTU=" + mtu); }
        });
        controller = new BootOtaController(new OtaChannel() {
            @Override public void sendOtaCommand(byte[] data, Object tag) {
                Command cmd = Command.newInstance();
                cmd.serviceUUID = UuidInfo.OTA_SERVICE_UUID;
                cmd.characteristicUUID = UuidInfo.OTA_CHARACTERISTIC_UUID;
                cmd.type = Command.CommandType.WRITE_NO_RESPONSE;
                cmd.data = data; cmd.tag = tag;
                connection.sendCommand(new Command.Callback() {
                    @Override public void success(Peripheral p, Command c, Object obj) { controller.otaCommandComplete(c.tag, true); }
                    @Override public void error(Peripheral p, Command c, String msg) { controller.otaCommandComplete(c.tag, false); append("OTA写入失败：" + msg); }
                    @Override public boolean timeout(Peripheral p, Command c) { controller.otaCommandComplete(c.tag, false); return false; }
                }, cmd);
            }
            @Override public void close() { connection.disconnect(); }
            @Override public boolean isConnected() { return connected; }
            @Override public int getMtu() { return Math.max(20, connection.getMtu() - 3); }
            /**
             * V3.04 registers the OTA V2 service on
             * TLKMW_OTA_TRANS_CHN_BLE_GENERAL_MODE (value 4).
             * The channel is part of every Boot OTA packet; sending 0
             * makes the firmware discard the packet because no interface
             * is registered for the NONE channel.
             */
            @Override public byte getChannelType() { return OtaCommand.CHANNEL_BLE; }
        });
        controller.setOtaCallback(new BootOtaController.BootOtaCallback() {
            @Override public void onOtaStatusChanged(int code, String info, OtaChannel c, BootOtaController ctl) {
                append(info); status.setText(info);
                if (OtaStatusCode.isComplete(code)) {
                    otaStarted = false;
                    startButton.setText("开始升级");
                    styleButton(startButton);
                    startButton.setEnabled(firmware != null && connected);
                    if (code == OtaStatusCode.SUCCESS) Toast.makeText(TelinkOtaActivity.this, "OTA升级成功", Toast.LENGTH_LONG).show();
                }
            }
            @Override public void onOtaProgressUpdate(int value, OtaChannel c, BootOtaController ctl) { progress.setProgress(value); status.setText("升级中：" + value + "%"); }
            @Override public void onLog(String message) { append(message); }
        });
    }

    private void maybeStartAfterConnection() {
        if (!connected) return;
        status.setText(firmware == null ? "OTA 服务已连接，请选择固件" : "OTA 服务已连接，可直接开始升级");
        startButton.setEnabled(firmware != null && !otaStarted);
    }

    private void selectBin() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("application/octet-stream");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BIN_URI, null);
        if (saved != null && !saved.isEmpty()) {
            try {
                // Ask the system picker to reopen at the last selected BIN.
                i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(saved));
            } catch (Exception ignored) {
            }
        }
        startActivityForResult(i, REQUEST_BIN);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_BIN || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            int takeFlags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            getContentResolver().takePersistableUriPermission(uri, takeFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_BIN_URI, uri.toString()).apply();
        loadFirmware(uri);
    }

    private void restoreSavedFirmware() {
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BIN_URI, null);
        if (saved == null || saved.isEmpty()) return;
        try {
            if (loadFirmware(Uri.parse(saved))) {
                append("已恢复上次 OTA 固件路径");
            } else {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_BIN_URI).apply();
                append("上次 OTA 固件不可读取，请重新选择");
            }
        } catch (Exception e) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_BIN_URI).apply();
            append("上次 OTA 固件不可读取，请重新选择");
        }
    }

    private boolean loadFirmware(Uri uri) {
        try (InputStream input = getContentResolver().openInputStream(uri); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (input == null) throw new IllegalStateException("文件不可读");
            byte[] buf = new byte[8192]; int n; while ((n = input.read(buf)) >= 0) { if (n > 0) out.write(buf, 0, n); }
            firmware = out.toByteArray();
            String displayPath = displayPath(uri);
            fileText.setText(displayPath + "\n" + firmware.length + " bytes");
            startButton.setEnabled(connected && !otaStarted);
            append("已载入 OTA 固件：" + displayPath + "，" + firmware.length + " bytes");
            return true;
        } catch (Exception e) {
            firmware = null;
            fileText.setText("读取固件失败：" + e.getMessage());
            return false;
        }
    }

    private String displayPath(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0 && !TextUtils.isEmpty(cursor.getString(index))) return cursor.getString(index);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        String raw = uri.toString();
        try { return URLDecoder.decode(raw, StandardCharsets.UTF_8.name()); }
        catch (Exception ignored) { return raw; }
    }

    private void startOta() {
        if (!connected || firmware == null || otaStarted) return;
        otaStarted = true;
        startButton.setText("正在升级");
        styleUpgradingButton(startButton);
        startButton.setEnabled(false);
        progress.setProgress(0);
        status.setText("正在启动 OTA…");
        controller.startOta(firmware);
    }

    private void styleUpgradingButton(Button button) {
        button.setTextColor(Color.BLACK);
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(0xFFD6D6D6);
        drawable.setStroke(1, 0xFF9A9A9A);
        drawable.setCornerRadius(6);
        button.setBackground(drawable);
    }

    private void append(String message) {
        runOnUiThread(() -> {
            log.append(message + "\n");
            if (logScroll != null) {
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            }
        });
    }
    private void finishWithMessage(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); finish(); }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (controller != null) controller.reset(false);
        // Release the OTA page's private GATT session.  The main page keeps
        // its own BLE session, so closing this page does not disconnect the
        // user's main-page connection.
        if (connection != null) connection.clearAll(true);
        super.onDestroy();
    }
}
