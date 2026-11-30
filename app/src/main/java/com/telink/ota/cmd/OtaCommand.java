/********************************************************************************************************
 * @file OtaProtocol.java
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
package com.telink.ota.cmd;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class OtaCommand {

    public static final int LEN_WITHOUT_PAYLOAD = 7;

    public static final byte TYPE_OTA = 0x01;

    public static final byte TYPE_KEY = 0x02;

    public byte type = TYPE_OTA;

    public static final byte CHANNEL_UART = 0x01;
    public static final byte CHANNEL_SPP = 0x02;
    public static final byte CHANNEL_ATT = 0x03;
    public static final byte CHANNEL_BLE = 0x04;

    public byte channel = CHANNEL_BLE;

    /**
     * 2 bytes
     * 此笔数据包的总长度（包含数据类型、数据通道和本字段）
     */
    protected short length;

    public byte opcode;

    public static final int SEG_COMPLETE = 0;

    public static final int SEG_START = 1;

    public static final int SEG_CONTINUE = 2;

    public static final int SEG_END = 3;
    /**
     * 分片信息
     * bit[0:1]: 0-完整包 1-开始 2-继续 3-结束，可解析此内容来一帧完整的数据是否已经接收完毕
     * bit[2:15]: 从0开始递增的包序列号，发送方拆包时需要填充
     */
    public short segment;

    public byte[] payload;

    public OtaCommand(byte opcode, short segment, byte[] payload, byte channel) {
        this.opcode = opcode;
        this.segment = segment;
        this.payload = payload;
        this.channel = channel;
    }

    public OtaCommand() {
    }


    public byte getOpcode() {
        return opcode;
    }

    public byte[] getPayload() {
        return payload;
    }

    public byte[] toBytes() {
        this.length = (short) (7 + (payload == null ? 0 : payload.length));
        ByteBuffer buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
                .put(type)
                .put(channel)
                .putShort(length).put(opcode).putShort(segment);
        if (payload != null) {
            buffer.put(payload);
        }
        return buffer.array();
    }
}
