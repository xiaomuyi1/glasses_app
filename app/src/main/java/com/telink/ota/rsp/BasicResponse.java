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
package com.telink.ota.rsp;

import com.telink.ota.cmd.OtaCommand;
import com.telink.ota.util.Arrays;
import com.telink.ota.util.OtaLogger;

import java.nio.ByteOrder;

/**
 * ota response has the same struct with ota command
 */
public class BasicResponse extends OtaCommand {

    public BasicResponse(byte type, byte channel, short length, byte opcode, short segment, byte[] payload) {
        this.type = type;
        this.channel = channel;
        this.length = length;
        this.opcode = opcode;
        this.segment = segment;
        this.payload = payload;
    }

    public static BasicResponse fromBytes(byte[] data) {
        if (data.length < 7) return null;
        int offset = 0;
        byte type = data[offset++];
        byte channel = data[offset++];
        int len = Arrays.bytes2Integer(data, offset, 2, ByteOrder.LITTLE_ENDIAN);
        offset += 2;
        if (len != data.length) {
            OtaLogger.e("ota command rsp length error : " + len + " -> " + data.length);
        }
        byte opcode = data[offset++];
        short segment = (short) Arrays.bytes2Integer(data, offset, 2, ByteOrder.LITTLE_ENDIAN);
        offset += 2;
        byte[] payload = null;
        int rest = len - offset;
        if (rest > 0) {
            payload = new byte[rest];
            System.arraycopy(data, offset, payload, 0, rest);
        } else {
            payload = new byte[0];
        }

        return new BasicResponse(type, channel, (short) len, opcode, segment, payload);
    }
}
