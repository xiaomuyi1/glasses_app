# 眼镜厂测 Android App

工程位置：`F:\YJY\telink\厂测APP`。

## 已实现

- BLE 扫描显示所有带名称且符合 RSSI 范围的设备，连接参考工程的 UUID：服务 `5450`、写入 `5451`、通知 `5452`、CCCD `2902`。
- Android 12+ 附近设备权限、通知开启、BLE 分包重组和 CRC16-Modbus 校验。
- 进入/退出厂测、查固件版本、SN、MAC、BLE 非信令、电池、充电、G-sensor、温度、NAND、VAD、PPG、马达、喇叭、BioAFE 状态、AFE 佩戴等测试队列。
- OPS 音频测试：通过 `5450/5451/5452/5454` 服务查询眼镜 `0:/record/` 下的 `.ops` 文件，按 V2.38 固件的 `0x06/0x01`、`0x06/0x02`、`0x06/0x08` 文件协议接收、校验分包并保存到应用音乐目录。眼镜设备直接发送 4 KiB 文件包，APP 只接收 `5454` 数据，不发送文件应答；每个文件从首个数据包到最后一个数据包单独计时，每秒显示一次当前累计平均速率，完成后用“该文件接收字节数 ÷ 该文件接收用时”显示最终平均传输速率。
- Mic 性能测试：选择 Mic1～Mic4，发送 `FF 14 01 MicSel`，等待 200 ms 后播放 `res/raw/mic_tone_1khz_1s_16k_mono.wav`（1 秒、16 kHz、16 bit、单声道，数字峰值 -6.02 dBFS，首尾 5 ms 渐变）。播放结束后继续接收 200 ms。通过 `CMD=FF、KEY=04` 接收直接 PCM 原始数据，展示 PCM 波形并自动判定 PASS/FAIL：RMS 幅度默认要求 -18～-11 dBFS，峰值幅度默认要求 -14～-6 dBFS，主频默认要求 1 kHz ±50 Hz。三个条件都满足才 PASS；三个阈值均可在“参数设置”中调整。数据不足、启动失败或 BLE 断开直接 FAIL。测试真实拾音时，眼镜固件 `XALGO_FACTORY_MIC_PCM_TEST_TONE` 必须为 `0` 并已烧录。App 不修改系统播放音量；原扫频 WAV 保留。
- 界面采用白底黑字的 3 列方块布局；连接后先点击“进入产测”，再点击单个功能方块测试。方块状态为灰色待机、黄色测试中、绿色通过、红色失败；每项显示日志和响应数据。

- Mic 波形查看：左侧按 Audacity 风格显示归一化刻度 `+1.0、+0.5、0、-0.5、-1.0`；`±1.0` 对应 16 bit PCM 满量程（约 0 dBFS）。默认全览，支持单指左右拖动和双指捏合缩放，底部显示毫秒时间刻度。缩小时绘制各像素区间的最大/最小值，显示范围包含末尾采样点。

- OTA 升级：功能方块“OTA升级”打开 Telink Boot OTA 页面，选择带完整 Telink OTA 描述头的 `.bin` 固件后，通过 OTA 专用 BLE 服务 `00010203-0405-0607-0809-0a0b0c0d1913` / 特征 `00010203-0405-0607-0809-0a0b0c0d2b15` 执行版本查询、MTU 协商、断点续传、分包校验和进度显示。升级前需先扫描并选中目标眼镜；固件必须由项目固件工具生成 OTA 镜像。

## 构建

使用 Android Studio 打开本目录，等待 Gradle 同步后运行 `assembleDebug`。需要 JDK 17、Android SDK 36。生成的 APK 位于 `app/build/outputs/apk/debug/`。

## 协议来源

命令和判定依据来自 `F:\YJY\telink\code\ata_test_tool_V1.07`；BLE UUID 和广播名来自 `F:\YJY\telink\app工具\EOGCollectorApp` 及 `factory_test_integration_guide_1010.md`。


当前实现是第一版厂测基线：PPG、马达、喇叭和 VAD 已能下发命令并按设备回包判定；需要操作员听音、观察亮灯/震动或发声唤醒时，建议在日志显示后按产线 SOP 复核。

OPS 测试入口位于功能方块“OPS音频”。选择文件后开始传输；V2.38 固件在成功发送完成后会删除眼镜端源文件，测试前请确认这是预期行为。

“会议纪要”入口用于实时播放。点击后 APP 发送 `CMD_SET (0x02)` 的 `key=0x08, mode=5`，眼镜通过 `5453` 实时推送 `[OpusLen LE:2][Opus 数据]`，APP 使用 Android `MediaCodec` 解码为 16 kHz 单声道 PCM，再通过 `AudioTrack` 播放；再次点击发送 `mode=7` 停止。

