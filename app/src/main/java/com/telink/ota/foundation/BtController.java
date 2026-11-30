/********************************************************************************************************
 * @file BtController.java
 *
 * @brief for TLSR chips
 *
 * @author telink
 * @date Sep. 30, 2021
 *
 * @par Copyright (c) 2021, Telink Semiconductor (Shanghai) Co., Ltd. ("TELINK")
 *
 *          Licensed under the Apache License, Version 2.0 (the "License");
 *          you may not use this file except in compliance with the License.
 *          You may obtain a copy of the License at
 *
 *              http://www.apache.org/licenses/LICENSE-2.0
 *
 *          Unless required by applicable law or agreed to in writing, software
 *          distributed under the License is distributed on an "AS IS" BASIS,
 *          WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *          See the License for the specific language governing permissions and
 *          limitations under the License.
 *******************************************************************************************************/
package com.telink.ota.foundation;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Handler;

import com.telink.ota.util.Arrays;
import com.telink.ota.util.OtaLogger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.UUID;

public class BtController {

    // 00001101-0000-1000-8000-00805F9B34FB
    // 0CF12D31-FAC3-4553-BD80-D6832E7B3850
    // 00001101-0000-1000-8000-00805F9B34FB
    // 0CF12D31-FAC3-4553-BD80-D6832E7B3850
    // 0x54, 0x45, 0x4C, 0x49, 0x4E, 0x4B, 0x5F, 0x43, 0x43, 0x54, 0x57, 0x53, 0x5F, 0x4F, 0x54, 0x41
    // 54454C494E4B5F43435457535F4F5441
//    public static final UUID SDP_UUID = UUID.fromString("0CF12D31-FAC3-4553-BD80-D6832E7B3850");
    private UUID sppUuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
//    private UUID sppUuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    /**
     * SPP disconnected
     */
    public static final int CONN_STATE_DISCONNECTED = 0x00;

    /**
     * SPP connecting
     */
    public static final int CONN_STATE_CONNECTING = 0x01;


    /**
     * SPP connected
     */
    public static final int CONN_STATE_CONNECTED = 0x02;

    /**
     * current connection state
     */
    public int connState = CONN_STATE_DISCONNECTED;

    /**
     * IDLE
     */
    public static final int OTA_STATE_IDLE = 0x00;

    /**
     * bluetooth socket used for send and receive data
     */
    private BluetoothSocket bluetoothSocket = null;

    private boolean socketListening = false;

    private BluetoothDevice bluetoothDevice;

    private BtCallback btCallback;

    private Handler handler = new Handler();

    private Context mContext;

    BluetoothAdapter mBluetoothAdapter;

    private int serviceIndex = 0;

    private BluetoothHeadset headsetProfile;

    private static final int PROFILE_SERVICE_MAX = 2;


    private final BluetoothProfile.ServiceListener PROFILE_LISTENER = new BluetoothProfile.ServiceListener() {
        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            OtaLogger.d("onServiceConnected - " + profile);
            if (BluetoothProfile.HEADSET == profile) {
                serviceIndex++;
                headsetProfile = (BluetoothHeadset) proxy;
            } else if (BluetoothProfile.A2DP == profile) {
                serviceIndex++;
//                a2dpProfile = (BluetoothA2dp) proxy;
            }
//            if (serviceIndex >= PROFILE_SERVICE_MAX) {
//                if (btCallback != null) {
//                    btCallback.onInitComplete();
//                }
//            }
        }

