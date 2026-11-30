/********************************************************************************************************
 * @file OtaController.java
 *
 * @brief for TLSR chips
 *
 * @author telink
 * @date Sep. 30, 2019
 *
 * @par Copyright (c) 2019, Telink Semiconductor (Shanghai) Co., Ltd. ("TELINK")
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

import android.os.Handler;

import com.telink.ota.ble.BootOtaPacketParser;
import com.telink.ota.ble.GattConnection;
import com.telink.ota.cmd.OtaCommand;
import com.telink.ota.cmd.OtaOpcode;
import com.telink.ota.rsp.BasicResponse;
import com.telink.ota.rsp.BreakpointInfoResponse;
import com.telink.ota.rsp.CurFWDataRequest;
import com.telink.ota.rsp.CurFWDescriptorRequest;
import com.telink.ota.rsp.OtaEnd;
import com.telink.ota.rsp.ParamNegoResponse;
import com.telink.ota.rsp.StartResponse;
import com.telink.ota.rsp.SyncLoss;
import com.telink.ota.rsp.TotalFWDescriptorsResponse;
import com.telink.ota.rsp.VersionResponse;
import com.telink.ota.util.Arrays;
import com.telink.ota.util.OtaLogger;

/**
 * Update direct connected device for update,
 * based on gatt connection {@link GattConnection}
 */
public class BootOtaController {

    private static final int TAG_OTA_FW_DATA_RSP = 0x01;

    /**
     * timer for version request
     */
    private static final long TIMEOUT_VERSION_RSP = 10 * 1000;

    private final BootOtaPacketParser mOtaParser = new BootOtaPacketParser();

    private boolean otaRunning = false;

    protected Handler mTimeoutHandler;

//    private GattConnection mConnection;

    private BootOtaCallback mCallback;

    /**
     * mtu - 3
     */
    private int packetLen;

    private long startTick;

    private int handshake = 1;

    private static final int HANDSHAKE_IGNORE = 0xFFFF;

    private OtaChannel otaChannel;


    public BootOtaController(OtaChannel otaChannel) {
        mTimeoutHandler = new Handler();
        this.otaChannel = otaChannel;
//        mConnection = gattConnection;
    }

    public void setOtaCallback(BootOtaCallback callback) {
        this.mCallback = callback;
    }

    private void clear() {
        this.mOtaParser.clear();
    }

    public void startOta(byte[] firmwareData) {
        OtaLogger.d("start ota ");
        if (otaRunning) {
            onOtaFailure(OtaStatusCode.BUSY, "busy");
            return;
        }

        if (!otaChannel.isConnected()) {
            onOtaFailure(OtaStatusCode.FAIL_UNCONNECTED, "OTA fail: device not connected");
            return;
        }
        if (firmwareData == null) {
            onOtaFailure(OtaStatusCode.FAIL_FIRMWARE_CHECK_ERR, "OTA fail: firmware data error");
            return;
        }
        resetOta();

//        this.packetLen = mConnection.getMtu() - 3;

        this.packetLen = otaChannel.getMtu();
        // packetLen - 7 - 4  // 7 for header, 4 for send number
        boolean checkData = this.mOtaParser.setData(firmwareData);
        if (!checkData) {
            onOtaFailure(OtaStatusCode.FAIL_FIRMWARE_CHECK_ERR, "OTA fail: bin total fw descriptor valid size error");
            return;
        }
        startTick = System.currentTimeMillis();
        otaRunning = true;
        mTimeoutHandler.removeCallbacks(OTA_TIMEOUT_TASK);
        mTimeoutHandler.postDelayed(OTA_TIMEOUT_TASK, 60 * 60 * 1000);
//        mConnection.enableNotification(UuidInfo.OTA_SERVICE_UUID, UuidInfo.OTA_CHARACTERISTIC_UUID);
        onOtaStart();

        sendVersionRequest();
    }

