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

import com.telink.ota.util.Arrays;

import java.nio.ByteOrder;

public class BreakpointInfoResponse {

    public BasicResponse basicResponse;

    /**
     * Byte	上次升级中的固件的index
     */
    public int lastBinIndex;

    /**
     * WORD	上次升级中的固件已经接收成功的长度
     */
    public int lastReceiveOffset;

    private BreakpointInfoResponse() {
    }

    public static BreakpointInfoResponse from(BasicResponse basicResponse) {
        BreakpointInfoResponse rsp = new BreakpointInfoResponse();
        rsp.basicResponse = basicResponse;
        if (basicResponse.payload.length < 5) {
            return null;
        }

        byte[] payload = basicResponse.payload;
        rsp.lastBinIndex = basicResponse.payload[0] & 0xFF;
        rsp.lastReceiveOffset = Arrays.bytes2Integer(payload, 1, 4, ByteOrder.LITTLE_ENDIAN);
        return rsp;
    }

}
