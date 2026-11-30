/********************************************************************************************************
 * @file Arrays.java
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

/**
 * gatt util
 */
public final class GattUtil {

    public static final String[] GATT_PRIORITIES = {
            "Balanced(30-50ms, 0, 20s)", // 0
            "High(11.25-15ms, 0, 20s)", // 1
            "Low Power(100-125ms, 2, 20s)" // 2
    };

    public static String getPriorityDesc(int priority) {
        if (priority > GATT_PRIORITIES.length) return "Unknown Priority";
        return GATT_PRIORITIES[priority];
    }
}