    private void sendBootOtaCommand(byte opcode, byte[] payload) {
        onLog(String.format("send ota command : %02X", opcode));
        int len = OtaCommand.LEN_WITHOUT_PAYLOAD + (payload == null ? 0 : payload.length);
        int df = len - packetLen;
        if (df <= 0 || payload == null) {
            OtaLogger.d("send unsegmented cmd");
            postBootOtaCommand(new OtaCommand(opcode, (short) OtaCommand.SEG_COMPLETE, payload, otaChannel.getChannelType()));
        } else {
            int plLen = packetLen - 7;
            int segmentSize = (payload.length + (plLen - 1)) / plLen;
            OtaLogger.d("segmented payload : " + Arrays.bytesToHexString(payload));
            OtaLogger.d(String.format("send segmented cmd : payloadLen=%d , segmentSize=%d", payload.length, segmentSize));
            int seg;
            byte[] segPayload;
            int offset = 0;
            for (int i = 0; i < segmentSize; i++) {
                if (i == 0) {
                    seg = OtaCommand.SEG_START;
                } else if (i == segmentSize - 1) {
                    seg = OtaCommand.SEG_END;
                } else {
                    seg = OtaCommand.SEG_CONTINUE;
                }
                seg |= (i << 2);
                int dataLen = Math.min(payload.length - offset, plLen);
                segPayload = new byte[dataLen];
                System.arraycopy(payload, offset, segPayload, 0, dataLen);
                offset += dataLen;
                postBootOtaCommand(new OtaCommand(opcode, (short) seg, segPayload, otaChannel.getChannelType()));
            }
        }
    }

    private void postBootOtaCommand(OtaCommand command) {
//        Command cmd = Command.newInstance();
//        cmd.serviceUUID = UuidInfo.OTA_SERVICE_UUID;
//        cmd.characteristicUUID = UuidInfo.OTA_CHARACTERISTIC_UUID;
//        cmd.type = Command.CommandType.WRITE_NO_RESPONSE;
//        cmd.data = command.toBytes();
//        if (command.opcode == OtaOpcode.OPC_CUR_FW_DATA_RSP.code) {
//
//
//
//
//
//
//
//            cmd.tag = TAG_OTA_FW_DATA_RSP;
//        }
        Integer tag = null;
        if (command.opcode == OtaOpcode.OPC_CUR_FW_DATA_RSP.code) {
            tag = TAG_OTA_FW_DATA_RSP;
        }
        otaChannel.sendOtaCommand(command.toBytes(), tag);
//        mConnection.sendCommand(OTA_CMD_CB, cmd);
    }


    private void sendVersionRequest() {
        sendBootOtaCommand(OtaOpcode.OPC_VERSION_REQ.code, null);
    }

    private void sendParamNegoRequest() {
//        packetLen = 20;  // test segment
        sendBootOtaCommand(OtaOpcode.OPC_PARAM_NEGO_REQ.code, new byte[]{(byte) packetLen, (byte) (packetLen >> 8)});
    }

    private void sendBreakpointInfoRequest() {
        sendBootOtaCommand(OtaOpcode.OPC_BREAK_INFO_REQ.code, null);
    }

    private void sendTotalFwDescriptorNotify() {
        sendBootOtaCommand(OtaOpcode.OPC_TOTAL_FW_DESCRIPTOR_NOTIFY.code, mOtaParser.getTotalFwDescriptor());
    }

    private void sendOtaStart() {
        sendBootOtaCommand(OtaOpcode.OPC_START_OTA_REQ.code, null);
    }

    private void sendCurFwDescRsp(int offset) {
        if (mOtaParser.nexFirmware()) {
            byte[] curFWDescriptor = mOtaParser.getCurFWDescriptor(offset);
            if (curFWDescriptor == null) {
                onOtaFailure(-1, "descriptor offset error");
                return;
            }
            onLog("sendCurFwDescRsp : " + offset + " " + Arrays.bytesToHexString(curFWDescriptor));
            sendBootOtaCommand(OtaOpcode.OPC_CUR_FW_DESCRIPTOR_RSP.code, curFWDescriptor);
        } else {
            onOtaFailure(-1, "no other firmware");
            return;
        }
    }

    private void sendCurFwDataRsp(boolean localContinuous) {
        byte[] curFWData = mOtaParser.getPdu();
        if (curFWData == null) {
            if (localContinuous) {
                onLog("current bin send complete");
                return;
            } else {
                onOtaFailure(-1, "current fw data offset error");
                return;
            }
        }
        sendBootOtaCommand(OtaOpcode.OPC_CUR_FW_DATA_RSP.code, curFWData);
    }

    private void sendOtaEndAck() {
        int rebootDelay = 0;
        byte[] payload = new byte[]{
                (byte) (rebootDelay & 0xFF),
                (byte) ((rebootDelay >> 8) & 0xFF),
                (byte) ((rebootDelay >> 16) & 0xFF),
                (byte) ((rebootDelay >> 24) & 0xFF),
        };
        sendBootOtaCommand(OtaOpcode.OPC_OTA_TRANS_END_ACK.code, payload);
    }


