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

public class TotalFWDescriptorsResponse {

    public BasicResponse basicResponse;

    public byte status = -1;


    private TotalFWDescriptorsResponse() {
    }

    public static TotalFWDescriptorsResponse from(BasicResponse basicResponse) {
        TotalFWDescriptorsResponse rsp = new TotalFWDescriptorsResponse();
        rsp.basicResponse = basicResponse;
        if (basicResponse.payload.length < 1) {
            return null;
        }

        byte[] payload = basicResponse.payload;
        rsp.status = payload[0];
        return rsp;
    }

    public boolean isSuccess() {
        return status == 0;
    }

}
