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

public class ParamNegoResponse {

    public BasicResponse basicResponse;

    public int mtu;

    public int handShakeInterval;

    private ParamNegoResponse() {
    }

    public static ParamNegoResponse from(BasicResponse basicResponse) {
        ParamNegoResponse rsp = new ParamNegoResponse();
        rsp.basicResponse = basicResponse;
        if (basicResponse.payload.length < 4) {
            return null;
        }

        byte[] payload = basicResponse.payload;
        rsp.mtu = Arrays.bytes2Integer(payload, 0, 2, ByteOrder.LITTLE_ENDIAN);
        rsp.handShakeInterval = Arrays.bytes2Integer(payload, 2, 2, ByteOrder.LITTLE_ENDIAN);
        return rsp;
    }

}