    private void onCmdResponseError(String desc) {
        onLog(desc);
    }

    private void onVersionRsp(BasicResponse basicResponse) {
        VersionResponse versionResponse = VersionResponse.from(basicResponse);
        onLog("version rsp : " + Arrays.bytesToHexString(versionResponse.version));
        sendParamNegoRequest();
    }

    private void onParamNegoRsp(BasicResponse basicResponse) {
        ParamNegoResponse paramNegoResponse = ParamNegoResponse.from(basicResponse);
        if (paramNegoResponse == null) {
            onCmdResponseError("ParamNegoResponse format error");
            return;
        }
        onLog(String.format("param nego rsp , mtu=%d interval=%d", paramNegoResponse.mtu, paramNegoResponse.handShakeInterval));
        this.packetLen = paramNegoResponse.mtu;
        this.handshake = paramNegoResponse.handShakeInterval;
        mOtaParser.resetPduLen(this.packetLen - 7 - 4);
        sendBreakpointInfoRequest();
    }

    private void onBreakInfoRsp(BasicResponse basicResponse) {
        BreakpointInfoResponse rsp = BreakpointInfoResponse.from(basicResponse);
        if (rsp == null) {
            onCmdResponseError("BreakpointInfoResponse format error");
            return;
        }
        onLog(String.format("break info rsp , lastBinIndex=%d lastReceiveOffset=%d", rsp.lastBinIndex, rsp.lastReceiveOffset));
        sendTotalFwDescriptorNotify();
    }

    private void onTotalFwDescRsp(BasicResponse basicResponse) {
        TotalFWDescriptorsResponse rsp = TotalFWDescriptorsResponse.from(basicResponse);
        if (rsp == null) {
            onCmdResponseError("onTotalFwDescRsp format error");
            return;
        }
        if (!rsp.isSuccess()) {
            onCmdResponseError("onTotalFwDescRsp status error : " + rsp.status);
            return;
        }
        sendOtaStart();
    }

    private void onOtaStartRsp(BasicResponse basicResponse) {
        StartResponse rsp = StartResponse.from(basicResponse);
        if (rsp == null) {
            onCmdResponseError("StartResponse format error");
            return;
        }
        if (!rsp.isReady()) {
            onCmdResponseError("StartResponse status error : " + rsp.status);
            return;
        }
        onLog("ota start rsp ready");
    }

    private void onCurFwDescriptorReq(BasicResponse basicResponse) {
        CurFWDescriptorRequest rsp = CurFWDescriptorRequest.from(basicResponse);
        if (rsp == null) {
            onCmdResponseError("CurFWDescriptorRequest format error");
            return;
        }
        int offset = rsp.offset;
        onLog("cur fw descriptor req : " + rsp.offset);
        sendCurFwDescRsp(offset);
    }

    private void onCurFwDataReq(BasicResponse basicResponse) {
        CurFWDataRequest rsp = CurFWDataRequest.from(basicResponse);
        if (rsp == null) {
            onCmdResponseError("CurFWDataRequest format error");
            return;
        }
        onLog("cur fw data req : " + rsp.offset);
        if (!mOtaParser.resetFirmwareOffset(rsp.offset)) {
            onLog("parse bin index err(req)");
            return;
        }

        sendCurFwDataRsp(false);
        setOtaProgressChanged();
    }

    private void onSyncLoss(BasicResponse basicResponse) {
        SyncLoss rsp = SyncLoss.from(basicResponse);
        if (rsp == null) {
            onCmdResponseError("SyncLoss format error");
            return;
        }
        onLog(String.format("sync loss : offset=%d number=%d", rsp.offset, rsp.expectNumber));
        mOtaParser.resetIndex(rsp.expectNumber);

        if (!mOtaParser.resetFirmwareOffset(rsp.offset)) {
            onLog("parse bin index err(sync)");
            return;
        }
        sendCurFwDataRsp(false);
    }

    private void onEndRsp(BasicResponse basicResponse) {
        OtaEnd rsp = OtaEnd.from(basicResponse);
        if (rsp == null) {
            onCmdResponseError("OtaEnd format error");
            return;
        }
        onLog(String.format("end rsp : %02X", rsp.reason));
        if (rsp.isSuccess()) {
            sendOtaEndAck();
            onOtaProgress(100);
            onOtaSuccess();
        } else {
            onOtaFailure(OtaStatusCode.FAIL_OTA_RESULT_NOTIFICATION, rsp.getReasonDesc());
        }
    }

