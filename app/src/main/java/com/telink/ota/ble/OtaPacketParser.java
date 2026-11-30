/********************************************************************************************************
 * @file OtaPacketParser.java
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
package com.telink.ota.ble;

import com.telink.ota.util.Arrays;
import com.telink.ota.util.OtaLogger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

public class OtaPacketParser {

    private int total;
    private int index = -1;
    private byte[] data;
    private int progress;
    private int pduLength = 16;

    private byte[] totalFwDescriptor;


    public void setData(byte[] data) {
        this.clear();
        this.data = data;
//        this.pduLength = pduLen;
//        int length = this.data.length;
//        if (length % pduLen == 0) {
//            total = length / pduLen;
//        } else {
//            total = (int) Math.floor(((float) length) / pduLen + 1);
//        }
    }

    /**
     * PID	Word	全F时默认跳过
     * VID	Word	全F时默认跳过
     * 启动地址	Word	此固件实际的启动地址
     * Feature Map	Array	8 Bytes 支持的feature，包含压缩解压缩[TODO]、加解密[TODO]，数字校验、固件完整性等，客户可按照需求选择性支持
     * Resv	Array	12 Bytes
     * CRC	Array	32 Bytes CRC (Cur FW Descriptor)  @滕子煜
     *
     * @return
     */
    public byte[] getCurFWDescriptor(int offset) {
        int len = 64; //  pid + vid + boot_adr + feature_map + rsv + crc
        byte[] d = new byte[len];
        if (data.length < offset + len) {
            return null;
        }
        System.arraycopy(data, offset, d, 0, len);
        return d;
    }

    public byte[] getTotalFwDescriptor() {
        return totalFwDescriptor;
    }

    public void resetPduLen(int pduLen) {
        this.pduLength = pduLen;
        int length = this.data.length;
        if (length % pduLen == 0) {
            total = length / pduLen;
        } else {
            total = (int) Math.floor(((float) length) / pduLen + 1);
        }
    }

    public byte[] getPdu(int offset) {
        int rest = this.data.length - offset;
        if (rest <= 0) {
            return null;
        }
        int len = Math.min(rest, pduLength);
        byte[] data = ByteBuffer.allocate(4 + len).order(ByteOrder.LITTLE_ENDIAN).putInt(index).put(this.data, offset, len).array();
        this.index += 1;
        return data;
    }


    public void clear() {
        this.progress = 0;
        this.total = 0;
        this.index = -1;
        this.data = null;
    }

    public byte[] getFirmwareVersion() {
        if (data.length < 6) return null;
        byte[] version = new byte[4];
        System.arraycopy(data, 2, version, 0, 4);
        return version;
//        return new String(version);
    }

    public boolean hasNextPacket() {
        return this.total > 0 && (this.index + 1) < this.total;
    }

    public boolean isLast() {
        return (this.index + 1) == this.total;
    }

    public int getNextPacketIndex() {
        return this.index + 1;
    }

    public byte[] getNextPacket() {

        int index = this.getNextPacketIndex();
        byte[] packet = this.getPacket(index);
        this.index = index;

        return packet;
    }

    public byte[] getPacket(int index) {

        int length = this.data.length;
        int packetSize;

        if (length > pduLength) {
            if ((index + 1) == this.total) {
                packetSize = length - index * pduLength; // 剩余 data
            } else {
                packetSize = pduLength;
            }
        } else {
            packetSize = length;
        }


        int totalSize;
        if (packetSize == pduLength) {
            totalSize = pduLength + 4; //
        } else {
            int dataSize = (packetSize % 16 == 0) ? packetSize : ((packetSize / 16 + 1) * 16);
            totalSize = dataSize + 4;
            OtaLogger.d("last: " + totalSize);
            //  (int) Math.ceil(((double) packetSize) / 16) * 16;
        }

        byte[] packet = new byte[totalSize];
        for (int i = 0; i < totalSize; i++) {
            packet[i] = (byte) 0xFF;
        }
        System.arraycopy(this.data, index * pduLength, packet, 2, packetSize);

        this.fillIndex(packet, index);
        int crc = this.crc16(packet);
        this.fillCrc(packet, crc);
        OtaLogger.d(String.format(Locale.getDefault(), "ota packet ---> index : %d  total : %d crc : %04X content : %s", index, this.total, crc, Arrays.bytesToHexString(packet, "")));
        return packet;
    }

    public byte[] getCheckPacket() {
        byte[] packet = new byte[16];
        for (int i = 0; i < 16; i++) {
            packet[i] = (byte) 0xFF;
        }

        int index = this.getNextPacketIndex();
        this.fillIndex(packet, index);
        int crc = this.crc16(packet);
        this.fillCrc(packet, crc);
        OtaLogger.d("ota check packet ---> index : " + index + " crc : " + crc + " content : " + Arrays.bytesToHexString(packet, ""));
        return packet;
    }

    public void fillIndex(byte[] packet, int index) {
        int offset = 0;
        packet[offset++] = (byte) (index & 0xFF);
        packet[offset] = (byte) (index >> 8 & 0xFF);
    }

    public void fillCrc(byte[] packet, int crc) {
        int offset = packet.length - 2;
        packet[offset++] = (byte) (crc & 0xFF);
        packet[offset] = (byte) (crc >> 8 & 0xFF);
    }

    public int crc16(byte[] packet) {

        int length = packet.length - 2;
        short[] poly = new short[]{0, (short) 0xA001};
        int crc = 0xFFFF;
        int ds;

        for (int j = 0; j < length; j++) {

            ds = packet[j];

            for (int i = 0; i < 8; i++) {
                crc = (crc >> 1) ^ poly[(crc ^ ds) & 1] & 0xFFFF;
                ds = ds >> 1;
            }
        }

        return crc;
    }

    public boolean invalidateProgress() {

        float a = this.getNextPacketIndex();
        float b = this.total;
        OtaLogger.d("invalidate progress: " + a + " -- " + b);
        int progress = (int) Math.floor((a / b * 100));

        if (progress == this.progress)
            return false;

        this.progress = progress;

        return true;
    }

    public int getProgress() {
        return this.progress;
    }

    public int getIndex() {
        return this.index;
    }
}
