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

public class VersionResponse {

    public BasicResponse basicResponse;
    // 4 bytes
    public byte[] version;

    private VersionResponse() {
    }

    public static VersionResponse from(BasicResponse basicResponse) {
        VersionResponse rsp = new VersionResponse();
        rsp.basicResponse = basicResponse;
        rsp.version = basicResponse.payload;
        return rsp;
    }

}