    public void pushNotification(byte[] notificationData) {
        BasicResponse basicResponse = BasicResponse.fromBytes(notificationData);
        if (basicResponse == null) {
            onLog("parse rsp error");
            return;
        }
        OtaLogger.d(String.format("ota device notify : %02X", basicResponse.opcode));
        OtaOpcode otaOpcode = OtaOpcode.fromCode(basicResponse.opcode);
        switch (otaOpcode) {
            case OPC_VERSION_RSP:
                onVersionRsp(basicResponse);
                break;

            case OPC_PARAM_NEGO_RSP:
                onParamNegoRsp(basicResponse);
                break;

            case OPC_BREAK_INFO_RSP:
                onBreakInfoRsp(basicResponse);
                break;

            case OPC_TOTAL_FW_DESCRIPTOR_RSP:
                onTotalFwDescRsp(basicResponse);
                break;

            case OPC_START_OTA_RSP:
                onOtaStartRsp(basicResponse);
                break;

            case OPC_CUR_FW_DESCRIPTOR_REQ:
                onCurFwDescriptorReq(basicResponse);
                break;

            case OPC_CUR_FW_DATA_REQ:
                onCurFwDataReq(basicResponse);
                break;

            case OPC_SYNC_LOSS:
                onSyncLoss(basicResponse);
                break;

            case OPC_OTA_TRANS_END:
                onEndRsp(basicResponse);
                break;
        }
    }

    public void reset(boolean disconnect) {
        resetOta();
        if (disconnect) {
            otaChannel.close();
        }
    }

    private void updateOtaState(int code, String extra) {
        if (mCallback != null) {
            mCallback.onOtaStatusChanged(code, extra, this.otaChannel, this);
        }
    }


    protected void onOtaStart() {
        updateOtaState(OtaStatusCode.STARTED, "OTA started");
    }

    protected void onOtaSuccess() {
        resetOta();
        updateOtaState(OtaStatusCode.SUCCESS, "OTA success");
        long during = System.currentTimeMillis() - startTick;
        long totalSeconds = during / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        onLog(String.format("ota duration : %02dm%02ds", minutes, seconds));
    }

    protected void onOtaFailure(int statusCode, String extra) {
        resetOta();
        updateOtaState(statusCode, extra);
    }

    protected void onOtaProgress(int progress) {
        if (mCallback != null) {
            mCallback.onOtaProgressUpdate(progress, this.otaChannel, this);
        }
    }

    private void resetOta() {
        otaRunning = false;
        this.mTimeoutHandler.removeCallbacksAndMessages(null);
        this.mOtaParser.clear();
    }

    private void setOtaProgressChanged() {
        if (this.mOtaParser.invalidateProgress()) {
            onOtaProgress(this.mOtaParser.getProgress());
        }
    }

    private void onLog(String log) {
        if (mCallback != null) {
            mCallback.onLog(log);
        }
    }

    private void validateOta() {
        int index = mOtaParser.getIndex();
        if (handshake != HANDSHAKE_IGNORE && index % handshake == 0) {
            OtaLogger.d("waiting for fw data request");
        } else {
            sendCurFwDataRsp(true);
        }
    }

    public void otaCommandComplete(Object tag, boolean success) {
        if (!success) {
            return;
        }
        if (tag == null) {
            return;
        }
        if (tag.equals(TAG_OTA_FW_DATA_RSP)) {
            validateOta();
        }
    }


    /**
     * request version timeout
     */
    private final Runnable OTA_FW_VERSION_RSP_TASK = () -> onOtaFailure(OtaStatusCode.FAIL_FW_VERSION_REQ_TIMEOUT, "OTA fail: firmware version request timeout(please check whether the notify property exists)");


    private final Runnable OTA_TIMEOUT_TASK = () -> onOtaFailure(OtaStatusCode.FAIL_FLOW_TIMEOUT, "OTA fail: flow timeout");

    public interface BootOtaCallback {
        /**
         * @param statusCode {@link OtaStatusCode}
         */
        void onOtaStatusChanged(int statusCode, String info, OtaChannel otaChannel, BootOtaController controller);

        void onOtaProgressUpdate(int progress, OtaChannel otaChannel, BootOtaController controller);

        void onLog(String log);
    }

}
