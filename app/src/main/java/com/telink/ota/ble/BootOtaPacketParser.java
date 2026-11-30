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

public class BootOtaPacketParser {

    private int total;
    private int sentPuds = 0;
    private int index = 0;
    private byte[] data;
    private int progress;
    private int pduLength = 16;

    private byte[] totalFwDescriptor;

    private FwDescriptors[] fwDescriptors;
    private int totalBinSize = 0;

    private int binIndex;

    private int firmwareOffset = 0;

    public boolean setData(byte[] data) {
        this.clear();
        this.data = data;
        this.index = 0;
        this.binIndex = -1;
        sentPuds = 0;
        return parseTotalFwDesc();
    }

    public void resetPduLen(int pduLength) {
        this.pduLength = pduLength;
        this.total = (totalBinSize + pduLength - 1) / pduLength;
    }

    /**
     * Version	Word	Total FW Descriptors 的版本号，支持升级
     * Valid Size	Word	Total FW Descriptors 的实际有效size
     * FW Count	Word	描述的固件数量
     * Total Size	Word	脚本生成的APP FW的total size，用来计算是否支持乒乓升级
     * FW Group count	Word	文件组的数量。至少需要有一种。若支持多bin切换时，可以有多种。
     * FW Group List	Array	文件组的具体内容。实际以链表的形式存储，链表节点数取决于FW Group count。
     * 每一个节点的长度不定，取决于此文件组内有几个bin。数据格式参考 Table 4.3
     * FW Descriptors
     * List	Array	实际以链表的形式存储，链表节点数取决于FW Count。
     * 每一个节点的长度固定，具体实现参考 Table 4.4
     * Resv	Array	16 Bytes
     * CRC	Array	32 Bytes Total FW Descriptors的CRC。Boot启动或OTA流程需要首先对此内容进行校验。
     */
    private boolean parseTotalFwDesc() {
        int offset = 0;
        int version = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
        offset += 4;
        OtaLogger.d(String.format("version : %08X", version));

        int validSize = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
        offset += 4;
        if (validSize > this.data.length) {
            return false;
        }

        int fwCount = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
        offset += 4;

        int totalSize = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
        offset += 4;
        OtaLogger.d(String.format("total size : %08X", totalSize));

        int fwGroupCount = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
        offset += 4;  // offset 20

        FwGroup[] fwGroups = new FwGroup[fwGroupCount];
        FwGroup fwG;
        for (int i = 0; i < fwGroupCount; i++) {
            fwG = new FwGroup();
            fwG.binCount = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
            offset += 4;
            fwG.binType = new int[fwG.binCount];
            fwG.binVersion = new int[fwG.binCount];
            for (int j = 0; j < fwG.binCount; j++) {
                fwG.binType[i] = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
                offset += 4;
                fwG.binVersion[j] = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
                offset += 4;
            }

            fwG.rsv = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
            offset += 4;
            fwGroups[i] = fwG;
            OtaLogger.d("fw group : " + i + " -> " + fwG.toString());
        }

        FwDescriptors[] fwDescriptors = new FwDescriptors[fwCount];
        FwDescriptors fwD;
        totalBinSize = 0;
        for (int i = 0; i < fwCount; i++) {
            fwD = new FwDescriptors();
            fwD.binType = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
            offset += 4;
            fwD.binVersion = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
            offset += 4;
            fwD.binStart = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
            offset += 4;
            fwD.binSize = Arrays.bytes2Integer(data, offset, 4, ByteOrder.LITTLE_ENDIAN);
            offset += 4;
            fwD.rsv = new byte[16];
            System.arraycopy(data, offset, fwD.rsv, 0, 16);
            offset += 16;
            fwDescriptors[i] = (fwD);
            totalBinSize += fwD.binSize;
            OtaLogger.d("fw descriptors : " + i + " -> " + fwD.toString());
        }
        this.fwDescriptors = fwDescriptors;

        byte[] rsv = new byte[16];
        System.arraycopy(data, offset, rsv, 0, 16);
        offset += 16;
        OtaLogger.d("rsv : " + Arrays.bytesToHexString(rsv));

        byte[] crc = new byte[32];
        System.arraycopy(data, offset, crc, 0, 32);
        offset += 32;
        OtaLogger.d("crc : " + Arrays.bytesToHexString(crc));

        totalFwDescriptor = new byte[validSize];
        OtaLogger.d(String.format("parse complete : validSize=%d offset=%d totalBinSize=%d", validSize, offset, totalSize));
        System.arraycopy(this.data, 0, totalFwDescriptor, 0, validSize);
        return true;
    }

    /**
     * PID	Word	全F时默认跳过
     * VID	Word	全F时默认跳过
     * 启动地址	Word	此固件实际的启动地址
     * Feature Map	Array	8 Bytes 支持的feature，包含压缩解压缩[TODO]、加解密[TODO]，数字校验、固件完整性等，客户可按照需求选择性支持
     * Resv	Array	12 Bytes
     * CRC	Array	32 Bytes CRC (Cur FW Descriptor)
     */
    public byte[] getCurFWDescriptor(int offset) {
        int len = 64; //  pid + vid + boot_adr + feature_map + rsv + crc
        byte[] d = new byte[len];
        if (data.length < offset + len) {
            OtaLogger.d(String.format("getCurFWDescriptor , dataLen=%d, offset=%d, len=%d", data.length, offset, len));
            return null;
        }
        System.arraycopy(data, offset, d, 0, len);
        return d;
    }