        @Override
        public void onServiceDisconnected(int profile) {
            OtaLogger.d("onServiceDisconnected - " + profile);
        }
    };

    /**
     * init controller
     */
    public void init(BluetoothDevice device, BtCallback callback, UUID sppUUID) {
        this.bluetoothDevice = device;
        this.btCallback = callback;
        this.mBluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
        serviceIndex = 0;
        if (sppUUID != null) {
            this.sppUuid = sppUUID;
        }
        mBluetoothAdapter.getProfileProxy(mContext, PROFILE_LISTENER, BluetoothProfile.HEADSET);
    }

    /**
     * check headset and a2dp
     *
     * @param device
     */
    private void checkProfileState(BluetoothDevice device) {
        int headsetSt = getDeviceConnectionState(BluetoothProfile.HEADSET, device);

        int a2dpSt = getDeviceConnectionState(BluetoothProfile.A2DP, device);

        OtaLogger.d("headset connect state - 0 : " + headsetSt);

        OtaLogger.d("a2dp connect state - 0 : " + a2dpSt);

        if (headsetSt != BluetoothProfile.STATE_CONNECTED) {
            connectProfile(BluetoothProfile.HEADSET, device);
        }

        if (a2dpSt != BluetoothProfile.STATE_CONNECTED) {
            connectProfile(BluetoothProfile.A2DP, device);
        }
    }


    public int getDeviceConnectionState(int profile, BluetoothDevice device) {
        if (profile == BluetoothProfile.HEADSET) {
            if (headsetProfile != null) {
                return headsetProfile.getConnectionState(bluetoothDevice);
            }
        } else if (profile == BluetoothProfile.A2DP) {
//            if (a2dpProfile != null) {
//                return a2dpProfile.getConnectionState(bluetoothDevice);
//            }
        }
        return -1;
    }


    public void connectProfile(int profile, BluetoothDevice device) {
        OtaLogger.d("connect profile : " + profile);
        if (profile == BluetoothProfile.HEADSET) {
            if (headsetProfile != null) {
                Class<? extends BluetoothHeadset> clazz = headsetProfile.getClass();
                Method m2;
                try {
                    OtaLogger.d("connect headset");
                    m2 = clazz.getMethod("connect", BluetoothDevice.class);
                    m2.invoke(headsetProfile, device);
                } catch (Exception e) {
                    OtaLogger.e("connect headset error:" + e.toString());
                }
            }
        } else if (profile == BluetoothProfile.A2DP) {
//            if (a2dpProfile != null) {
//                Class<? extends BluetoothA2dp> clazz = a2dpProfile.getClass();
//                Method m2;
//                try {
//                    TelinkLog.d("connect a2dp");
//                    m2 = clazz.getMethod("connect", BluetoothDevice.class);
//                    m2.invoke(a2dpProfile, device);
//                } catch (Exception e) {
//                    TelinkLog.e("connect a2dp error:" + e.toString());
//                }
//            }
        }
    }


    public void createConnection() {
        updateConnectState(CONN_STATE_CONNECTING);
        new Thread(() -> {
            try {
                checkProfileState(bluetoothDevice);
                OtaLogger.d("spp uuid : " + sppUuid.toString());
                bluetoothSocket = bluetoothDevice.createRfcommSocketToServiceRecord(sppUuid);
                bluetoothSocket.connect();
                OtaLogger.d("socket connect success");
                socketListening = true;
                updateConnectState(CONN_STATE_CONNECTED);
                while (socketListening) {
                    if (!bluetoothSocket.isConnected()) {
                        closeConnection();
                        break;
                    }
//                        OtaLogger.d("socket " +  bluetoothSocket.isConnected());
                    InputStream inputStream = bluetoothSocket.getInputStream();
                    if (inputStream == null) continue;
                    int a = inputStream.available();
                    if (a == -1) {
                        OtaLogger.w("available -1");
                        closeConnection();
                        break;
                    }
                    if (a != 0) {
                        OtaLogger.d("input stream available: " + a);
                        byte[] buffer = new byte[a];
                        inputStream.read(buffer);
                        onDataReceived(buffer);
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
                closeConnection();
            }
        }).start();
    }

    public boolean isConnected() {
        return connState == CONN_STATE_CONNECTED;
    }

    private final Runnable CONN_TIMEOUT_TASK = () -> closeConnection();

    private void updateConnectState(int newState) {
        handler.removeCallbacks(CONN_TIMEOUT_TASK);
        if (newState == CONN_STATE_CONNECTING) {
            handler.postDelayed(CONN_TIMEOUT_TASK, 5 * 1000);
        }
        if (this.connState != newState) {
            this.connState = newState;
            btCallback.onConnectionStateChanged(newState);
        }
    }


    public void disconnect() {
        closeConnection();
    }

    public void clear() {
        disconnect();
    }

    private void closeConnection() {
        socketListening = false;
        if (bluetoothSocket != null) {
            try {
                bluetoothSocket.close();
                bluetoothSocket = null;
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        updateConnectState(CONN_STATE_DISCONNECTED);
    }


    private void onDataReceived(byte[] data) {
        OtaLogger.d("data received: " + Arrays.bytesToHexString(data, ":"));
        btCallback.onDataReceived(data);

    }

    public void sendData(byte[] data) {
        if (bluetoothSocket != null) {
            OutputStream outputStream = null;
            try {
                OtaLogger.d("send data: " + Arrays.bytesToHexString(data));
                outputStream = bluetoothSocket.getOutputStream();
                outputStream.write(data);
                outputStream.flush();
//                outputStream.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    public interface BtCallback {
        void onConnectionStateChanged(int state);

        void onDataReceived(byte[] data);
    }
}
