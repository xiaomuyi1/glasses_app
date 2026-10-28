# 眼镜厂测 Android App

工程位置：`F:\YJY\telink\厂测APP`。

## 已实现

- BLE 扫描显示所有带名称且符合 RSSI 范围的设备，连接参考工程的 UUID：服务 `5450`、写入 `5451`、通知 `5452`、CCCD `2902`。
- Android 12+ 附近设备权限、通知开启、BLE 分包重组和 CRC16-Modbus 校验。
- 进入/退出厂测、查固件版本、SN、MAC、BLE 非信令、电池、充电、G-sensor、温度、NAND、DMIC 两阶段采样、VAD、PPG、马达、喇叭、BioAFE 状态、AFE 佩戴等测试队列。
- 界面采用白底黑字的 3 列方块布局；连接后先点击“进入产测”，再点击单个功能方块测试。方块状态为灰色待机、黄色测试中、绿色通过、红色失败；每项显示日志和响应数据。

## 构建

使用 Android Studio 打开本目录，等待 Gradle 同步后运行 `assembleDebug`。需要 JDK 17、Android SDK 36。生成的 APK 位于 `app/build/outputs/apk/debug/`。

## 协议来源

命令和判定依据来自 `F:\YJY\telink\code\ata_test_tool_V1.07`；BLE UUID 和广播名来自 `F:\YJY\telink\app工具\EOGCollectorApp` 及 `factory_test_integration_guide_1010.md`。


当前实现是第一版厂测基线：PPG、马达、喇叭和 VAD 已能下发命令并按设备回包判定；需要操作员听音、观察亮灯/震动或发声唤醒时，建议在日志显示后按产线 SOP 复核。