    public byte[] getTotalFwDescriptor() {
        return totalFwDescriptor;
    }

    public boolean nexFirmware() {
        this.index = 0;
        this.binIndex += 1;
        OtaLogger.d("next firmware : binIndex = " + this.binIndex);
        return this.binIndex < this.fwDescriptors.length;
    }

    public void resetIndex(int index) {
        OtaLogger.d(String.format("resetIndex : %d => %d", this.index, index));
        int loss = this.index - index;
        this.sentPuds -= loss;
        this.index = index;
    }

    public boolean resetFirmwareOffset(int firmwareOffset) {
        OtaLogger.d(String.format("resetFirmwareOffset : %d => %d", this.firmwareOffset, firmwareOffset));
        this.firmwareOffset = firmwareOffset;
        int binIdx = getBinIndexByOffset();
        if (binIdx == -1) {
            return false;
        }
        OtaLogger.d("reset bin index to => " + binIdx);
        this.binIndex = binIdx;
        return true;

    }

    private int getBinIndexByOffset() {
        for (int i = 0; i < this.fwDescriptors.length; i++) {
            int binStart = fwDescriptors[i].binStart;
            int binSize = fwDescriptors[i].binSize;
            if (firmwareOffset - binStart >= 0 && firmwareOffset < (binStart + binSize)) {
                return i;
            }
        }
        return -1;
    }

    public byte[] getPdu() {
        FwDescriptors descriptors = this.fwDescriptors[this.binIndex];
        int binStart = descriptors.binStart;
        int binSize = descriptors.binSize;
        int rest = (binSize + binStart) - firmwareOffset;
        if (rest <= 0) {
            OtaLogger.w(String.format("no other packet , firmwareOffset=%d, binStart=%d, binSize=%d", firmwareOffset, binStart, binSize));
            return null;
        }
        int len = Math.min(rest, pduLength);
        byte[] data = ByteBuffer.allocate(4 + len).order(ByteOrder.LITTLE_ENDIAN).putInt(index).put(this.data, this.firmwareOffset, len).array();
        OtaLogger.d(String.format("get fw pdu : index = %d , firmwareOffset = %d  , binIndex = %d , binStart = %d  , binSize = %d , binOffsetMax = %d , len = %d ", index, firmwareOffset, binIndex, binStart, binSize, (binStart + binSize), len));
        this.index += 1;
        this.firmwareOffset += len;
//        this.index += 1;  // for test packet loss
        sentPuds += 1;
//        if (binIndex >= 1 && index >= 8) return null;
        return data;
    }


    public void clear() {
        this.progress = 0;
        this.total = 0;
        this.index = 0;
        this.data = null;
        this.sentPuds = 0;
    }

//    public boolean invalidateProgress() {
//
//        float a = this.sentPuds;
//        float b = this.total;
//        OtaLogger.d("invalidate progress: " + a + " -- " + b);
//        int progress = (int) Math.floor((a / b * 100));
//        progress = Math.min(progress, 100);
//        if (progress <= this.progress)
//            return false;
//
//        this.progress = progress;
//
//        return true;
//    }

    public boolean invalidateProgress() {
        if (this.data == null || this.firmwareOffset == 0){
            return false;
        }

        float a = this.firmwareOffset;
        float b = this.data.length;
        OtaLogger.d("invalidate progress: " + a + " -- " + b);
        int progress = (int) Math.floor((a / b * 100));
        progress = Math.min(progress, 100);
        if (progress <= this.progress)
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

    public static class FwGroup {
        /**
         * Bin count	Word	此文件组内的bin的数量
         * Bin Type	Word	bin的类型，支持客户做自定义格式的解析 01-MCU 02-N22 03-DSP ...
         * Bin Version	Word	bin的版本，与Bin Type组合可以找到唯一的bin地址
         * resv	Word	预留
         */
        public int binCount;
        public int[] binType;
        public int[] binVersion;
        public int rsv;

        public FwGroup() {
        }

        @Override
        public String toString() {
            return "FwGroup{" +
                    "binCount=" + binCount +
                    ", binType=" + java.util.Arrays.toString(binType) +
                    ", binVersion=" + java.util.Arrays.toString(binVersion) +
                    ", rsv=" + rsv +
                    '}';
        }
    }

    /**
     * Bin Type	    Word	Byte0: 当前bin的类型，支持客户做自定义格式的解析 01-MCU 02-N22 03-DSP ...
     * Byte1: 启动类型：Flash启动、RRAM启动、RAM启动、直接跳转运行、保留等；Boot需要解析此参数来决定需要将固件搬运到哪里
     * Byte2-Byte3：resv
     * Bin Version	Word	当前bin的版本，与Bin Type组合可以找到唯一的bin
     * Bin Start	Word	当前bin的偏移地址
     * Bin size	    Word	Cur FW Descriptor + Cur FW DATA + Total CRC
     * resv	        Array	16 Bytes
     */
    public static class FwDescriptors {
        public int binType;
        public int binVersion;
        public int binStart;
        public int binSize;
        public byte[] rsv;

        @Override
        public String toString() {
            return "FwDescriptors{" +
                    "binType=" + binType +
                    ", binVersion=" + binVersion +
                    ", binStart=" + binStart +
                    ", binSize=" + binSize +
                    ", rsv=" + Arrays.bytesToHexString(rsv) +
                    '}';
        }
    }


}
