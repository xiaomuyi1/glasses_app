/********************************************************************************************************
 * @file Opcode.java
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

public enum OtaOpcode {
    // 请求类操作码 (APP -> Device)
    OPC_VERSION_REQ((byte) 0x01, "APP->Device", "App sends fw version to device"),
    OPC_PARAM_NEGO_REQ((byte) 0x02, "APP->Device", "APP sends the supported mtu size to device"),
    OPC_BREAK_INFO_REQ((byte) 0x03, "APP->Device", "APP requests breakpoint information"),
    OPC_TOTAL_FW_DESCRIPTOR_NOTIFY((byte) 0x04, "APP->Device", "APP sends total firmware descriptors (no retransmission interaction)"),
    OPC_START_OTA_REQ((byte) 0x05, "APP->Device", "APP sends start OTA request"),
    OPC_CUR_FW_DESCRIPTOR_RSP((byte) 0x06, "APP->Device", "APP starts transmission by sending current firmware descriptor"),
    OPC_CUR_FW_DATA_RSP((byte) 0x07, "APP->Device", "APP sends current firmware data"),
    OPC_OTA_TRANS_END_ACK((byte) 0x08, "APP->Device", "The OTA transmission ends ack"),

    // 响应类操作码 (Device -> APP)
    OPC_VERSION_RSP((byte) 0x41, "Device->APP", "Device sends local version for verification ,0xFFFFFFFF = direct upgrade(verification not needed)"),
    OPC_PARAM_NEGO_RSP((byte) 0x42, "Device->APP", "Device sends supported MTU and handshake interval (0xFFFF = use APP MTU/no handshake)"),
    OPC_BREAK_INFO_RSP((byte) 0x43, "Device->APP", "Device sends last breakpoint info (firmware index + receive offset)"),
    OPC_TOTAL_FW_DESCRIPTOR_RSP((byte) 0x44, "Device->APP", "Device sends descriptor verification result (fails triggers OTA_END)"),
    OPC_START_OTA_RSP((byte) 0x45, "Device->APP", "Device confirms readiness to receive data"),
    OPC_CUR_FW_DESCRIPTOR_REQ((byte) 0x46, "Device->APP", "Device requests current firmware descriptor"),
    OPC_CUR_FW_DATA_REQ((byte) 0x47, "Device->APP", "Device requests data with received packet number"),
    OPC_SYNC_LOSS((byte) 0x48, "Device->APP", "Device reports packet loss due to sequence mismatch"),

    // 通用操作码 (双向)
    OPC_OTA_TRANS_END((byte) 0x81, "Either side", "OTA transmission termination with reason code"),


    OPC_UNKNOWN((byte) 0xFF, "Either side", "OPC_UNKNOWN");

    // 枚举属性
    public final byte code;
    public final String direction;
    public final String description;

    // 枚举构造函数
    OtaOpcode(byte code, String direction, String description) {
        this.code = code;
        this.direction = direction;
        this.description = description;
    }

    // 获取操作码
    public byte getCode() {
        return code;
    }

    // 获取传输方向
    public String getDirection() {
        return direction;
    }

    // 获取功能描述
    public String getDescription() {
        return description;
    }

    // 通过数值查找枚举
    public static OtaOpcode fromCode(byte code) {
        for (OtaOpcode op : values()) {
            if (op.code == code) {
                return op;
            }
        }
        return OPC_UNKNOWN;
    }
}
