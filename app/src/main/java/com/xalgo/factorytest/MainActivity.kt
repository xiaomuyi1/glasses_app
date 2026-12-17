package com.xalgo.factorytest

import android.Manifest
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.MediaPlayer
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.*
import android.app.Activity
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.io.FileInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import java.util.Locale
import java.util.Calendar

class MainActivity : Activity(), BleTransport.Listener {
    private companion object {
        // Soft translucent red glass used for all failed test tiles.
        const val FAIL_TILE_COLOR: Int = 0xD9E8B8C1.toInt()
        // AFE 佩戴只展示最终结果：绿=通过，红=失败。
        const val AFE_PASS_TILE_COLOR: Int = 0xFF81C784.toInt()
        const val AFE_FAIL_TILE_COLOR: Int = 0xFFE57373.toInt()
        const val AFE_PASS_TEXT_COLOR: Int = 0xFF1B5E20.toInt()
        const val AFE_FAIL_TEXT_COLOR: Int = 0xFFB71C1C.toInt()
        // Picker request code for “翻译模式 → 选择 WAV 替换播放”.
        const val REQ_TRANSLATION_WAV: Int = 0x7A31
    }
    private lateinit var ble: BleTransport
    private lateinit var status: TextView
    private lateinit var connectedDevice: TextView
    private var devices: LinearLayout? = null
    private var scanDialog: AlertDialog? = null
    private var scanStatus: TextView? = null
    private var selectedDevice: BleTransport.Device? = null
    private var connectingAddress: String? = null
    private lateinit var log: TextView
    private lateinit var result: TextView
    private val checks = LinkedHashMap<String, CheckBox>()
    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<TestStep>()
    private var current: TestStep? = null
    private var testing = false
    private var afeSingleRun = false
    private var connected = false
    private var rssiMin = -120
    private var rssiMax = 0
    private var deviceNameFilter = ""
    private var factoryMode = false
    private var activeTile = ""
    private var volumeQueryPending = false
    private var volumeSetPending = false
    private var volumePendingCtrl = -1
    private var volumeCurrentLevel = 0
    private var volumeDialog: AlertDialog? = null
    private var volumeLevelLabel: TextView? = null
    private var volumeLevelBars: Array<TextView>? = null
    private var speakerStage = 0 // 1: waiting for left confirmation, 2: waiting for right confirmation
    private var speakerDialog: AlertDialog? = null
    private var ledDialog: AlertDialog? = null
    private var batteryDialog: AlertDialog? = null
    private var chargeDialog: AlertDialog? = null
    private var dmicEnergyDialog: AlertDialog? = null
    private var dmicEnergyContent: LinearLayout? = null
    private var dmicQuietEnergy: Pair<Boolean, String>? = null
    private var dmicStandardEnergy: Pair<Boolean, String>? = null
    private var dmicQuietValues: List<Int>? = null
    private var dmicStandardValues: List<Int>? = null
    private var electrodeNoiseDialog: AlertDialog? = null
    private var electrodeNoiseActive = false
    private var electrodeNoiseStartedAt = 0L
    private var electrodeNoiseLastQueryAt = -2000L
    private var electrodeNoiseQueryInFlight = false
    private var electrodeNoisePromptShown = false
    private val electrodeNoiseSeen = BooleanArray(3)
    private var electrodeNoisePassed = false
    private var electrodeWaveViews: Array<BioWaveformView>? = null
    private var electrodeLabels: Array<TextView>? = null
    private var electrodePanelStatus: TextView? = null
    private val tiles = LinkedHashMap<String, TextView>()
    private var batteryMin = 0
    private var batteryMax = 5000
    private var accXMin = -8192
    private var accXMax = 9000
    private var accYMin = -8192
    private var accYMax = 9000
    private var accZMin = -8192
    private var accZMax = 9000
    private var expectedVersion = "1.00.01"
    private data class OpsFile(val path: String, val size: Long)
    private val opsFiles = ArrayList<OpsFile>()
    private var opsDialog: AlertDialog? = null
    private var opsList: LinearLayout? = null
    private var opsStatus: TextView? = null
    private var opsReceiving = false
    private var opsPath = ""
    private var opsName = ""
    private var opsExpected = 0L
    private var opsReceived = 0L
    private var opsNextIndex = 1
    private var opsSearchPage = 1
    private var opsSearchTotal = 0
    private var opsTempFile: File? = null
    private var opsOutput: FileOutputStream? = null
    private var opsStartedAtMs = 0L
    private var meetingDialogMode = false
    private var meetingPlaybackRequested = false
    private var meetingPlaying = false
    private var meetingLive = false
    private var meetingBlePackets = 0L
    private var meetingBleBytes = 0L
    private var meetingOpusFrames = 0L
    private var meetingPlayer: MeetingOpusPlayer? = null
    private var opusRecorder: OpusFrameRecorder? = null
    private var translationSender: TranslationOpusSender? = null
    private var translationMode = false
    private var translationReturnLive = false
    private var translationLiveTranslate = false
    private var chineseAsr: ChineseAsr? = null
    private val liveUtterances = ArrayDeque<String>()
    private var liveTranslateBusy = false
    private val livePcmLock = Any()
    private var livePcmBuffer = ByteArray(0)
    private var liveLastText = ""
    private var liveLastTextAt = 0L
    private val liveResumeListening = Runnable { resumeLiveListening() }
    private var translationStarting = false
    // Default is the bundled music_1.wav frame bundle; the operator can swap
    // in any WAV without rebuilding the APK.
    private var translationTrack: TranslationTrack = TranslationAudio.builtin()
    private var translationWavConverting = false
    private var translationPreparing = false
    private var translationPrepId = 0
    private var translationEncodeId = 0
    private var englishTts: EnglishTts? = null
    private val translationStartRunnable = Runnable {
        if (!translationMode || !connected) return@Runnable
        translationStarting = false
        result.text = "翻译模式：开始发送 Opus…"
        if (translationSender?.start() != true) {
            translationMode = false
            closeOpusRecorder()
            setTile("翻译模式", FAIL_TILE_COLOR)
        }
    }
    private val meetingOpusParser = MeetingOpusParser({ packet ->
        meetingOpusFrames++
        opusRecorder?.appendFrame(packet)
        meetingPlayer?.push(packet)
        if (meetingOpusFrames == 1L || meetingOpusFrames % 20L == 0L) {
            val label = when {
                translationLiveTranslate -> "实时中译英"
                translationReturnLive -> "翻译模式回传"
                else -> "会议纪要"
            }
            if (!translationLiveTranslate) {
                result.text = "${label}播放中：已收 ${meetingOpusFrames} 帧 / ${meetingBleBytes} B"
            }
            if (!translationLiveTranslate || meetingOpusFrames == 1L || meetingOpusFrames % 200L == 0L) {
                append("$label 5453 Opus 帧 ${meetingOpusFrames}，长度 ${packet.size} B，累计 ${meetingBlePackets} 包 / ${meetingBleBytes} B")
            }
        }
    }, { headerLen ->
        val logHeader = if (translationLiveTranslate) meetingOpusFrames == 0L else meetingOpusFrames == 0L || meetingOpusFrames % 100L == 0L
        if (logHeader) append("5453 识别到 ${headerLen} 字节 Opus 头")
    })
    private val meetingNoDataTimeout = Runnable {
        if (meetingLive && meetingBlePackets == 0L) {
            append("会议纪要：启动后 3 秒仍未收到 5453 数据流，请检查眼镜固件是否已烧录实时推流版本")
            result.text = "会议纪要：未收到 5453 数据"
        }
    }
    private val translationReturnNoDataTimeout = Runnable {
        if ((translationReturnLive || translationLiveTranslate) && meetingBlePackets == 0L) {
            val label = if (translationLiveTranslate) "实时中译英" else "翻译模式回传"
            append("$label：启动后 3 秒仍未收到 5453 数据流，请检查眼镜固件是否在翻译模式下回传录音")
            result.text = "$label：未收到录音数据"
        }
    }
    private var meetingAwaitingAck = false
    private var meetingInput: FileInputStream? = null
    private var meetingFile: File? = null
    private var meetingFrames = 0
    private val opsTimeout = Runnable { if (opsReceiving) finishOps(false, "OPS 文件传输超时") }
    private val opsSpeedTicker = object : Runnable {
        override fun run() {
            if (!opsReceiving || opsStartedAtMs == 0L) return
            updateOpsSpeed(showLog = true)
            handler.postDelayed(this, 1000L)
        }
    }
    private val opsPacketSize = 4 * 1024
    private val opsMaxPayload = opsPacketSize - 8 - 2 // packet header + CRC16
    private var dmicQuietMin = 1000
    private var dmicQuietMax = 2147483647
    private var dmicStandardMin = 1000
    private var dmicStandardMax = 2147483647
    private var micAmpMinDb = -18.0
    private var micAmpMaxDb = -11.0
    private var micPeakMinDb = -14.0
    private var micPeakMaxDb = -6.0
    private var micFreqToleranceHz = 50.0
    private val micToneTargetHz = 1000.0
    private var micPerfActive = false
    private var micPerfAwaitingAck = false
    private var micPerfCapturing = false
    private var micPerfTailCapturing = false
    private var micPerfMic = 0
    private var micPerfStartedAt = 0L
    private var micPerfFrames = 0
    private val micPerfPcm = ByteArrayOutputStream()
    private val micPerfParser = MicRawPcmParser { bytes -> onMicPcmData(bytes) }
    private var micPerfPlayer: MediaPlayer? = null
    private var micPerfDialog: AlertDialog? = null
    private var micPerfStatus: TextView? = null
    private var micPerfOutcome: TextView? = null
    private var micPerfWave: MicPerformanceView? = null
    private var micPerfWaveOverlay: MicWaveFixedOverlay? = null
    private val micPerfFinish = Runnable { if (micPerfActive && !micPerfAwaitingAck) completeMicPerformance() }
    private val micPerfStart = Runnable { startMicTonePlayback() }
    private val micPerfPlaybackTimeout = Runnable { if (micPerfActive) finishMicPerformance(false, "1 kHz 测试音播放超时") }
    private data class TestStep(
        val name: String,
        val cmd: ByteArray,
        val expectCmd: Int,
        val expectKey: Int,
        val timeout: Long = 3000,
        val check: (FactoryProtocol.Parsed) -> Pair<Boolean,String>,
        val afterResponseDelayMs: Long = 0,
        val beforeWriteDelayMs: Long = 0
    )
    private fun dp(v:Int)= (v*resources.displayMetrics.density).toInt()
    private fun tv(text:String,size:Float=14f)=TextView(this).apply{this.text=text;setTextSize(size);setPadding(dp(8),dp(5),dp(8),dp(5))}
    private fun button(text:String, on:()->Unit)=Button(this).apply{this.text=text;setOnClickListener{on()}}
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val preferences = getSharedPreferences("scan_filter", MODE_PRIVATE)
        rssiMin = preferences.getInt("rssi_min", -120).coerceIn(-120, 0)
        rssiMax = 0
        // Versioned keys ensure a previously saved broad -60..0 dBFS range
        // does not silently remain after the factory baseline is tightened.
        micAmpMinDb = preferences.getString("mic_amp_min_db_v4", "-18")?.toDoubleOrNull() ?: -18.0
        micAmpMaxDb = preferences.getString("mic_amp_max_db_v4", "-11")?.toDoubleOrNull() ?: -11.0
        micPeakMinDb = preferences.getString("mic_peak_min_db_v3", "-14")?.toDoubleOrNull() ?: -14.0
        micPeakMaxDb = preferences.getString("mic_peak_max_db_v2", "-6")?.toDoubleOrNull() ?: -6.0
        // Use a new preference key so an older saved ±150 Hz setting cannot
        // silently keep the factory limit at the previous value.
        micFreqToleranceHz = preferences.getString("mic_freq_tolerance_hz_v2", "50")?.toDoubleOrNull()
            ?.coerceIn(10.0, 1000.0) ?: 50.0
        deviceNameFilter = preferences.getString("device_name", "").orEmpty()
        restoreTranslationTrack(preferences)
        buildUi()
        ble = BleTransport(this, this)
        ble.setRssiRange(rssiMin, rssiMax)
        ble.setNameFilter(deviceNameFilter)
        requestBlePermissions()
    }
    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            // Light transparent-glass blue background, matching the reference
            // UI while keeping all text and controls high-contrast.
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFF5FBFF.toInt(), 0xFFE4F5FB.toInt(), 0xFFDDEBFA.toInt())
            )
        }
        root.addView(tv("眼镜厂测", 22f).apply { setTextColor(Color.BLACK); gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(4)) })
        status = tv("未连接", 13f).apply { setTextColor(Color.BLACK); gravity = Gravity.CENTER }
        root.addView(status)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("扫描 BLE") { showScanDialog() }, LinearLayout.LayoutParams(0, dp(42), 1f))
        actions.addView(button("断开") { ble.disconnect(); factoryMode = false }, LinearLayout.LayoutParams(0, dp(42), 1f))
        root.addView(actions)
        connectedDevice = tv("", 13f).apply {
            setTextColor(0xFF1B5E20.toInt())
            background = tileBackground(0xFFC8E6C9.toInt())
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        root.addView(connectedDevice, LinearLayout.LayoutParams(-1, -2))

        val pageOneNames = listOf(
            "产测", "固件版本", "蓝牙 MAC", "LED", "电池", "充电", "G-sensor", "NAND",
            "VAD", "mic能量", "Mic性能", "喇叭", "BioAFE", "电极噪声", "翻译模式",
            "AFE 佩戴", "音量", "重启", "关机", "OTA升级"
        )
        val pageTwoNames = listOf("设置时间", "工作状态", "OPS音频", "会议纪要", "恢复出厂")
        val pageOne = makeTilePage(pageOneNames)
        val pageTwo = makeTilePage(pageTwoNames)
        val pageHolder = FrameLayout(this)
        pageHolder.addView(pageOne, FrameLayout.LayoutParams(-1, -1))
        pageHolder.addView(pageTwo, FrameLayout.LayoutParams(-1, -1))
        pageTwo.visibility = View.GONE
        val pageOneButton = button("第一页 · 测试") {}
        val pageTwoButton = button("第二页 · 工具") {}
        fun selectPage(secondPage: Boolean) {
            pageOne.visibility = if (secondPage) View.GONE else View.VISIBLE
            pageTwo.visibility = if (secondPage) View.VISIBLE else View.GONE
            pageOneButton.background = tileBackground(if (secondPage) 0xB8FFFFFF.toInt() else 0xFFB3E5FC.toInt())
            pageTwoButton.background = tileBackground(if (secondPage) 0xFFB3E5FC.toInt() else 0xB8FFFFFF.toInt())
            pageOneButton.isSelected = !secondPage
            pageTwoButton.isSelected = secondPage
        }
        pageOneButton.setTextColor(Color.BLACK)
        pageTwoButton.setTextColor(Color.BLACK)
        pageOneButton.textSize = 11f
        pageTwoButton.textSize = 11f
        pageOneButton.setOnClickListener { selectPage(false) }
        pageTwoButton.setOnClickListener { selectPage(true) }
        selectPage(false)
        // Share the existing parameter row so paging does not reduce the height
        // available to the original 4-column test grid.
        val navigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        navigation.addView(
            button("参数设置") { showParameterDialog() },
            LinearLayout.LayoutParams(0, dp(44), 1.2f)
        )
        navigation.addView(pageOneButton, LinearLayout.LayoutParams(0, dp(36), 0.9f))
        navigation.addView(pageTwoButton, LinearLayout.LayoutParams(0, dp(36), 0.9f))
        root.addView(navigation, LinearLayout.LayoutParams(-1, dp(44)))
        root.addView(pageHolder, LinearLayout.LayoutParams(-1, 0, 1f))
        result = tv("待机", 17f).apply { setTextColor(Color.BLACK); gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)) }
        root.addView(result)
        log = tv("", 11f).apply { setTextColor(Color.DKGRAY); setTextIsSelectable(true) }
        root.addView(ScrollView(this).apply { addView(log) }, LinearLayout.LayoutParams(-1, dp(138)))
        setContentView(root)
    }
    private fun makeTilePage(names: List<String>): ScrollView {
        val grid = GridLayout(this).apply {
            columnCount = 4
            rowCount = (names.size + 3) / 4
            useDefaultMargins = true
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        names.forEach { name ->
            val tile = TextView(this).apply {
                text = if (name == "产测") "进入产测" else name
                textSize = 13f
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                isClickable = true
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = tileBackground(0xB8FFFFFF.toInt())
                setOnClickListener { onTileClicked(name) }
            }
            tiles[name] = tile
            grid.addView(tile, GridLayout.LayoutParams().apply {
                width = 0
                height = dp(58)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(2), dp(2), dp(2), dp(2))
            })
        }
        return ScrollView(this).apply { addView(grid) }
    }
    private fun showScanDialog() {
        if (scanDialog?.isShowing == true) return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFF5FBFF.toInt(), 0xFFE4F5FB.toInt())
            )
        }
        addNameFilterControl(box)
        addRssiControls(box)
        scanStatus = tv("正在扫描有名称的 BLE 设备…", 13f).apply { setTextColor(Color.BLACK) }
        box.addView(scanStatus)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        devices = list
        val listHeight = minOf(dp(260), (resources.displayMetrics.heightPixels * 0.35f).toInt())
        box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, listHeight))
        val dialog = AlertDialog.Builder(this)
            .setTitle("扫描 BLE 设备")
            .setView(box)
            .setPositiveButton("重新扫描", null)
            .setNegativeButton("关闭", null)
            .create()
        scanDialog = dialog
        dialog.setOnDismissListener {
            scanDialog = null
            scanStatus = null
            devices = null
            connectingAddress = null
            ble.stopScan()
        }
        dialog.show()
        // Keep the dialog surface visible so the bottom action buttons remain
        // visible, while removing the old heavy outer border.
        dialog.window?.setBackgroundDrawable(
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFF5FBFF.toInt(), 0xFFE4F5FB.toInt())
            ).apply { cornerRadius = dp(12).toFloat() }
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            setTextColor(Color.BLACK)
            setOnClickListener { ble.scan() }
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Color.BLACK)
        ble.scan()
    }
    private fun addNameFilterControl(root: LinearLayout) {
        root.addView(tv("蓝牙名称过滤（支持部分匹配，留空显示全部）", 11f).apply {
            setTextColor(Color.BLACK); setPadding(dp(8), 0, dp(8), 0)
        })
        val input = EditText(this).apply {
            setText(deviceNameFilter)
            hint = "例如：MUSEVE 或 G09"
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            textSize = 14f
            setSingleLine(true)
            setSelectAllOnFocus(false)
        }
        root.addView(input, LinearLayout.LayoutParams(-1, dp(46)))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                deviceNameFilter = s?.toString().orEmpty().trim()
                ble.setNameFilter(deviceNameFilter)
                getSharedPreferences("scan_filter", MODE_PRIVATE).edit()
                    .putString("device_name", deviceNameFilter).apply()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }
    private fun addRssiControls(root: LinearLayout) {
        root.addView(tv("RSSI 筛选（dBm，越接近 0 信号越强）", 11f).apply {
            setTextColor(Color.BLACK); setPadding(dp(8), 0, dp(8), 0)
        })
        val valueLabel = tv("", 13f).apply { setTextColor(Color.BLACK); gravity = Gravity.CENTER_VERTICAL }
        val slider = SeekBar(this).apply {
            max = 120
            progress = rssiMin + 120
            contentDescription = "RSSI 最低信号强度"
        }
        fun updateLabel() { valueLabel.text = "RSSI  ${rssiMin} dBm以上" }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(valueLabel, LinearLayout.LayoutParams(dp(108), dp(42)))
            addView(slider, LinearLayout.LayoutParams(0, dp(42), 1f))
        })
        updateLabel()
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                rssiMin = (progress - 120).coerceIn(-120, 0)
                updateLabel()
                ble.setRssiRange(rssiMin, 0)
                getSharedPreferences("scan_filter", MODE_PRIVATE).edit()
                    .putInt("rssi_min", rssiMin).putInt("rssi_max", 0).apply()
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }
    private fun startOtaActivity() {
        if (testing || micPerfActive) {
            error("请先结束当前测试")
            return
        }
        val device = selectedDevice
        if (device == null) {
            error("请先扫描并选择眼镜")
            return
        }
        startActivity(Intent(this, TelinkOtaActivity::class.java).apply {
            putExtra(TelinkOtaActivity.EXTRA_DEVICE_ADDRESS, device.address)
            putExtra(TelinkOtaActivity.EXTRA_DEVICE_NAME, device.name)
        })
    }
    private fun showParameterDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(4)) }
        val fields = LinkedHashMap<String, EditText>()
        fun row(label: String, value: String) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(this).apply { text = label; setTextColor(Color.BLACK); textSize = 13f }, LinearLayout.LayoutParams(dp(150), dp(44)))
            val e = EditText(this).apply { setText(value); setTextColor(Color.BLACK); textSize = 14f; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; setSelectAllOnFocus(true) }
            fields[label] = e; r.addView(e, LinearLayout.LayoutParams(0, dp(44), 1f)); box.addView(r)
        }
        row("电压下限 (mV)", batteryMin.toString()); row("电压上限 (mV)", batteryMax.toString())
        row("ACC X 下限", accXMin.toString()); row("ACC X 上限", accXMax.toString())
        row("ACC Y 下限", accYMin.toString()); row("ACC Y 上限", accYMax.toString())
        row("ACC Z 下限", accZMin.toString()); row("ACC Z 上限", accZMax.toString())
        row("固件版本号", expectedVersion)
        row("mic能量 静音下限", dmicQuietMin.toString()); row("mic能量 静音上限", dmicQuietMax.toString())
        row("mic能量 标准声音下限", dmicStandardMin.toString()); row("mic能量 标准声音上限", dmicStandardMax.toString())
        row("Mic幅度下限 dBFS", micAmpMinDb.toString()); row("Mic幅度上限 dBFS", micAmpMaxDb.toString())
        row("Mic峰值下限 dBFS", micPeakMinDb.toString()); row("Mic峰值上限 dBFS", micPeakMaxDb.toString())
        row("Mic定频频率容差 Hz", micFreqToleranceHz.toString())
        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this).setTitle("测试参数").setView(scroll).setNegativeButton("取消", null).setPositiveButton("保存") { _, _ ->
            fun text(k: String) = fields[k]?.text?.toString()?.trim().orEmpty()
            fun int(k: String, old: Int) = text(k).toIntOrNull() ?: old
            batteryMin = int("电压下限 (mV)", batteryMin); batteryMax = int("电压上限 (mV)", batteryMax)
            accXMin = int("ACC X 下限", accXMin); accXMax = int("ACC X 上限", accXMax)
            accYMin = int("ACC Y 下限", accYMin); accYMax = int("ACC Y 上限", accYMax)
            accZMin = int("ACC Z 下限", accZMin); accZMax = int("ACC Z 上限", accZMax)
            expectedVersion = text("固件版本号").ifBlank { expectedVersion }
            dmicQuietMin = int("mic能量 静音下限", dmicQuietMin); dmicQuietMax = int("mic能量 静音上限", dmicQuietMax)
            dmicStandardMin = int("mic能量 标准声音下限", dmicStandardMin); dmicStandardMax = int("mic能量 标准声音上限", dmicStandardMax)
            micAmpMinDb = text("Mic幅度下限 dBFS").toDoubleOrNull() ?: micAmpMinDb
            micAmpMaxDb = text("Mic幅度上限 dBFS").toDoubleOrNull() ?: micAmpMaxDb
            micPeakMinDb = text("Mic峰值下限 dBFS").toDoubleOrNull() ?: micPeakMinDb
            micPeakMaxDb = text("Mic峰值上限 dBFS").toDoubleOrNull() ?: micPeakMaxDb
            micFreqToleranceHz = (text("Mic定频频率容差 Hz").toDoubleOrNull() ?: micFreqToleranceHz)
                .coerceIn(10.0, 1000.0)
            getSharedPreferences("scan_filter", MODE_PRIVATE).edit()
                .putString("mic_amp_min_db_v4", micAmpMinDb.toString())
                .putString("mic_amp_max_db_v4", micAmpMaxDb.toString())
                .putString("mic_peak_min_db_v3", micPeakMinDb.toString())
                .putString("mic_peak_max_db_v2", micPeakMaxDb.toString())
                .putString("mic_freq_tolerance_hz_v2", micFreqToleranceHz.toString()).apply()
            append("测试参数已保存")
        }.show()
    }
    private fun tileBackground(color: Int) = GradientDrawable().apply {
        setColor(color)
        setStroke(dp(1), 0xFF78AFC7.toInt())
        cornerRadius = dp(6).toFloat()
    }
    private fun setTile(name: String, state: Int) { runOnUiThread { tiles[name]?.background = tileBackground(state) } }
    private fun setFactoryTile(state: Int = 0xFFF2F2F2.toInt()) {
        runOnUiThread {
            tiles["产测"]?.apply {
                text = if (factoryMode) "退出产测" else "进入产测"
                background = tileBackground(state)
            }
        }
    }
    private fun resetTestTilesForReconnect() {
        if (micPerfActive) finishMicPerformance(false, "BLE 已断开")
        micPerfDialog?.dismiss()
        micPerfDialog = null
        micPerfStatus = null
        micPerfWave = null
        dmicEnergyDialog?.dismiss()
        dmicEnergyDialog = null
        dmicEnergyContent = null
        dmicQuietEnergy = null
        dmicStandardEnergy = null
        dmicQuietValues = null
        dmicStandardValues = null
        handler.removeCallbacksAndMessages(null)
        testing = false
        factoryMode = false
        current = null
        queue.clear()
        electrodeNoiseActive = false
        electrodeNoiseQueryInFlight = false
        electrodeNoisePromptShown = false
        java.util.Arrays.fill(electrodeNoiseSeen, false)
        electrodeNoisePassed = false
        speakerStage = 0
        activeTile = ""
        speakerDialog?.dismiss()
        speakerDialog = null
        ledDialog?.dismiss()
        ledDialog = null
        batteryDialog?.dismiss()
        batteryDialog = null
        chargeDialog?.dismiss()
        chargeDialog = null
        electrodeNoiseDialog?.dismiss()
        electrodeNoiseDialog = null
        electrodeWaveViews = null
        electrodeLabels = null
        electrodePanelStatus = null
        tiles.forEach { (name, tile) ->
            tile.background = tileBackground(0xFFF2F2F2.toInt())
            if (name == "产测") tile.text = "进入产测"
        }
        result.text = "待机"
    }
    private fun onTileClicked(name: String) {
        if (name == "OTA升级") {
            startOtaActivity()
            return
        }
        if (testing) return
        if (name == "OPS音频") { showOpsDialog(); return }
        if (name == "会议纪要") {
            if (meetingLive) stopMeetingLive("用户停止会议纪要播放") else startMeetingLive()
            return
        }
        if (name == "翻译模式") {
            when {
                translationMode || translationReturnLive || translationLiveTranslate -> stopTranslationMode("用户停止翻译模式")
                translationPreparing || translationWavConverting -> cancelTranslationPrep("已取消音频准备")
                else -> showTranslationModeDialog()
            }
            return
        }
        if (name == "产测") { if (factoryMode) exitFactoryMode() else enterFactoryMode(); return }
        if (name == "恢复出厂") { confirmRestoreFactory(); return }
        if (name == "设置时间") { showSetTimeDialog(); return }
        if (name == "音量") { startVolumeControl(); return }
        if (!factoryMode && name != "工作状态" && name != "音量" && name != "重启" && name != "关机") {
            Toast.makeText(this, "请先点击进入产测", Toast.LENGTH_SHORT).show()
            return
        }
        if (testing) return
        if (name == "喇叭") { startSpeakerTest(); return }
        if (name == "LED") { startLedTest(); return }
        if (name == "mic能量") { startDmicTest(); return }
        if (name == "Mic性能") { startMicPerformanceTest(); return }
        if (name == "电极噪声") { startElectrodeNoiseTest(); return }
        if (name == "AFE 佩戴") { startAfeWearTest(); return }
        val step = tileStep(name) ?: return
        activeTile = name; setTile(name, 0xFFFFE082.toInt()); testing = true; current = step
        result.setTextColor(Color.BLACK); result.text = "测试中：$name"
        append("TX $name: ${FactoryProtocol.hex(step.cmd)}")
        if (name == "重启" || name == "关机" || name == "恢复出厂") {
            if (ble.send(step.cmd)) finishStep(true, "${name}指令已发送")
            else finishStep(false, "BLE 写入失败")
            return
        }
        if (!ble.send(step.cmd)) finishStep(false, "BLE 写入失败")
        else handler.postDelayed({ if (testing && current === step) finishStep(false, "等待响应超时") }, step.timeout)
    }

    /** 单项 AFE 佩戴检测：开流预热后执行 0xFF/0x0A Mode=3，默认 EL1+EL2+RLD。 */
    private fun startAfeWearTest() {
        if (!connected || !factoryMode || testing) return
        queue.clear()
        queue.add(step("启动 AFE 佩戴检测", FactoryProtocol.streamStart(), 0x05, 0x02) {
            true to "已启动，等待导通检测"
        })
        queue.add(afeWearStep())
        queue.add(step("停止 AFE 佩戴检测", FactoryProtocol.streamStop(), 0x05, 0x02) {
            true to "已停止"
        })
        afeSingleRun = true
        activeTile = "AFE 佩戴"
        setTile(activeTile, 0xFFFFE082.toInt())
        testing = true
        result.setTextColor(Color.BLACK)
        result.text = "测试中：AFE 佩戴"
        nextStep()
    }
    private fun confirmRestoreFactory() {
        AlertDialog.Builder(this)
            .setTitle("恢复出厂")
            .setMessage("将删除设备的绑定信息、设置和测试数据，确定继续吗？")
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ -> sendRestoreFactory() }
            .show()
    }
    private fun showSetTimeDialog() {
        val now = Calendar.getInstance()
        val fields = LinkedHashMap<String, EditText>()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        fun row(label: String, value: String) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            line.addView(TextView(this).apply { text = label; setTextColor(Color.BLACK); textSize = 13f }, LinearLayout.LayoutParams(dp(90), dp(44)))
            val input = EditText(this).apply {
                setText(value); setTextColor(Color.BLACK); textSize = 14f; setSelectAllOnFocus(true); isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            }
            fields[label] = input
            line.addView(input, LinearLayout.LayoutParams(0, dp(44), 1f))
            box.addView(line)
        }
        val zoneQuarterHours = (java.util.TimeZone.getDefault().getOffset(now.timeInMillis) / (15 * 60 * 1000))
        row("年 (2000+)", now.get(Calendar.YEAR).toString())
        row("月 (1-12)", (now.get(Calendar.MONTH) + 1).toString())
        row("日 (1-31)", now.get(Calendar.DAY_OF_MONTH).toString())
        row("时 (0-23)", now.get(Calendar.HOUR_OF_DAY).toString())
        row("分 (0-59)", now.get(Calendar.MINUTE).toString())
        row("秒 (0-59)", now.get(Calendar.SECOND).toString())
        row("时区 (-48..48)", zoneQuarterHours.toString())
        AlertDialog.Builder(this)
            .setTitle("设置时间")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("取消", null)
            .setPositiveButton("发送", null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        fun value(label: String) = fields[label]?.text?.toString()?.trim()?.toIntOrNull()
                        val year = value("年 (2000+)")
                        val month = value("月 (1-12)")
                        val day = value("日 (1-31)")
                        val hour = value("时 (0-23)")
                        val minute = value("分 (0-59)")
                        val second = value("秒 (0-59)")
                        val zone = value("时区 (-48..48)")
                        if (year == null || month == null || day == null || hour == null || minute == null || second == null || zone == null ||
                            year < 2000 || month !in 1..12 || hour !in 0..23 || minute !in 0..59 || second !in 0..59 || zone !in -48..48) {
                            Toast.makeText(this, "请检查时间范围", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        val calendar = Calendar.getInstance().apply {
                            isLenient = false
                            set(year, month - 1, day, hour, minute, second)
                        }
                        try {
                            calendar.timeInMillis
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(this, "日期无效，请检查年月日", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        sendSetTime(year, month, day, hour, minute, second, calendar.get(Calendar.DAY_OF_WEEK) - 1, zone)
                        dialog.dismiss()
                    }
                }
            }.show()
    }

    private fun startVolumeControl() {
        if (!connected) { error("请先扫描并连接眼镜"); return }
        if (volumeQueryPending || volumeSetPending || volumeDialog?.isShowing == true) return
        activeTile = "音量"
        setTile("音量", 0xFFFFE082.toInt())
        result.text = "音量：正在获取当前等级…"
        append("TX 获取音量：CMD=03 KEY=03")
        volumeQueryPending = true
        if (!ble.send(FactoryProtocol.getMusicVolume())) {
            volumeQueryPending = false
            setTile("音量", FAIL_TILE_COLOR)
            result.text = "音量：获取失败"
            append("音量获取 BLE 写入失败")
        }
    }

    private fun showVolumeControlDialog(level: Int) {
        volumeCurrentLevel = level
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(4))
            addView(tv("当前音量等级：$level（范围 1～10）", 15f).apply {
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                volumeLevelLabel = this
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("音量控制")
            .setView(box)
            .setPositiveButton("关闭") { _, _ ->
                setTile("音量", 0xFFC8E6C9.toInt())
                result.text = "音量：当前等级 $volumeCurrentLevel"
            }
            .create()
        volumeDialog = dialog
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            volumeDialog = null
            volumeLevelLabel = null
            volumeLevelBars = null
            volumePendingCtrl = -1
            volumeSetPending = false
        }

        fun sendVolumeChange(ctrl: Int) {
            volumeSetPending = true
            volumePendingCtrl = ctrl
            result.text = "音量：正在${if (ctrl == 0) "降低" else "增加"}…"
            append("TX 设置音量：CMD=02 KEY=03 Ctrl=$ctrl（当前等级 $level）")
            if (!ble.send(FactoryProtocol.setMusicVolume(ctrl))) {
                volumeSetPending = false
                volumePendingCtrl = -1
                setTile("音量", FAIL_TILE_COLOR)
                result.text = "音量：设置失败"
                append("音量设置 BLE 写入失败")
            }
        }
        val bars = Array(10) { index ->
            TextView(this).apply {
                background = volumeBarBackground(index < level)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(30)).apply {
                    setMargins(dp(2), dp(8), dp(2), dp(12))
                }
            }
        }
        volumeLevelBars = bars
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            bars.forEach { addView(it) }
        })
        box.addView(button("降低一级（0）") { sendVolumeChange(0) }, LinearLayout.LayoutParams(-1, dp(46)))
        box.addView(button("增加一级（1）") { sendVolumeChange(1) }, LinearLayout.LayoutParams(-1, dp(46)))
        dialog.show()
    }

    private fun volumeBarBackground(on: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(4).toFloat()
        setColor(if (on) 0xFF43A047.toInt() else 0xFFD7DDE0.toInt())
        setStroke(dp(1), if (on) 0xFF2E7D32.toInt() else 0xFF9EA7AD.toInt())
    }

    private fun updateVolumeIndicator(level: Int) {
        val safe = level.coerceIn(1, 10)
        volumeLevelBars?.forEachIndexed { index, bar -> bar.background = volumeBarBackground(index < safe) }
        volumeLevelLabel?.text = "当前音量等级：$safe（范围 1～10）"
    }
    private fun sendSetTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, week: Int, zone: Int) {
        if (!connected || testing) return
        val command = FactoryProtocol.setTime(year, month, day, hour, minute, second, week, zone)
        val timeStep = step("设置时间", command, FactoryProtocol.CMD_SET, FactoryProtocol.KEY_TIME, 3000) { p ->
            (p.payload.firstOrNull()?.toInt()?.and(255) == 0) to if (p.payload.firstOrNull()?.toInt()?.and(255) == 0) "时间设置成功" else "设备返回失败"
        }
        activeTile = "设置时间"
        setTile(activeTile, 0xFFFFE082.toInt())
        testing = true
        current = timeStep
        result.text = "正在设置时间…"
        append("TX 设置时间: ${FactoryProtocol.hex(command)}")
        if (!ble.send(command)) finishStep(false, "BLE 写入失败")
        else handler.postDelayed({ if (testing && current === timeStep) finishStep(false, "等待响应超时") }, timeStep.timeout)
    }
    private fun showWorkStatusDialog(p: FactoryProtocol.Parsed) {
        val payload = p.payload
        val has = { index: Int -> index < payload.size }
        val timestamp = if (payload.size >= 4) FactoryProtocol.u32(payload, 0) else 0L
        val date = try {
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date(timestamp * 1000L))
        } catch (_: Exception) { "未知" }
        val dailyRecord = if (has(4)) payload[4].toInt() and 255 else null
        val mode = if (has(5)) payload[5].toInt() and 255 else null
        val recording = if (has(6)) payload[6].toInt() and 255 else null
        val opusFile = if (has(7)) payload[7].toInt() and 255 else null
        val busy = if (has(8)) payload[8].toInt() and 255 else null
        val file = if (payload.size > 9) String(payload, 9, payload.size - 9, Charsets.US_ASCII).trimEnd('\u0000') else ""
        val modeName = when (mode) {
            0 -> "空闲"
            1 -> "日常录音"
            2 -> "翻译"
            3 -> "音乐"
            4 -> "Agent"
            5 -> "会议纪要"
            6 -> "随手小记"
            else -> "未知($mode)"
        }
        val message = buildString {
            append("Timestamp：${if (payload.size >= 4) "$date ($timestamp)" else "未提供"}\n")
            append("日常录音：${dailyRecord?.let { if (it == 1) "开启" else "关闭($it)" } ?: "未提供"}\n")
            append("工作模式：${if (mode == null) "未提供" else modeName}\n")
            append("录音状态：${recording?.let { if (it == 1) "正在录音" else "未录音($it)" } ?: "未提供"}\n")
            append("OPUS 文件：${opusFile?.let { if (it == 1) "已打开" else "未打开($it)" } ?: "未提供"}\n")
            append("录音模块：${busy?.let { if (it == 1) "忙" else "空闲($it)" } ?: "未提供"}\n")
            append("文件路径：${file.ifBlank { "无" }}")
        }
        AlertDialog.Builder(this).setTitle("工作状态").setMessage(message).setPositiveButton("确定", null).show()
    }
    private fun sendRestoreFactory() {
        if (!connected || testing) return
        val step = tileStep("恢复出厂") ?: return
        activeTile = "恢复出厂"
        setTile(activeTile, 0xFFFFE082.toInt())
        testing = true
        current = step
        result.text = "正在恢复出厂…"
        append("TX 恢复出厂: ${FactoryProtocol.hex(step.cmd)}")
        if (ble.send(step.cmd)) finishStep(true, "恢复出厂指令已发送")
        else finishStep(false, "BLE 写入失败")
    }
    private fun enterFactoryMode() {
        if (!connected) { error("请先连接设备"); return }
        if (factoryMode || testing) return
        val step = step("进入厂测", FactoryProtocol.enter(), 0xFF, 0x01) { p -> (p.payload.firstOrNull()?.toInt() == 0) to "已进入厂测" }
        activeTile = "产测"; setFactoryTile(0xFFFFE082.toInt()); testing = true; current = step; result.text = "正在进入产测…"
        if (!ble.send(step.cmd)) finishStep(false, "BLE 写入失败") else handler.postDelayed({ if (testing && current === step) finishStep(false, "进入产测超时") }, step.timeout)
    }
    private fun exitFactoryMode() {
        if (!factoryMode || testing) return
        val step = step("退出厂测", FactoryProtocol.exit(), 0xFF, 0x01) { p -> (p.payload.firstOrNull()?.toInt() == 0) to "已退出厂测" }
        activeTile = "产测"; setFactoryTile(0xFFFFE082.toInt()); testing = true; current = step; result.text = "正在退出产测…"
        if (!ble.send(step.cmd)) finishStep(false, "BLE 写入失败") else handler.postDelayed({ if (testing && current === step) finishStep(false, "退出产测超时") }, step.timeout)
    }
    private fun versionStep(name: String) = step(name, FactoryProtocol.version(), 0xFF, 0x02) { p ->
        val actual = String(p.payload, Charsets.US_ASCII).trimEnd(0.toChar())
        (actual.equals(expectedVersion, ignoreCase = true)) to "期望 $expectedVersion，实际 $actual"
    }
    private fun speakerStep(channel: Int): TestStep = step(
        if (channel == 1) "喇叭左" else "喇叭右",
        FactoryProtocol.command(FactoryProtocol.KEY_SPEAKER, byteArrayOf(channel.toByte())),
        0xFF,
        FactoryProtocol.KEY_SPEAKER
    ) { p -> (p.payload.lastOrNull()?.toInt() == 0) to "${if (channel == 1) "左" else "右"}喇叭响应" }

    private fun startSpeakerTest() {
        speakerStage = 1
        activeTile = "喇叭"
        val s = speakerStep(1)
        current = s
        testing = true
        setTile("喇叭", 0xFFFFE082.toInt())
        result.text = "测试中：喇叭（左）"
        append("TX 喇叭左: ${FactoryProtocol.hex(s.cmd)}")
        if (!ble.send(s.cmd)) finishStep(false, "BLE 写入失败")
        else handler.postDelayed({ if (testing && current === s) finishStep(false, "等待左喇叭响应超时") }, s.timeout)
    }

    private fun startLedTest() {
        activeTile = "LED"
        queue.clear()
        current = ledStep()
        testing = true
        result.setTextColor(Color.BLACK)
        result.text = "测试中：LED"
        setTile("LED", 0xFFFFE082.toInt())
        sendLedOnAndPrompt(current!!)
    }

    private fun sendLedOnAndPrompt(step: TestStep) {
        append("TX LED 开启: ${FactoryProtocol.hex(FactoryProtocol.command(FactoryProtocol.KEY_LED, byteArrayOf(1)))}")
        if (!ble.send(FactoryProtocol.command(FactoryProtocol.KEY_LED, byteArrayOf(1)))) {
            finishStep(false, "LED 开启指令发送失败")
            return
        }
        showLedPrompt()
    }

    private fun showLedPrompt() {
        ledDialog?.dismiss()
        ledDialog = AlertDialog.Builder(this)
            .setTitle("LED测试")
            .setMessage("请查看LED灯是否亮")
            .setPositiveButton("是") { _, _ -> finishLedManual(true) }
            .setNegativeButton("否") { _, _ -> finishLedManual(false) }
            .setOnCancelListener { finishLedManual(false) }
            .show()
    }

    private fun finishLedManual(userPass: Boolean) {
        if (!testing || current?.name != "LED") return
        ledDialog = null
        val stop = FactoryProtocol.command(FactoryProtocol.KEY_LED, byteArrayOf(0))
        val sent = ble.send(stop)
        append("LED ${if (userPass) "确认点亮" else "确认未点亮"}，TX LED 关闭: ${FactoryProtocol.hex(stop)}")
        if (!sent) {
            finishStep(false, "LED 关闭指令发送失败")
        } else {
            finishStep(userPass, if (userPass) "LED 已确认点亮" else "LED 未点亮")
        }
    }

    private fun showSpeakerPrompt(channel: Int) {
        val side = if (channel == 1) "左" else "右"
        speakerDialog = AlertDialog.Builder(this)
            .setTitle("喇叭测试")
            .setMessage("请确认${side}喇叭有声音")
            .setPositiveButton("是") { _, _ ->
                if (!testing) return@setPositiveButton
                if (channel == 1) {
                    speakerStage = 2
                    val next = speakerStep(2)
                    current = next
                    result.text = "测试中：喇叭（右）"
                    append("左喇叭有声音，TX 喇叭右: ${FactoryProtocol.hex(next.cmd)}")
                    if (!ble.send(next.cmd)) finishStep(false, "右喇叭指令发送失败")
                    else handler.postDelayed({ if (testing && current === next) finishStep(false, "等待右喇叭响应超时") }, next.timeout)
                } else {
                    finishSpeaker(true, "左右喇叭均有声音")
                }
            }
            .setNegativeButton("否") { _, _ -> finishSpeaker(false, "${side}喇叭无声音") }
            .setOnCancelListener { finishSpeaker(false, "${side}喇叭未确认") }
            .show()
    }

    private fun finishSpeaker(pass: Boolean, message: String) {
        if (!testing || speakerStage == 0) return
        handler.removeCallbacksAndMessages(null)
        val stop = FactoryProtocol.command(FactoryProtocol.KEY_SPEAKER, byteArrayOf(0))
        val sent = ble.send(stop)
        append("${message}，发送结束喇叭指令${if (sent) "" else "失败"}")
        testing = false
        current = null
        speakerStage = 0
        setTile("喇叭", if (pass && sent) 0xFFC8E6C9.toInt() else FAIL_TILE_COLOR)
        result.text = if (pass && sent) "结果：喇叭 PASS" else "结果：喇叭 FAIL"
    }
    private fun startDmicTest() {
        activeTile = "mic能量"
        queue.clear()
        queue.addAll(dmicSteps())
        testing = true
        result.setTextColor(Color.BLACK)
        result.text = "测试中：mic能量 静音"
        setTile("mic能量", 0xFFFFE082.toInt())
        nextStep()
    }
    private fun startMicPerformanceTest() {
        if (micPerfActive) return
        val choices = arrayOf("Mic1", "Mic2", "Mic3", "Mic4")
        AlertDialog.Builder(this).setTitle("选择测试 Mic")
            .setItems(choices) { _, which -> beginMicPerformance(which + 1) }
            .setNegativeButton("取消", null).show()
    }

    private fun beginMicPerformance(mic: Int) {
        if (!connected || !factoryMode || testing) return
        micPerfActive = true
        micPerfAwaitingAck = false
        micPerfCapturing = false
        micPerfTailCapturing = false
        micPerfMic = mic
        micPerfFrames = 0
        micPerfStartedAt = SystemClock.elapsedRealtime()
        micPerfPcm.reset()
        micPerfParser.reset()
        activeTile = "Mic性能"
        testing = true
        setTile("Mic性能", 0xFFFFE082.toInt())
        result.text = "测试中：Mic$mic 1 kHz 定频"
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        micPerfStatus = tv("正在启动 Mic$mic 原始 PCM…", 13f).apply { setTextColor(Color.BLACK) }
        micPerfOutcome = tv("判定中…", 22f).apply {
            setTextColor(0xFF616161.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        micPerfWave = MicPerformanceView(this)
        micPerfWaveOverlay = MicWaveFixedOverlay(this)
        val waveScroll = MicWaveScrollView(this).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            addView(micPerfWave, android.widget.FrameLayout.LayoutParams(-2, -1))
        }
        val waveFrame = FrameLayout(this).apply {
            addView(waveScroll, FrameLayout.LayoutParams(-1, -1))
            addView(micPerfWaveOverlay, FrameLayout.LayoutParams(-1, -1))
        }
        content.addView(micPerfOutcome)
        content.addView(micPerfStatus)
        content.addView(tv("默认全览；双指捏合放大或缩小，放大后单指左右滑动查看", 12f))
        content.addView(waveFrame, LinearLayout.LayoutParams(-1, dp(260)))
        micPerfDialog = AlertDialog.Builder(this).setTitle("Mic$mic 性能测试（1 kHz）").setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("关闭", null).create()
        micPerfDialog?.setOnDismissListener { if (micPerfActive) stopMicPerformance(false) }
        micPerfDialog?.show()
        micPerfDialog?.window?.setLayout((resources.displayMetrics.widthPixels * 0.96f).toInt(), -2)
        val startCommand = FactoryProtocol.micRawStart(mic)
        append("TX Mic$mic PCM: ${FactoryProtocol.hex(startCommand)}")
        if (!ble.send(startCommand)) { finishMicPerformance(false, "PCM 测试指令发送失败"); return }
        micPerfStatus?.text = "已启动 PCM，200 ms 后播放 1 kHz 测试音…"
        handler.postDelayed(micPerfStart, 200L)
    }

    private fun onMicPcmData(bytes: ByteArray) {
        if (!micPerfActive || !micPerfCapturing || bytes.isEmpty()) return
        micPerfFrames++
        micPerfPcm.write(bytes)
        val phase = if (micPerfTailCapturing) "1 kHz 测试音已结束，继续接收 200 ms PCM" else "正在播放 1 kHz 测试音并采集 PCM"
        micPerfStatus?.text = "Mic$micPerfMic $phase：已收 ${micPerfPcm.size() / 2} samples"
    }

    private fun startMicTonePlayback() {
        if (!micPerfActive || micPerfAwaitingAck) return
        val player = MediaPlayer.create(this, R.raw.mic_tone_1khz_1s_16k_mono)
        if (player == null) { finishMicPerformance(false, "无法打开 1 kHz 测试音"); return }
        micPerfPlayer = player
        micPerfPcm.reset()
        micPerfFrames = 0
        micPerfCapturing = true
        micPerfTailCapturing = false
        micPerfStatus?.text = "正在播放 1 kHz 测试音并采集 Mic$micPerfMic…"
        player.setOnCompletionListener { completed ->
            if (micPerfActive && micPerfPlayer === completed) {
                handler.removeCallbacks(micPerfPlaybackTimeout)
                micPerfTailCapturing = true
                micPerfStatus?.text = "1 kHz 测试音已结束，继续接收 200 ms PCM…"
                handler.postDelayed(micPerfFinish, 200L)
            }
        }
        player.setOnErrorListener { failed, _, _ ->
            if (micPerfPlayer === failed) {
                micPerfPlayer = null
                failed.release()
                finishMicPerformance(false, "1 kHz 测试音播放失败")
            }
            true
        }
        // The timeout only handles a missing playback callback; normal capture
        // ends 200 ms after MediaPlayer reports actual playback completion.
        handler.postDelayed(micPerfPlaybackTimeout, player.duration.toLong() + 5000L)
        player.start()
    }

    private fun stopMicPerformance(passive: Boolean) {
        if (!micPerfActive) return
        handler.removeCallbacks(micPerfStart); handler.removeCallbacks(micPerfPlaybackTimeout)
        handler.removeCallbacks(micPerfFinish)
        micPerfPlayer?.stop(); micPerfPlayer?.release(); micPerfPlayer = null
        ble.send(FactoryProtocol.micRawStop(micPerfMic))
        micPerfActive = false; micPerfAwaitingAck = false
        micPerfCapturing = false
        testing = false; current = null
        if (passive) setTile("Mic性能", 0xFFF2F2F2.toInt())
    }

    private fun finishMicPerformance(pass: Boolean, message: String) {
        if (!micPerfActive) return
        handler.removeCallbacks(micPerfStart); handler.removeCallbacks(micPerfPlaybackTimeout)
        handler.removeCallbacks(micPerfFinish)
        micPerfPlayer?.stop(); micPerfPlayer?.release(); micPerfPlayer = null
        ble.send(FactoryProtocol.micRawStop(micPerfMic))
        micPerfActive = false; micPerfAwaitingAck = false; micPerfCapturing = false; testing = false; current = null
        val outcome = if (pass) "PASS" else "FAIL"
        setTile("Mic性能", if (pass) 0xFFC8E6C9.toInt() else FAIL_TILE_COLOR)
        result.text = "结果：Mic$micPerfMic $outcome"
        append("Mic$micPerfMic 性能：$outcome - $message")
        micPerfOutcome?.apply {
            text = outcome
            setTextColor(Color.BLACK)
        }
        micPerfStatus?.text = message
        micPerfDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.text = "关闭"
    }

    private fun completeMicPerformance() {
        if (!micPerfActive || micPerfAwaitingAck) return
        val data = micPerfPcm.toByteArray()
        val samples = ShortArray(data.size / 2) { i -> ((data[i * 2].toInt() and 255) or (data[i * 2 + 1].toInt() shl 8)).toShort() }
        val r = MicPerformanceAnalyzer.analyzeFixedTone(
            samples = samples,
            minDb = micAmpMinDb,
            maxDb = micAmpMaxDb,
            targetHz = micToneTargetHz,
            toleranceHz = micFreqToleranceHz,
            peakMinDb = micPeakMinDb,
            peakMaxDb = micPeakMaxDb
        )
        micPerfWave?.setData(samples)
        micPerfWaveOverlay?.setData(samples)
        val message = "1 kHz 定频自动判定：RMS${if (r.amplitudePass) "通过" else "失败"}，峰值${if (r.peakPass) "通过" else "失败"}，频率${if (r.frequencyPass) "通过" else "失败"}\n${r.message}"
        finishMicPerformance(r.pass, message)
    }
    private fun startElectrodeNoiseTest() {
        activeTile = "电极噪声"
        queue.clear()
        electrodeNoiseActive = true
        electrodeNoisePromptShown = false
        electrodeNoisePassed = false
        electrodeNoiseQueryInFlight = false
        java.util.Arrays.fill(electrodeNoiseSeen, false)
        showElectrodeNoisePanel()
        queue.addAll(listOf(
            step("电极噪声打开", FactoryProtocol.command(FactoryProtocol.KEY_BIO, byteArrayOf(1)), 0xFF, FactoryProtocol.KEY_BIO, 3000) { p ->
                (p.payload.size >= 2 && p.payload[0].toInt() != 0 && p.payload[1].toInt() == 1) to "ic_type=${p.payload.getOrNull(0)?.toInt()} ic_status=${p.payload.getOrNull(1)?.toInt()}"
            },
            step("电极噪声状态", FactoryProtocol.command(FactoryProtocol.KEY_BIO, byteArrayOf(2)), 0xFF, FactoryProtocol.KEY_BIO, 3000) { p ->
                (p.payload.size >= 2 && p.payload[0].toInt() != 0 && p.payload[1].toInt() == 1) to "传感器状态正常"
            },
            step("电极噪声启动原始流", FactoryProtocol.streamStart(), 0x05, 0x02, 3000) { true to "三路原始数据流已启动" }
        ))
        testing = true
        result.text = "测试中：电极噪声"
        setTile("电极噪声", 0xFFFFE082.toInt())
        append("电极噪声测试：启动原始数据流并检查 7 个电极")
        nextStep()
    }
    private fun tileStep(name: String): TestStep? = when (name) {
        "固件版本" -> versionStep(name)
        "蓝牙 MAC" -> step(name, FactoryProtocol.command(0x04), 0xFF, 0x04) { p -> true to p.payload.joinToString(":") { "%02X".format(it.toInt() and 255) } }
        "LED" -> ledStep()
        "电池" -> battery()
        "充电" -> charge()
        "G-sensor" -> gsensor()
        "NAND" -> generic(name, 0x0D)
        "VAD" -> generic(name, FactoryProtocol.KEY_VAD)
        "喇叭" -> step(name, FactoryProtocol.command(FactoryProtocol.KEY_SPEAKER, byteArrayOf(1)), 0xFF, FactoryProtocol.KEY_SPEAKER) { p -> (p.payload.lastOrNull()?.toInt() == 0) to "左喇叭响应" }
        "BioAFE" -> step(name, FactoryProtocol.command(FactoryProtocol.KEY_BIO, byteArrayOf(2)), 0xFF, FactoryProtocol.KEY_BIO) { p -> (p.payload.size >= 2 && p.payload[1].toInt() == 1) to "ic_type=${p.payload.getOrNull(0)?.toInt()} status=${p.payload.getOrNull(1)?.toInt()}" }
        "AFE 佩戴" -> afeWearStep()
        "重启" -> step(name, FactoryProtocol.devicePower(2), FactoryProtocol.CMD_DEVICE, FactoryProtocol.KEY_DEVICE_STATUS, 2000) { p -> (p.payload.firstOrNull()?.toInt() == 0) to "重启指令已接受" }
        "关机" -> step(name, FactoryProtocol.devicePower(1), FactoryProtocol.CMD_DEVICE, FactoryProtocol.KEY_DEVICE_STATUS, 2000) { p -> (p.payload.firstOrNull()?.toInt() == 0) to "关机指令已接受" }
        "恢复出厂" -> step(name, FactoryProtocol.restoreFactory(), FactoryProtocol.CMD_DEVICE, FactoryProtocol.KEY_DEVICE_STATUS, 3000) { p -> (p.payload.firstOrNull()?.toInt() == 0) to "恢复出厂指令已接受" }
        "工作状态" -> step(name, FactoryProtocol.workStatus(), FactoryProtocol.CMD_FACTORY, FactoryProtocol.KEY_WORK_STATUS, 3000) { p ->
            showWorkStatusDialog(p)
            (p.payload.size >= 4) to if (p.payload.size >= 9) "工作状态已获取" else "工作状态返回 ${p.payload.size} B，部分字段缺失"
        }
        else -> null
    }
    private fun requestBlePermissions(){ val p=if(Build.VERSION.SDK_INT>=31) arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION); if(p.any{checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}) requestPermissions(p,10) }
    private fun append(s: String) {
        runOnUiThread {
            log.append("[${java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date())}] $s\n")
            (log.parent as? ScrollView)?.post { (log.parent as ScrollView).fullScroll(View.FOCUS_DOWN) }
        }
    }
    override fun status(s:String, connected:Boolean){
        runOnUiThread {
            val newlyConnected = connected && !this.connected
            this.connected = connected
            if (!connected && electrodeNoiseActive) finishElectrodeNoise(false, "BLE 已断开")
            if (!connected && micPerfActive) finishMicPerformance(false, "BLE 已断开")
            if (!connected && opsReceiving) finishOps(false, "BLE 已断开，OPS 传输中止")
            if (!connected && meetingInput != null) finishMeeting(false, "BLE 已断开，会议纪要播放中止")
            if (!connected && meetingLive) stopMeetingLive("BLE 已断开，会议纪要实时播放中止")
            if (!connected && translationMode) stopTranslationMode("BLE 已断开，翻译模式中止")
            status.text="状态：$s"
            scanStatus?.text = s
            status.setTextColor(if (connected) 0xFF1B5E20.toInt() else Color.BLACK)
            status.background = tileBackground(if (connected) 0xFFC8E6C9.toInt() else Color.WHITE)
            if (newlyConnected) {
                connectedDevice.text = selectedDevice?.let { "已连接：${it.name}\n${it.address}" } ?: "BLE 已连接"
                connectedDevice.visibility = View.VISIBLE
                scanDialog?.dismiss()
                connectingAddress = null
                resetTestTilesForReconnect()
            } else if (!connected) {
                connectedDevice.visibility = View.GONE
            }
        }
        append(s)
    }
    override fun devices(list: List<BleTransport.Device>) {
        runOnUiThread {
            val container = devices ?: return@runOnUiThread
            // Once a row has been selected, freeze the list while the GATT
            // connection is being established. This prevents late scan
            // callbacks from making the UI look as if scanning resumed.
            if (connectingAddress != null) return@runOnUiThread
            container.removeAllViews()
            if (list.isEmpty()) {
                container.addView(tv("暂无符合 RSSI 范围的有名称 BLE 设备", 13f).apply { setTextColor(Color.DKGRAY) })
            }
            list.forEach { d ->
                val row = button("${d.name}\n${d.address}  RSSI ${d.rssi} dBm") {
                    selectedDevice = d
                    connectingAddress = d.address
                    // Mark the selected device immediately and disable it so
                    // the user gets clear feedback while scanning is stopped
                    // and the GATT connection starts.
                    container.findViewWithTag<View>(d.address)?.apply {
                        // Keep the original row bounds and blue outline while
                        // changing only the tile fill to green.
                        background = tileBackground(0xFFC8E6C9.toInt())
                    backgroundTintList = null
                        isEnabled = false
                    }
                    scanStatus?.text = "正在连接 ${d.address}…"
                    ble.connect(d.address)
                }.apply {
                    tag = d.address
                    setTextColor(Color.BLACK)
                    isAllCaps = false
                    // Light charcoal result surface with the same rounded
                    // blue outline as the main page tiles.
                    background = tileBackground(0xFFD7DDE0.toInt())
                    backgroundTintList = null
                }
                container.addView(row)
            }
        }
    }
    override fun error(s:String){
        append("错误：$s")
        runOnUiThread {
            connectingAddress = null
            scanStatus?.text=s
            Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
        }
    }
    override fun audio(data: ByteArray) {
        if (micPerfActive) micPerfParser.feed(data)
        if (meetingLive) {
            meetingBlePackets++
            meetingBleBytes += data.size
            if (meetingBlePackets == 1L) append("收到 5453 数据：${data.size} B")
            meetingOpusParser.feed(data)
        }
        if (translationReturnLive || translationLiveTranslate) {
            meetingBlePackets++
            meetingBleBytes += data.size
            if (meetingBlePackets == 1L) {
                append(if (translationLiveTranslate) "实时中译英收到 5453 数据：${data.size} B" else "翻译模式回传收到 5453 数据：${data.size} B")
            }
            meetingOpusParser.feed(data)
        }
    }
    override fun frame(p: FactoryProtocol.Parsed) {
        runOnUiThread {
            if (handleOpsFrame(p)) return@runOnUiThread
            if (translationMode && !translationReturnLive && p.cmd == FactoryProtocol.CMD_SET && p.key == FactoryProtocol.KEY_AUDIO_STREAM_PLAY) {
                val code = p.payload.firstOrNull()?.toInt()?.and(255) ?: -1
                val ok = code == 0
                translationSender?.onDeviceAck(ok, code)
                if (!ok) result.text = "翻译模式：设备拒绝 Opus 数据（1 s 后重发）"
                return@runOnUiThread
            }
            if (translationStarting && p.cmd == FactoryProtocol.CMD_SET && p.key == FactoryProtocol.KEY_SYS_WORK) {
                append("RX 翻译模式业务返回：${FactoryProtocol.hex(p.payload)}（忽略业务返回码）")
                return@runOnUiThread
            }
            if (volumeQueryPending && p.cmd == FactoryProtocol.CMD_GET && p.key == FactoryProtocol.KEY_MUSIC_VOLUME) {
                volumeQueryPending = false
                val level = p.payload.firstOrNull()?.toInt()?.and(255)
                if (level == null || level !in 1..10) {
                    setTile("音量", FAIL_TILE_COLOR)
                    result.text = "音量：返回等级异常"
                    append("RX 音量等级异常：${FactoryProtocol.hex(p.payload)}")
                } else {
                    append("RX 当前音量等级：$level")
                    showVolumeControlDialog(level)
                }
                return@runOnUiThread
            }
            if (volumeSetPending && p.cmd == FactoryProtocol.CMD_SET && p.key == FactoryProtocol.KEY_MUSIC_VOLUME) {
                volumeSetPending = false
                val ok = p.payload.firstOrNull()?.toInt()?.and(255) == 0
                if (ok && volumePendingCtrl in 0..1) {
                    volumeCurrentLevel = (volumeCurrentLevel + if (volumePendingCtrl == 1) 1 else -1).coerceIn(1, 10)
                    updateVolumeIndicator(volumeCurrentLevel)
                }
                setTile("音量", if (ok) 0xFFFFE082.toInt() else FAIL_TILE_COLOR)
                result.text = if (ok) "音量：当前等级 $volumeCurrentLevel" else "音量：设置失败"
                append("RX 音量设置结果：${if (ok) "成功" else "失败"}，${FactoryProtocol.hex(p.payload)}")
                volumePendingCtrl = -1
                return@runOnUiThread
            }
            if (meetingPlaying && p.cmd == FactoryProtocol.CMD_SET && p.key == FactoryProtocol.KEY_AUDIO_STREAM_PLAY) {
                meetingAwaitingAck = false
                val ok = p.payload.firstOrNull()?.toInt()?.and(255) == 0
                if (!ok) finishMeeting(false, "眼镜拒绝 Opus 帧 ${meetingFrames}")
                else sendNextMeetingFrame()
                return@runOnUiThread
            }
            if (micPerfActive && p.cmd == FactoryProtocol.CMD_FACTORY && p.key == FactoryProtocol.KEY_MIC_DATA) {
                onMicPcmData(p.payload)
                return@runOnUiThread
            }
            // Suppress the high-rate stream even after stopping, when buffered packets may still arrive.
            val electrodeProtocol = electrodeNoiseActive || (p.cmd == 0x04 && p.key == 0x01)
            if (!electrodeProtocol) append("RX CMD=${p.cmd.toString(16).uppercase()} KEY=${p.key.toString(16).uppercase()} ${FactoryProtocol.hex(p.payload)}")
            if (!testing) return@runOnUiThread
            if (handleElectrodeNoiseFrame(p)) return@runOnUiThread
            if (current?.name == "LED") return@runOnUiThread
            val c = current ?: return@runOnUiThread
            if (p.cmd != c.expectCmd || p.key != c.expectKey) return@runOnUiThread
            handler.removeCallbacksAndMessages(null)
            val (pass, value) = try { c.check(p) } catch (e: Exception) { false to "解析异常 ${e.message}" }
            if (pass && c.afterResponseDelayMs > 0) {
                result.text = "测试中：${c.name}，设备已确认，采样等待 ${c.afterResponseDelayMs}ms"
                append("${c.name}设备应答成功：$value；从设备确认时刻起等待 ${c.afterResponseDelayMs}ms")
                handler.postDelayed({
                    if (testing && current === c) finishStep(true, "$value；采样等待完成")
                }, c.afterResponseDelayMs)
            } else {
                finishStep(pass, value)
            }
        }
    }

    private fun showMeetingDialog() { showOpsDialogInternal(true) }
    private fun startMeetingLive() {
        if (!connected) { error("请先连接设备"); return }
        closeOpusRecorder()
        opusRecorder = try { OpusFrameRecorder(this, "meeting") } catch (e: Exception) {
            append("会议纪要 Opus 文件创建失败：${e.message ?: e.javaClass.simpleName}")
            null
        }
        meetingOpusParser.reset()
        meetingBlePackets = 0L
        meetingBleBytes = 0L
        meetingOpusFrames = 0L
        meetingPlayer?.stop()
        meetingPlayer = MeetingOpusPlayer(
            onError = { message -> runOnUiThread { append(message); result.text = message } },
            onStats = { message -> runOnUiThread { append("会议纪要：$message") } }
        ).also { it.start() }
        meetingLive = true
        result.text = "会议纪要实时接收中…"
        setTile("会议纪要", 0xFFFFE082.toInt())
        append("会议纪要：启动眼镜实时 Opus 推流，手机端解码播放")
        handler.removeCallbacks(meetingNoDataTimeout)
        handler.postDelayed(meetingNoDataTimeout, 3000L)
        if (!ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_PLAY_MEETING, 1))) {
            stopMeetingLive("会议纪要启动指令发送失败")
        }
    }
    private fun stopMeetingLive(message: String) {
        if (!meetingLive) return
        meetingLive = false
        handler.removeCallbacks(meetingNoDataTimeout)
        meetingOpusParser.reset()
        meetingPlayer?.stopAndPlay()
        meetingPlayer = null
        val saved = closeOpusRecorder()
        // Close the active business mode with the same mode value and status=0.
        // Protocol 2.2.4: meeting mode is Mode=0x05; there is no separate
        // stop mode (7/9 are not valid close commands in V3.02).
        ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_PLAY_MEETING, 0))
        append("TX 会议纪要业务关闭：CMD=02 KEY=08 Mode=05 Status=00")
        result.text = "会议纪要已停止"
        setTile("会议纪要", 0xFFC8E6C9.toInt())
        append("$message；5453 收到 ${meetingBlePackets} 包 / ${meetingBleBytes} B，已实时解码播放 ${meetingOpusFrames} 帧")
        if (saved != null) append("会议纪要 Opus 已保存：${saved.absolutePath}")
    }
    private fun startTranslationMode() {
        if (!connected) { error("请先连接设备"); return }
        if (meetingLive) stopMeetingLive("切换到翻译模式")
        if (translationReturnLive || translationLiveTranslate) stopTranslationMode("切换到翻译模式播放音频")
        closeOpusRecorder()
        opusRecorder = try { OpusFrameRecorder(this, "translation") } catch (e: Exception) {
            append("翻译模式 Opus 文件创建失败：${e.message ?: e.javaClass.simpleName}")
            null
        }
        translationSender?.stop()
        translationSender = TranslationOpusSender(this, ble, { message ->
            runOnUiThread {
                append(message)
                if (translationMode) result.text = message
            }
        }, { frame -> opusRecorder?.appendFrame(frame) })
        translationSender?.setTrack(translationTrack)
        translationMode = true
        translationStarting = true
        setTile("翻译模式", 0xFFFFE082.toInt())
        result.text = "翻译模式：已开启，1 秒后发送 ${translationTrack.label}…"
        append("翻译音频：${translationTrack.label}，${translationTrack.frameCount} 帧，约 ${"%.1f".format(Locale.US, translationTrack.durationSeconds)} 秒")
        append("TX 翻译模式业务设置：CMD=02 KEY=08 Mode=02 Status=01")
        if (!ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_TRANSLATE, 1))) {
            translationStarting = false
            translationMode = false
            closeOpusRecorder()
            setTile("翻译模式", FAIL_TILE_COLOR)
            return
        }
        handler.removeCallbacks(translationStartRunnable)
        handler.postDelayed(translationStartRunnable, 1000L)
    }
    private fun showTranslationModeDialog() {
        if (!connected) { error("请先连接设备"); return }
        val prefs = getSharedPreferences("scan_filter", MODE_PRIVATE)
        var playReceived = prefs.getBoolean("translation_live_play_phone", true)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("翻译模式")
            .setView(box)
            .setNegativeButton("取消", null)
            .create()
        fun addAction(label: String, color: Int, action: () -> Unit) {
            box.addView(TextView(this).apply {
                text = label
                textSize = 16f
                setTextColor(color)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                isClickable = true
                isFocusable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        addAction("实时翻译", 0xFF212121.toInt()) { startLiveChineseTranslation(playReceived) }
        box.addView(Switch(this).apply {
            text = "手机接收到音频也播放出来"
            textSize = 15f
            setTextColor(0xFF212121.toInt())
            isChecked = playReceived
            setPadding(dp(12), dp(2), dp(12), dp(8))
            setOnCheckedChangeListener { _, checked ->
                playReceived = checked
                prefs.edit().putBoolean("translation_live_play_phone", checked).apply()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addAction("播放音频（当前：${translationTrack.label}）", 0xFF212121.toInt()) { startTranslationMode() }
        addAction("选择 WAV 替换播放…", 0xFF1565C0.toInt()) { pickTranslationWav() }
        addAction("回传录音", 0xFF212121.toInt()) { startTranslationReturnMode() }
        dialog.show()
    }
    private fun beginChineseToEnglish(chinese: String, speakOnce: Boolean = false) {
        if (!connected) {
            error("请先连接设备")
            if (speakOnce) finishLiveUtterance()
            return
        }
        if (translationPreparing || translationWavConverting) {
            append("上一项音频还在准备，请稍候")
            if (speakOnce) finishLiveUtterance()
            return
        }
        val prepId = ++translationPrepId
        translationPreparing = true
        setTile("翻译模式", 0xFFFFE082.toInt())
        result.text = "翻译模式：正在用本地模型把中文译成英文…"
        append("中译英：开始离线翻译：$chinese")
        val appCtx = applicationContext
        Thread {
            val spokenEngine: String
            val spoken: String
            try {
                val pair = ChineseToEnglish.translate(appCtx, chinese)
                spokenEngine = pair.first
                spoken = pair.second
            } catch (e: Exception) {
                val reason = e.message ?: e.javaClass.simpleName
                runOnUiThread { failTranslationPrep(prepId, reason) }
                return@Thread
            }
            runOnUiThread {
                if (prepId != translationPrepId || isDestroyed) return@runOnUiThread
                append("中译英（$spokenEngine）：$spoken")
                result.text = if (speakOnce) "实时中译英：正在准备英语语音…" else "翻译模式：正在准备英语语音…"
                synthesizeEnglish(prepId, spoken, speakOnce)
            }
        }.also { it.isDaemon = true }.start()
    }
    private fun englishSpeaker(): EnglishTts {
        return englishTts ?: EnglishTts(applicationContext).also { englishTts = it }
    }
    private fun synthesizeEnglish(prepId: Int, english: String, speakOnce: Boolean) {
        if (prepId != translationPrepId || isDestroyed) return
        val wav = File(cacheDir, "translation_en.wav")
        val prefix = if (speakOnce) "实时中译英" else "翻译模式"
        englishSpeaker().synthesize(
            text = english,
            wav = wav,
            onStatus = { message ->
                if (prepId == translationPrepId && !isDestroyed) result.text = "$prefix：$message"
            },
            onSuccess = {
                if (prepId != translationPrepId || isDestroyed) return@synthesize
                encodeTranslatedWav(prepId, english, wav, speakOnce)
            },
            onError = { reason -> failTranslationPrep(prepId, reason) }
        )
    }
    private fun releaseEnglishTts() {
        val speaker = englishTts ?: return
        englishTts = null
        speaker.close()
    }
    private fun encodeTranslatedWav(prepId: Int, english: String, wav: File, speakOnce: Boolean) {
        if (prepId != translationPrepId || isDestroyed) return
        if (!wav.isFile || wav.length() <= 44L) {
            failTranslationPrep(prepId, "英语语音文件没有生成")
            return
        }
        val compact = english.replace('\r', ' ').replace('\n', ' ').trim()
        val snippet = if (compact.length <= 40) compact else compact.take(40) + "…"
        val label = "中译英：$snippet"
        val encodeId = ++translationEncodeId
        translationWavConverting = true
        result.text = "翻译模式：正在编码英语语音…"
        append("中译英：语音文件 ${wav.length()} B，开始转为 16 kHz 单声道 Opus 20 ms 帧")
        val appCtx = applicationContext
        val keepFile = translationTrack.binFile
        Thread {
            try {
                val track = wav.inputStream().use { input ->
                    TranslationAudio.convert(appCtx, input, label, keep = keepFile)
                }
                if (track.binFile == null) throw IllegalStateException("编码文件未生成")
                runOnUiThread {
                    if (encodeId == translationEncodeId) translationWavConverting = false
                    if (prepId != translationPrepId || isDestroyed) return@runOnUiThread
                    translationPreparing = false
                    val seconds = String.format(Locale.US, "%.1f", track.durationSeconds)
                    if (speakOnce) {
                        append("实时中译英编码完成：${track.label}，${track.frameCount} 帧，约 $seconds 秒")
                        if (translationLiveTranslate) deliverLiveEnglish(track) else finishLiveUtterance()
                        return@runOnUiThread
                    }
                    translationTrack = track
                    translationSender?.setTrack(track)
                    saveTranslationTrack(track)
                    append("中译英编码完成：${track.label}，${track.frameCount} 帧，约 $seconds 秒。同一段会循环下发，再次点击翻译模式停止")
                    if (connected) startTranslationMode()
                    else {
                        result.text = "翻译模式：英语音频已生成，但设备未连接"
                        setTile("翻译模式", FAIL_TILE_COLOR)
                        append("中译英：设备已断开，未下发播放")
                    }
                }
            } catch (e: Exception) {
                val reason = e.message ?: e.javaClass.simpleName
                runOnUiThread {
                    if (encodeId == translationEncodeId) translationWavConverting = false
                    failTranslationPrep(prepId, reason)
                }
            }
        }.also { it.isDaemon = true }.start()
    }
    private fun failTranslationPrep(prepId: Int, reason: String) {
        if (prepId != translationPrepId) return
        translationPrepId++
        translationPreparing = false
        if (isDestroyed) return
        if (translationLiveTranslate) {
            append("实时中译英这一句失败：$reason")
            result.text = "实时中译英：这一句失败，继续听"
            Toast.makeText(this, "这一句翻译失败：$reason", Toast.LENGTH_SHORT).show()
            finishLiveUtterance()
            return
        }
        result.text = "翻译模式：中译英失败"
        setTile("翻译模式", FAIL_TILE_COLOR)
        append("中译英失败：$reason")
        Toast.makeText(this, "中译英失败：$reason", Toast.LENGTH_LONG).show()
    }
    private fun cancelTranslationPrep(message: String) {
        if (!translationPreparing && !translationWavConverting) return
        val encoding = translationWavConverting
        translationPrepId++
        translationPreparing = false
        result.text = "翻译模式：$message"
        setTile("翻译模式", 0xB8FFFFFF.toInt())
        append(message)
        if (encoding) append("音频编码仍在收尾，完成前不能开始下一项")
    }
    private fun pickTranslationWav() {
        if (translationWavConverting || translationPreparing) {
            append("上一项音频还在准备，请稍候")
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }
        try {
            startActivityForResult(intent, REQ_TRANSLATION_WAV)
        } catch (e: Exception) {
            append("打开文件选择器失败：${e.message ?: e.javaClass.simpleName}")
        }
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_TRANSLATION_WAV || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        importTranslationWav(uri)
    }
    /**
     * Decodes the picked WAV, resamples to 16 kHz mono and re-encodes it into
     * the [length][Opus] bundle the glasses stream expects. Runs on a worker
     * thread; the UI only shows progress.
     */
    private fun importTranslationWav(uri: android.net.Uri) {
        if (translationWavConverting || translationPreparing) {
            append("上一项音频还在准备，请稍候")
            return
        }
        val name = displayNameOf(uri)
        val prepId = ++translationPrepId
        val encodeId = ++translationEncodeId
        translationWavConverting = true
        setTile("翻译模式", 0xFFFFE082.toInt())
        result.text = "翻译模式：正在转换 $name …"
        append("选择 WAV：$name，开始转为 16 kHz 单声道 Opus 20 ms 帧…")
        val appCtx = applicationContext
        val keepFile = translationTrack.binFile
        var lastReported = -10
        Thread {
            try {
                val track = contentResolver.openInputStream(uri)?.use { input ->
                    TranslationAudio.convert(appCtx, input, name, onProgress = { pct ->
                        if (pct >= lastReported + 10) {
                            lastReported = pct
                            runOnUiThread {
                                if (prepId != translationPrepId || isDestroyed) return@runOnUiThread
                                result.text = "翻译模式：正在转换 $name … $pct%"
                                append("WAV 转换进度 $pct%（$name）")
                            }
                        }
                    }, keep = keepFile)
                } ?: throw IllegalStateException("无法读取所选文件")
                track.binFile ?: throw IllegalStateException("缓存文件未生成")
                runOnUiThread {
                    if (encodeId == translationEncodeId) translationWavConverting = false
                    if (prepId != translationPrepId || isDestroyed) return@runOnUiThread
                    setTile("翻译模式", 0xB8FFFFFF.toInt())
                    translationTrack = track
                    translationSender?.setTrack(track)
                    saveTranslationTrack(track)
                    val seconds = String.format(Locale.US, "%.1f", track.durationSeconds)
                    result.text = "翻译模式：已选 $name（约 $seconds 秒）"
                    append("WAV 转换完成：${track.label}，${track.frameCount} 帧，约 $seconds 秒；缓存 ${track.binFile?.absolutePath}")
                    Toast.makeText(this, "已切换音频：${track.label}", Toast.LENGTH_SHORT).show()
                    showTranslationModeDialog()
                }
            } catch (e: Exception) {
                val reason = e.message ?: e.javaClass.simpleName
                runOnUiThread {
                    if (encodeId == translationEncodeId) translationWavConverting = false
                    if (prepId != translationPrepId || isDestroyed) return@runOnUiThread
                    setTile("翻译模式", FAIL_TILE_COLOR)
                    result.text = "翻译模式：WAV 转换失败"
                    append("WAV 转换失败：$reason")
                    Toast.makeText(this, "WAV 转换失败：$reason", Toast.LENGTH_LONG).show()
                }
            }
        }.also { it.isDaemon = true }.start()
    }
    private fun displayNameOf(uri: android.net.Uri): String {
        return try {
            val projection = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            } ?: uri.lastPathSegment ?: "audio.wav"
        } catch (e: Exception) {
            uri.lastPathSegment ?: "audio.wav"
        }
    }
    private fun saveTranslationTrack(track: TranslationTrack) {
        getSharedPreferences("scan_filter", MODE_PRIVATE).edit()
            .putString("translation_wav_label", track.label)
            .putString("translation_wav_bin", track.binFile?.absolutePath)
            .putLong("translation_wav_frames", track.frameCount)
            .apply()
    }
    private fun restoreTranslationTrack(preferences: android.content.SharedPreferences) {
        val label = preferences.getString("translation_wav_label", null) ?: return
        val path = preferences.getString("translation_wav_bin", null) ?: return
        val frames = preferences.getLong("translation_wav_frames", 0L)
        val file = File(path)
        if (frames <= 0L || !file.isFile) return
        translationTrack = TranslationTrack(label, file, frames, frames * TranslationAudio.FRAME_MS)
    }
    /**
     * Glasses stream 16 kHz Chinese Opus while translation mode is on.
     * Recognize a sentence offline, translate it, and send English once.
     * Incoming audio is ignored during that playback so the speaker is not translated again.
     */
    private fun startLiveChineseTranslation(playOnPhone: Boolean) {
        if (!connected) { error("请先连接设备"); return }
        if (translationPreparing || translationWavConverting) {
            append("上一项音频还在准备，请稍候")
            return
        }
        if (meetingLive) stopMeetingLive("切换到实时中译英")
        if (translationMode || translationReturnLive || translationLiveTranslate) stopTranslationMode("切换到实时中译英")
        closeOpusRecorder()
        opusRecorder = try { OpusFrameRecorder(this, "translation-live") } catch (e: Exception) {
            append("实时中译英录音文件创建失败：${e.message ?: e.javaClass.simpleName}")
            null
        }
        translationSender?.stop()
        translationSender = TranslationOpusSender(this, ble, { message ->
            runOnUiThread {
                append(message)
                if (translationLiveTranslate && liveTranslateBusy) result.text = message
            }
        }, null)
        meetingOpusParser.reset()
        meetingBlePackets = 0L
        meetingBleBytes = 0L
        meetingOpusFrames = 0L
        meetingPlayer?.stop()
        synchronized(livePcmLock) { livePcmBuffer = ByteArray(0) }
        liveUtterances.clear()
        liveTranslateBusy = false
        liveLastText = ""
        liveLastTextAt = 0L
        chineseAsr?.close()
        chineseAsr = ChineseAsr(
            this,
            onPartial = { text ->
                if (!translationLiveTranslate || liveTranslateBusy) return@ChineseAsr
                result.text = "实时中译英：听到 $text"
            },
            onFinal = { text -> onLiveChineseFinal(text) },
            onStatus = { message ->
                append(message)
                if (translationLiveTranslate && !liveTranslateBusy) result.text = message
                if (message.contains("已就绪")) warmLiveTranslator()
            },
            onError = { message ->
                append(message)
                if (!translationLiveTranslate) return@ChineseAsr
                result.text = message
                if (message.contains("加载失败")) {
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    stopTranslationMode(message)
                }
            }
        ).also { it.start() }
        meetingPlayer = MeetingOpusPlayer(
            onError = { message -> runOnUiThread { append(message); if (translationLiveTranslate) result.text = message } },
            onStats = { message ->
                runOnUiThread {
                    if (meetingOpusFrames <= 1L || meetingOpusFrames % 100L == 0L) append("实时中译英：$message")
                }
            },
            onPcm = { pcm -> appendLivePcm(pcm) },
            playLocal = playOnPhone
        ).also { it.start() }
        translationMode = true
        translationLiveTranslate = true
        translationReturnLive = false
        translationStarting = false
        setTile("翻译模式", 0xFFFFE082.toInt())
        result.text = "实时中译英：正在准备离线识别…"
        append("实时中译英：接收眼镜中文录音，离线识别并翻译，再用内置英语语音合成后下发播放。识别、翻译和语音都不上网。")
        if (playOnPhone) append("实时中译英：手机同时播放收到的音频")
        append("TX 翻译模式业务设置：CMD=02 KEY=08 Mode=02 Status=01")
        handler.removeCallbacks(translationReturnNoDataTimeout)
        handler.postDelayed(translationReturnNoDataTimeout, 3000L)
        if (!ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_TRANSLATE, 1))) {
            stopTranslationMode("实时中译英启动指令发送失败")
        }
    }
    private fun warmLiveTranslator() {
        val appCtx = applicationContext
        Thread {
            try {
                ChineseToEnglish.translate(appCtx, "你好")
                runOnUiThread { if (translationLiveTranslate) append("离线翻译模型已就绪") }
            } catch (e: Exception) {
                runOnUiThread {
                    if (translationLiveTranslate) append("离线翻译模型预热失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }.also { it.isDaemon = true }.start()
        englishSpeaker().prepare(
            onStatus = { message ->
                if (translationLiveTranslate && !liveTranslateBusy) append(message)
            },
            onReady = {
                if (translationLiveTranslate) append("内置英语语音已就绪")
            },
            onError = { message ->
                if (translationLiveTranslate) append("内置英语语音预热失败：$message")
            }
        )
    }
    private fun appendLivePcm(pcm: ByteArray) {
        if (!translationLiveTranslate || liveTranslateBusy || pcm.isEmpty()) return
        val asr = chineseAsr ?: return
        val chunk = synchronized(livePcmLock) {
            if (!translationLiveTranslate || liveTranslateBusy) return
            val merged = ByteArray(livePcmBuffer.size + pcm.size)
            System.arraycopy(livePcmBuffer, 0, merged, 0, livePcmBuffer.size)
            System.arraycopy(pcm, 0, merged, livePcmBuffer.size, pcm.size)
            if (merged.size < 3200) {
                livePcmBuffer = merged
                null
            } else {
                livePcmBuffer = ByteArray(0)
                merged
            }
        } ?: return
        asr.push(chunk)
    }
    private fun onLiveChineseFinal(text: String) {
        if (!translationLiveTranslate || isDestroyed) return
        val spoken = text.trim()
        val chars = spoken.count { it.code in 0x4E00..0x9FFF }
        if (chars < 2) return
        if (spoken.length > ChineseToEnglish.MAX_CHARS) {
            append("实时中译英：一句超过 ${ChineseToEnglish.MAX_CHARS} 字，已跳过")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (spoken == liveLastText && now - liveLastTextAt < 4_000L) return
        liveLastText = spoken
        liveLastTextAt = now
        if (liveUtterances.size >= 2) {
            append("实时中译英：上一段还在处理，丢弃：$spoken")
            return
        }
        liveUtterances.addLast(spoken)
        append("实时中译英识别：$spoken")
        drainLiveUtterances()
    }
    private fun drainLiveUtterances() {
        if (!translationLiveTranslate || liveTranslateBusy) return
        val text = liveUtterances.removeFirstOrNull() ?: return
        if (!connected) {
            liveUtterances.clear()
            return
        }
        liveTranslateBusy = true
        chineseAsr?.setPaused(true)
        synchronized(livePcmLock) { livePcmBuffer = ByteArray(0) }
        result.text = "实时中译英：正在翻译 $text"
        beginChineseToEnglish(text, speakOnce = true)
    }
    private fun deliverLiveEnglish(track: TranslationTrack) {
        if (!translationLiveTranslate) {
            finishLiveUtterance()
            return
        }
        if (!connected) {
            append("实时中译英：设备已断开，英文未下发")
            finishLiveUtterance()
            return
        }
        val sender = translationSender
        if (sender == null || !sender.setTrack(track)) {
            append("实时中译英：英文音频无法下发")
            finishLiveUtterance()
            return
        }
        result.text = "实时中译英：正在下发英文…"
        val seconds = String.format(Locale.US, "%.1f", track.durationSeconds)
        append("实时中译英：下发 ${track.label}，${track.frameCount} 帧，约 $seconds 秒")
        val started = sender.start(repeat = false) {
            runOnUiThread {
                if (!translationLiveTranslate) return@runOnUiThread
                append("实时中译英：英文已下发，稍后继续听")
                handler.removeCallbacks(liveResumeListening)
                handler.postDelayed(liveResumeListening, 1_000L)
            }
        }
        if (!started) finishLiveUtterance()
    }
    private fun resumeLiveListening() {
        if (!translationLiveTranslate || isDestroyed) return
        finishLiveUtterance()
    }
    private fun finishLiveUtterance() {
        if (!translationLiveTranslate || isDestroyed) {
            liveTranslateBusy = false
            return
        }
        liveTranslateBusy = false
        synchronized(livePcmLock) { livePcmBuffer = ByteArray(0) }
        chineseAsr?.setPaused(false)
        if (liveUtterances.isEmpty()) result.text = "实时中译英：正在听中文…"
        drainLiveUtterances()
    }

    private fun startTranslationReturnMode() {
        if (!connected) { error("请先连接设备"); return }
        if (meetingLive) stopMeetingLive("切换到翻译模式回传")
        closeOpusRecorder()
        opusRecorder = try { OpusFrameRecorder(this, "translation") } catch (e: Exception) {
            append("翻译模式回传 Opus 文件创建失败：${e.message ?: e.javaClass.simpleName}")
            null
        }
        translationSender?.stop()
        translationSender = null
        meetingOpusParser.reset()
        meetingBlePackets = 0L
        meetingBleBytes = 0L
        meetingOpusFrames = 0L
        meetingPlayer?.stop()
        meetingPlayer = MeetingOpusPlayer(
            onError = { message -> runOnUiThread { append(message); result.text = message } },
            onStats = { message -> runOnUiThread { append("翻译模式回传：$message") } }
        ).also { it.start() }
        translationMode = true
        translationReturnLive = true
        translationStarting = false
        setTile("翻译模式", 0xFFFFE082.toInt())
        result.text = "翻译模式：等待回传录音…"
        append("TX 翻译模式业务设置：CMD=02 KEY=08 Mode=02 Status=01，手机端接收并播放录音")
        handler.removeCallbacks(translationReturnNoDataTimeout)
        handler.postDelayed(translationReturnNoDataTimeout, 3000L)
        if (!ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_TRANSLATE, 1))) {
            stopTranslationMode("翻译模式回传启动指令发送失败")
        }
    }
    private fun stopTranslationMode(message: String) {
        if (!translationMode && !translationReturnLive && !translationLiveTranslate && translationSender == null) return
        handler.removeCallbacks(liveResumeListening)
        val wasLive = translationLiveTranslate
        translationLiveTranslate = false
        liveTranslateBusy = false
        liveUtterances.clear()
        liveLastText = ""
        synchronized(livePcmLock) { livePcmBuffer = ByteArray(0) }
        chineseAsr?.close()
        chineseAsr = null
        if (translationPreparing || translationWavConverting) {
            translationPrepId++
            translationPreparing = false
        }
        if (translationMode && connected) {
            ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_TRANSLATE, 0))
            append("TX 翻译模式业务关闭：CMD=02 KEY=08 Mode=02 Status=00")
        }
        translationMode = false
        val wasTranslationReturnLive = translationReturnLive
        translationReturnLive = false
        translationStarting = false
        handler.removeCallbacks(translationStartRunnable)
        handler.removeCallbacks(translationReturnNoDataTimeout)
        translationSender?.stop()
        translationSender = null
        if (wasTranslationReturnLive || wasLive) {
            meetingOpusParser.reset()
            meetingPlayer?.stopAndPlay()
            meetingPlayer = null
            val what = if (wasLive) "实时中译英" else "翻译模式回传"
            append("$what 已停止；收到 ${meetingBlePackets} 包 / ${meetingBleBytes} B，已处理 ${meetingOpusFrames} 帧")
        }
        val saved = closeOpusRecorder()
        if (saved != null) {
            append("翻译模式 Opus 已保存：${saved.absolutePath}")
            if (wasTranslationReturnLive) showTranslationRecordingPath(saved)
        }
        result.text = "翻译模式已停止"
        setTile("翻译模式", 0xFFC8E6C9.toInt())
        append(message)
    }

    /** Show the location of a translated recording after the return stream is stopped. */
    private fun showTranslationRecordingPath(saved: File) {
        val playable = File(saved.parentFile, "${saved.nameWithoutExtension}_playable.opus")
        val text = "音频文件已保存\n\n原始录音：${saved.absolutePath}\n可播放文件：${playable.absolutePath}"
        runOnUiThread {
            if (isFinishing || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed)) return@runOnUiThread
            AlertDialog.Builder(this)
                .setTitle("翻译模式录音保存提示")
                .setMessage(text)
                .setPositiveButton("确定", null)
                .show()
        }
    }

    private fun closeOpusRecorder(): File? {
        val recorder = opusRecorder ?: return null
        opusRecorder = null
        val file = recorder.file
        val frames = recorder.frameCount()
        val bytes = recorder.opusBytes()
        recorder.close()
        return if (frames > 0L) {
            append("可播放 Opus 已保存：${recorder.playableFile.absolutePath}")
            file
        } else {
            file.delete()
            recorder.playableFile.delete()
            null
        }
    }
    private fun showOpsDialog() { showOpsDialogInternal(false) }
    private fun showOpsDialogInternal(meeting: Boolean) {
        if (!connected) { error("请先连接设备"); return }
        meetingDialogMode = meeting
        if (opsDialog?.isShowing == true) { requestOpsFiles(); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        opsStatus = tv("正在查询眼镜内的 .ops 文件…", 13f).apply { setTextColor(Color.BLACK) }
        opsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(opsStatus)
        box.addView(ScrollView(this).apply { addView(opsList) }, LinearLayout.LayoutParams(-1, dp(300)))
        opsDialog = AlertDialog.Builder(this).setTitle(if (meeting) "会议纪要（Opus 播放）" else "OPS 音频传输测试").setView(box)
            .setPositiveButton("刷新", null).setNegativeButton("关闭", null).create()
        opsDialog?.setOnDismissListener { opsDialog = null; opsList = null; opsStatus = null }
        opsDialog?.show()
        opsDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { requestOpsFiles() }
        requestOpsFiles()
    }

    private fun requestOpsFiles() {
        opsStatus?.text = "正在查询 .ops 文件…"
        opsList?.removeAllViews()
        opsFiles.clear()
        opsSearchPage = 1
        opsSearchTotal = 0
        if (!ble.send(FactoryProtocol.fileSearch())) { opsStatus?.text = "查询发送失败"; return }
        append("TX 查询 OPS 文件列表")
    }

    private fun renderOpsFiles() {
        val list = opsList ?: return
        list.removeAllViews()
        if (opsFiles.isEmpty()) {
            opsStatus?.text = "未找到 .ops 文件"
            return
        }
        opsStatus?.text = "找到 ${opsFiles.size} 个 .ops 文件（传输完成后固件会删除源文件）"
        opsFiles.forEach { file ->
            val name = file.path.substringAfterLast('/').ifBlank { file.path }
            list.addView(button("$name\n${file.size} B") { startOpsDownload(file, meetingDialogMode) }.apply {
                isAllCaps = false; setTextColor(Color.BLACK)
            })
        }
    }

    private fun startOpsDownload(file: OpsFile, meeting: Boolean = false) {
        if (opsReceiving) return
        meetingPlaybackRequested = meeting
        opsReceiving = true
        opsPath = file.path
        opsName = file.path.substringAfterLast('/').ifBlank { "audio.ops" }
        opsExpected = file.size
        opsReceived = 0
        opsNextIndex = 1
        // Start timing when the first file data packet arrives, so the rate
        // measures the file transfer itself rather than command/setup latency.
        opsStartedAtMs = 0L
        handler.removeCallbacks(opsSpeedTicker)
        try {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "ops").apply { mkdirs() }
            opsTempFile = File(dir, ".${opsName}.part")
            opsOutput = FileOutputStream(opsTempFile!!)
        } catch (e: Exception) {
            finishOps(false, "OPS 临时文件创建失败：${e.message}")
            return
        }
        opsDialog?.dismiss()
        result.text = "OPS 传输中：0 / ${opsExpected} B"
        setTile(if (meeting) "会议纪要" else "OPS音频", 0xFFFFE082.toInt())
        append("开始接收 $opsPath，大小 ${opsExpected} B")
        handler.removeCallbacks(opsTimeout)
        handler.postDelayed(opsTimeout, 15000)
        if (!ble.send(FactoryProtocol.fileRead(file.path))) finishOps(false, "OPS 文件读取指令发送失败")
    }

    private fun handleOpsFrame(p: FactoryProtocol.Parsed): Boolean {
        if (p.cmd != FactoryProtocol.CMD_FILE) return false
        if (p.key == FactoryProtocol.KEY_FILE_SEARCH) {
            if (p.payload.size < 4) { opsStatus?.text = "文件列表响应异常"; return true }
            opsSearchTotal = (p.payload[0].toInt() and 255) or ((p.payload[1].toInt() and 255) shl 8)
            val responsePage = (p.payload[2].toInt() and 255) or ((p.payload[3].toInt() and 255) shl 8)
            var i = 4
            while (i < p.payload.size) {
                if (i + 4 > p.payload.size) break
                val size = (p.payload[i].toLong() and 255) or ((p.payload[i + 1].toLong() and 255) shl 8) or
                    ((p.payload[i + 2].toLong() and 255) shl 16) or ((p.payload[i + 3].toLong() and 255) shl 24)
                i += 4
                var end = i
                while (end < p.payload.size && p.payload[end].toInt() != 0) end++
                val path = String(p.payload, i, end - i, Charsets.UTF_8)
                if (path.endsWith(".ops", true)) opsFiles.add(OpsFile(path, size))
                i = end + 1
            }
            val totalPages = (opsSearchTotal + 9) / 10
            if (responsePage < totalPages) {
                opsSearchPage = responsePage + 1
                opsStatus?.text = "正在查询 .ops 文件（第 $opsSearchPage / $totalPages 页）…"
                if (!ble.send(FactoryProtocol.fileSearch(page = opsSearchPage))) opsStatus?.text = "文件列表分页查询发送失败"
            } else renderOpsFiles()
            return true
        }
        if (p.key == FactoryProtocol.KEY_FILE_DATA && opsReceiving) {
            // The file packet uses the same BB frame layout. Its payload is raw OPS bytes.
            if (p.index != opsNextIndex) {
                finishOps(false, "OPS 分包序号错误：期望 $opsNextIndex，收到 ${p.index}")
                return true
            }
            val declaredLen = (p.raw[4].toInt() and 255) or ((p.raw[5].toInt() and 255) shl 8)
            if (declaredLen != p.payload.size + 2) {
                finishOps(false, "OPS 分包长度错误")
                return true
            }
            if (p.raw.size > opsPacketSize || p.payload.size > opsMaxPayload) {
                finishOps(false, "OPS 分包超过 4 KiB：${p.raw.size} B")
                return true
            }
            opsNextIndex = (opsNextIndex + 1) and 0xFFFF
            try { opsOutput?.write(p.payload) }
            catch (e: Exception) { finishOps(false, "OPS 文件写入失败：${e.message}"); return true }
            if (opsStartedAtMs == 0L) {
                opsStartedAtMs = SystemClock.elapsedRealtime()
                handler.postDelayed(opsSpeedTicker, 1000L)
            }
            opsReceived += p.payload.size
            updateOpsSpeed(showLog = false)
            append("RX OPS 分包 index=${p.index} ${p.payload.size} B，累计 $opsReceived B")
            handler.removeCallbacks(opsTimeout)
            handler.postDelayed(opsTimeout, 15000)
            return true
        }
        if (p.key == FactoryProtocol.KEY_FILE_READ && opsReceiving) {
            val state = p.payload.firstOrNull()?.toInt()?.and(255) ?: 0
            when (state) {
                2 -> finishOps(opsExpected <= 0L || opsReceived == opsExpected, "OPS 文件传输完成")
                3 -> finishOps(false, "眼镜端 OPS 传输超时")
                0 -> finishOps(false, "眼镜端无法打开 OPS 文件")
            }
            return true
        }
        return true
    }

    private fun finishOps(pass: Boolean, message: String) {
        if (!opsReceiving) return
        opsReceiving = false
        handler.removeCallbacks(opsTimeout)
        handler.removeCallbacks(opsSpeedTicker)
        try { opsOutput?.flush(); opsOutput?.close() } catch (_: Exception) { }
        opsOutput = null
        val temp = opsTempFile
        opsTempFile = null
        if (pass) {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "ops").apply { mkdirs() }
            val out = File(dir, opsName)
            try {
                if (temp == null || !temp.exists() || !temp.renameTo(out)) throw IllegalStateException("无法重命名临时文件")
            } catch (e: Exception) {
                temp?.delete()
                append("OPS 保存失败：${e.message}")
                result.text = if (meetingPlaybackRequested) "结果：会议纪要 FAIL" else "结果：OPS 音频 FAIL"
                setTile(if (meetingPlaybackRequested) "会议纪要" else "OPS音频", FAIL_TILE_COLOR)
                return
            }
            val elapsedMs = if (opsStartedAtMs > 0L) {
                (SystemClock.elapsedRealtime() - opsStartedAtMs).coerceAtLeast(1L)
            } else 0L
            val averageBytesPerSecond = if (elapsedMs > 0L) opsReceived * 1000.0 / elapsedMs else 0.0
            val elapsedText = String.format(Locale.US, "%.2f s", elapsedMs / 1000.0)
            append("$message，已保存 ${out.absolutePath}，文件接收用时 $elapsedText，平均速度 ${formatSpeed(averageBytesPerSecond)}")
            result.text = "结果：OPS 音频 PASS（${opsReceived} B，${formatSpeed(averageBytesPerSecond)}，用时 $elapsedText）"
            setTile(if (meetingPlaybackRequested) "会议纪要" else "OPS音频", 0xFFC8E6C9.toInt())
            if (meetingPlaybackRequested) startMeetingPlayback(out)
        } else {
            temp?.delete()
            append("$message，已接收 $opsReceived / $opsExpected B")
            result.text = if (meetingPlaybackRequested) "结果：会议纪要 FAIL" else "结果：OPS 音频 FAIL"
            setTile(if (meetingPlaybackRequested) "会议纪要" else "OPS音频", FAIL_TILE_COLOR)
        }
    }
    private fun startMeetingPlayback(file: File) {
        meetingFile = file
        meetingFrames = 0
        meetingPlaying = false
        try { meetingInput?.close(); meetingInput = FileInputStream(file) }
        catch (e: Exception) { finishMeeting(false, "会议纪要文件打开失败：${e.message}"); return }
        result.text = "会议纪要准备播放：${file.name}"
        append("会议纪要：启动眼镜端 Opus 播放 ${file.absolutePath}")
        if (!ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_PLAY_MEETING, 1), onSent = { ok ->
                if (ok) sendNextMeetingFrame() else finishMeeting(false, "会议模式启动写入失败")
            })) {
            finishMeeting(false, "会议模式启动写入失败")
        }
    }
    private fun sendNextMeetingFrame() {
        val input = meetingInput ?: return
        val header = ByteArray(2)
        try {
            val first = input.read(header)
            if (first < 0) { stopMeetingPlayback(true, "会议纪要播放完成"); return }
            if (first != 2) { finishMeeting(false, "Opus 帧长度头不完整"); return }
            val len = (header[0].toInt() and 255) or ((header[1].toInt() and 255) shl 8)
            if (len <= 0 || len > 1500) { finishMeeting(false, "Opus 帧长度异常：${len} B"); return }
            val opus = ByteArray(len)
            var off = 0
            while (off < len) { val n = input.read(opus, off, len - off); if (n <= 0) { finishMeeting(false, "Opus 帧数据不完整"); return }; off += n }
            val payload = ByteArray(len + 2)
            header.copyInto(payload, 0); opus.copyInto(payload, 2)
            meetingPlaying = true; meetingFrames++
            meetingAwaitingAck = true
            if (!ble.send(FactoryProtocol.audioStream(payload), onSent = { ok ->
                    if (!ok) finishMeeting(false, "Opus 播放写入失败")
                })) { meetingAwaitingAck = false; finishMeeting(false, "Opus 播放写入失败"); return }
            result.text = "会议纪要播放中：第 $meetingFrames 帧"
        } catch (e: Exception) { finishMeeting(false, "Opus 播放读取失败：${e.message}") }
    }
    private fun finishMeeting(pass: Boolean, message: String) {
        val shouldStop = meetingInput != null || meetingPlaying
        try { meetingInput?.close() } catch (_: Exception) { }
        meetingInput = null; meetingPlaying = false; meetingAwaitingAck = false; meetingFile = null
        if (shouldStop) ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_PLAY_MEETING, 0))
        result.text = if (pass) message else "结果：会议纪要 FAIL"
        setTile("会议纪要", if (pass) 0xFFC8E6C9.toInt() else FAIL_TILE_COLOR)
        append(message)
    }
    private fun stopMeetingPlayback(completed: Boolean, message: String) {
        try { meetingInput?.close() } catch (_: Exception) { }
        meetingInput = null; meetingPlaying = false; meetingAwaitingAck = false; meetingFile = null
        ble.send(FactoryProtocol.sysWork(FactoryProtocol.SYS_WORK_PLAY_MEETING, 0))
        result.text = if (completed) "结果：会议纪要 PASS（$meetingFrames 帧）" else "结果：会议纪要 FAIL"
        setTile("会议纪要", if (completed) 0xFFC8E6C9.toInt() else FAIL_TILE_COLOR)
        append(message)
    }
    private fun formatSpeed(bytesPerSecond: Double): String {
        return if (bytesPerSecond >= 1024.0 * 1024.0) {
            String.format(Locale.US, "%.2f MB/s", bytesPerSecond / (1024.0 * 1024.0))
        } else {
            String.format(Locale.US, "%.1f KB/s", bytesPerSecond / 1024.0)
        }
    }
    private fun updateOpsSpeed(showLog: Boolean) {
        if (opsStartedAtMs == 0L) return
        val elapsedMs = (SystemClock.elapsedRealtime() - opsStartedAtMs).coerceAtLeast(1L)
        val averageBytesPerSecond = opsReceived * 1000.0 / elapsedMs
        val elapsedText = String.format(Locale.US, "%.2f s", elapsedMs / 1000.0)
        val speedText = formatSpeed(averageBytesPerSecond)
        result.text = "OPS 传输中：$opsReceived / ${if (opsExpected > 0) opsExpected else "?"} B，速率 $speedText，用时 $elapsedText"
        if (showLog) append("OPS 传输速率：$speedText，累计 $opsReceived B，用时 $elapsedText")
    }
    private fun step(
        name:String,
        cmd:ByteArray,
        ec:Int,
        ek:Int,
        timeout:Long=3000,
        afterResponseDelayMs:Long=0,
        beforeWriteDelayMs:Long=0,
        check:(FactoryProtocol.Parsed)->Pair<Boolean,String>
    ) = TestStep(name,cmd,ec,ek,timeout,check,afterResponseDelayMs,beforeWriteDelayMs)

    private fun dmicSteps(): List<TestStep> {
        dmicQuietEnergy = null
        dmicStandardEnergy = null
        dmicQuietValues = null
        dmicStandardValues = null
        dmicEnergyDialog?.dismiss()
        dmicEnergyDialog = null
        dmicEnergyContent = null
        fun setMode(name: String, mode: Byte, successText: String, settleMs: Long = 0) = step(
            name,
            FactoryProtocol.command(FactoryProtocol.KEY_DMIC, byteArrayOf(mode)),
            FactoryProtocol.CMD_FACTORY,
            FactoryProtocol.KEY_DMIC
        ) { p ->
            if (p.payload.size < 2) {
                false to "模式响应长度不足"
            } else {
                val icType = p.payload[0].toInt() and 0xFF
                val status = p.payload[1].toInt() and 0xFF
                (status == 1) to "ic_type=$icType status=$status（$successText）"
            }
        }.copy(afterResponseDelayMs = settleMs)
        fun energy(name: String) = step(
            name,
            FactoryProtocol.command(FactoryProtocol.KEY_DMIC, byteArrayOf(3)),
            FactoryProtocol.CMD_FACTORY,
            FactoryProtocol.KEY_DMIC
        ) { p ->
            if (p.payload.size < 18) {
                false to "能量响应长度不足"
            } else {
                val raw = (0 until 4).map { FactoryProtocol.i32(p.payload, 2 + it * 4) }
                // The device reports channel 1/2 in the opposite order of the glasses layout.
                val values = listOf(raw[1], raw[0], raw[2], raw[3])
                if (name.contains("静音")) dmicQuietValues = values else dmicStandardValues = values
                val pass = p.payload[0].toInt() != 0 &&
                    p.payload[1].toInt() == 1 &&
                    values.all { value ->
                        if (name.contains("静音")) value in dmicQuietMin..dmicQuietMax
                        else value in dmicStandardMin..dmicStandardMax
                    }
                pass to values.mapIndexed { index, value -> "MIC${index + 1}: $value" }.joinToString("\n")
            }
        }
        return listOf(
            // The device starts a fresh energy window when it accepts mode 1/2.
            // Wait from the acknowledged mode change, not from the BLE write callback.
            setMode("mic能量 静音设置", 1, "静音采样已启动", settleMs = 2000),
            energy("mic能量 静音能量"),
            setMode("mic能量 标准声音设置", 2, "标准声音采样已启动", settleMs = 2000),
            energy("mic能量 标准声音能量"),
            setMode("mic能量 关闭", 0, "已关闭")
        )
    }

    /** 图片箭头对应的产测导通协议：0xFF/0x0A、Mode=3，默认 EL1+EL2+RLD。 */
    private fun afeWearStep() = step(
        name = "AFE 佩戴",
        cmd = FactoryProtocol.queryAfeConductivity(),
        ec = FactoryProtocol.CMD_FACTORY,
        ek = FactoryProtocol.KEY_BIO,
        timeout = 3000,
        check = { p -> parseAfeConductivity(p) },
        beforeWriteDelayMs = 1000
    )
    private fun beginElectrodeNoiseMonitoring() {
        current = null
        queue.clear()
        electrodeNoiseStartedAt = android.os.SystemClock.elapsedRealtime()
        electrodeNoiseLastQueryAt = -2000L
        electrodePanelStatus?.text = "正在接收三路波形并轮询电极状态（不限时）"
        append("电极噪声测试：开始接收三路波形并轮询电极状态")
        handler.post(electrodeNoiseTick)
    }

    private val electrodeNoiseTick = object : Runnable {
        override fun run() {
            if (!electrodeNoiseActive || !testing) return
            val elapsed = android.os.SystemClock.elapsedRealtime() - electrodeNoiseStartedAt
            if (electrodeNoisePromptShown) {
                electrodePanelStatus?.text = "七个电极正常，三路波形已收到，请确认波形（不限时）"
            }
            if (!electrodeNoisePassed && !electrodeNoiseQueryInFlight && elapsed - electrodeNoiseLastQueryAt >= 2000L) {
                electrodeNoiseLastQueryAt = elapsed
                electrodeNoiseQueryInFlight = true
                if (!ble.send(FactoryProtocol.queryWear()) { ok ->
                        electrodeNoiseQueryInFlight = false
                        if (!ok && electrodeNoiseActive) finishElectrodeNoise(false, "电极状态查询发送失败")
                    }) {
                    electrodeNoiseQueryInFlight = false
                    finishElectrodeNoise(false, "电极状态查询发送失败")
                    return
                }
            }
            if (electrodeNoisePassed && electrodeNoiseSeen.all { it } && !electrodeNoisePromptShown) {
                electrodeNoisePromptShown = true
                electrodePanelStatus?.text = "七个电极正常，三路波形已收到，请确认波形（不限时）"
                electrodeNoiseDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
            }
            handler.postDelayed(this, 500L)
        }
    }

    private fun handleElectrodeNoiseFrame(p: FactoryProtocol.Parsed): Boolean {
        if (!electrodeNoiseActive) return false
        if (p.cmd == 0x04 && p.key == 0x01) {
            BioNoiseProtocol.samples(p.payload)?.let { data ->
                electrodeWaveViews?.getOrNull(data.channel)?.appendSamples(data.values)
                electrodeNoiseSeen[data.channel] = true
            }
            return true
        }
        if (p.cmd == 0x03 && p.key == 0x09 && !electrodeNoisePassed) {
            electrodeNoiseQueryInFlight = false
            val levels = BioNoiseProtocol.electrodes(p.payload) ?: return true
            electrodeNoisePassed = levels.all { it == BioNoiseProtocol.Level.NORMAL }
            electrodeLabels?.forEachIndexed { index, label ->
                val level = levels[index]
                label.text = "${BioNoiseProtocol.names[index]}\n${level.label}"
                label.setTextColor(Color.BLACK)
                val color = when (level) {
                    BioNoiseProtocol.Level.NORMAL -> 0xFFC8E6C9.toInt()
                    BioNoiseProtocol.Level.HIGH -> 0xFFFFE082.toInt()
                    BioNoiseProtocol.Level.ABNORMAL -> FAIL_TILE_COLOR
                    BioNoiseProtocol.Level.UNKNOWN -> 0xFFF2F2F2.toInt()
                }
                label.background = tileBackground(color)
            }
            return true
        }
        return false
    }

    private fun finishElectrodeNoise(pass: Boolean, message: String) {
        if (!electrodeNoiseActive) return
        electrodeNoiseActive = false
        electrodeNoiseDialog?.dismiss()
        electrodeNoiseDialog = null
        electrodeWaveViews = null
        electrodeLabels = null
        electrodePanelStatus = null
        handler.removeCallbacks(electrodeNoiseTick)
        handler.removeCallbacksAndMessages(null)
        // Keep the controls locked until both cleanup writes finish.
        testing = true
        current = null
        queue.clear()
        result.text = "结果：电极噪声 ${if (pass) "PASS" else "FAIL"}"
        setTile("电极噪声", if (pass) 0xFFC8E6C9.toInt() else FAIL_TILE_COLOR)
        append("$message，正在停止原始流并关闭传感器")
        val stop = FactoryProtocol.streamStop()
        val close = FactoryProtocol.command(FactoryProtocol.KEY_BIO, byteArrayOf(0))
        append("TX 停止原始流: ${FactoryProtocol.hex(stop)}")
        ble.send(stop) { stopped ->
            if (!stopped) {
                testing = false
                result.text = "结果：电极噪声 FAIL（停止原始流发送失败）"
                setTile("电极噪声", FAIL_TILE_COLOR)
                append("停止原始流发送失败，未继续关闭传感器")
                return@send
            }
            append("TX 关闭电极传感器: ${FactoryProtocol.hex(close)}")
            ble.send(close) { closed ->
                testing = false
                if (!closed) {
                    result.text = "结果：电极噪声 FAIL（关闭传感器发送失败）"
                    setTile("电极噪声", FAIL_TILE_COLOR)
                    append("关闭电极传感器发送失败")
                }
                append("电极噪声测试结束")
            }
        }
    }
    private fun showElectrodeNoisePanel() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        val panelStatus = tv("正在准备电极噪声测试…", 13f).apply {
            setTextColor(Color.BLACK); gravity = Gravity.CENTER
        }
        electrodePanelStatus = panelStatus
        box.addView(panelStatus)
        val titles = arrayOf(
            "鼻托 EOG（类型 11，EL3-EL4）",
            "镜腿 EMG1（类型 20，EL5-EL1）",
            "镜腿 EMG2（类型 21，EL6-EL2）"
        )
        val waves = Array(3) { index ->
            BioWaveformView(this).apply {
                configure(titles[index].replace(Regex("类型 \\d+，"), ""))
                layoutParams = LinearLayout.LayoutParams(-1, dp(105)).apply {
                    setMargins(0, dp(2), 0, dp(2))
                }
            }
        }
        electrodeWaveViews = waves
        waves.forEach { box.addView(it) }
        val names = arrayOf("EL1", "EL2", "EL3", "EL4", "EL5", "EL6", "RLD")
        val labels = Array(7) { index ->
            tv("${names[index]}\n等待", 12f).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.DKGRAY)
                background = tileBackground(0xFFF2F2F2.toInt())
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    setMargins(dp(1), 0, dp(1), 0)
                }
            }
        }
        electrodeLabels = labels
        val electrodeGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listOf(0 until 4, 4 until 7).forEach { range ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            range.forEach { row.addView(labels[it]) }
            electrodeGrid.addView(row, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(2) })
        }
        box.addView(electrodeGrid)
        val dialog = AlertDialog.Builder(this)
            .setTitle("电极噪声测试")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("通过", null)
            .setNegativeButton("失败", null)
            .create()
        electrodeNoiseDialog = dialog
        dialog.setOnCancelListener { finishElectrodeNoise(false, "未确认电极噪声波形") }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (electrodeNoisePassed && electrodeNoiseSeen.all { it })
                finishElectrodeNoise(true, "七电极正常，三路波形人工确认通过")
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            finishElectrodeNoise(false, "原始波形人工确认不通过")
        }
    }
    private fun battery(): TestStep = step(
        "电池",
        FactoryProtocol.command(FactoryProtocol.KEY_BATTERY),
        0xFF,
        FactoryProtocol.KEY_BATTERY
    ) { p ->
        if (p.payload.size < 6) {
            false to "响应长度不足"
        } else {
            val right = FactoryProtocol.u16(p.payload, 1)
            val left = FactoryProtocol.u16(p.payload, 3)
            val pass = right in batteryMin..batteryMax && left in batteryMin..batteryMax
            pass to "右 ${right}mV / 左 ${left}mV"
        }
    }

    private fun charge(): TestStep = step(
        "充电",
        FactoryProtocol.command(FactoryProtocol.KEY_CHARGE),
        0xFF,
        FactoryProtocol.KEY_CHARGE
    ) { p ->
        if (p.payload.size < 18) {
            false to "响应长度不足"
        } else {
            val status = p.payload[1].toInt() and 0xFF
            val rightVoltage = FactoryProtocol.u16(p.payload, 2)
            val leftVoltage = FactoryProtocol.u16(p.payload, 4)
            val rightCurrent = FactoryProtocol.u16(p.payload, 6)
            val leftCurrent = FactoryProtocol.u16(p.payload, 8)
            val rightFault = FactoryProtocol.u32(p.payload, 10)
            val leftFault = FactoryProtocol.u32(p.payload, 14)
            val pass = status == 1 && rightFault == 0L && leftFault == 0L
            val detail = listOf(
                "status=$status（${chargeStatusDescription(status)}）",
                "右电池电压：${rightVoltage}mV",
                "右充电电流：${rightCurrent}mA",
                "右充电错误：${chargeFaultText(rightFault)}",
                "左电池电压：${leftVoltage}mV",
                "左充电电流：${leftCurrent}mA",
                "左充电错误：${chargeFaultText(leftFault)}"
            ).joinToString(" | ")
            pass to detail
        }
    }
    private fun gsensor():TestStep=step("G-sensor",FactoryProtocol.command(FactoryProtocol.KEY_GSENSOR),0xFF,FactoryProtocol.KEY_GSENSOR){p->if(p.payload.size<8)false to "响应长度不足" else {val x=FactoryProtocol.i16(p.payload,2);val y=FactoryProtocol.i16(p.payload,4);val z=FactoryProtocol.i16(p.payload,6);(x in accXMin..accXMax&&y in accYMin..accYMax&&z in accZMin..accZMax) to "ACC $x,$y,$z"}}
    private fun temp():TestStep=step("温度",FactoryProtocol.command(FactoryProtocol.KEY_TEMP),0xFF,FactoryProtocol.KEY_TEMP){p->if(p.payload.size<4)false to "响应长度不足" else {val ok=p.payload[1].toInt()==1;val v=FactoryProtocol.u16(p.payload,2)/100.0;ok to "%.2f °C".format(Locale.US,v)}}
    private fun ledStep(): TestStep = step(
        "LED",
        FactoryProtocol.command(FactoryProtocol.KEY_LED),
        FactoryProtocol.CMD_FACTORY,
        FactoryProtocol.KEY_LED
    ) { p ->
        if (p.payload.size < 6) {
            false to "LED 状态响应长度不足：${p.payload.size} B"
        } else {
            val states = p.payload.take(6).map { it.toInt() and 255 }
            val pass = states.all { it == 0 }
            pass to "状态=${FactoryProtocol.hex(p.payload)}"
        }
    }
    private fun generic(name:String,key:Int):TestStep=step(name,FactoryProtocol.command(key),0xFF,key){p->val ok=p.payload.isNotEmpty() && (p.payload.last().toInt() and 255)==1;ok to "状态=${p.payload.joinToString(" "){ "%02X".format(it.toInt() and 255)}}"}
    private fun startTest() {
        if (!connected) { error("请先扫描并连接眼镜"); return }
        if (testing) return
        queue.clear()
        queue.add(step("进入厂测", FactoryProtocol.enter(), 0xFF, 0x01) { p -> (p.payload.firstOrNull()?.toInt() == 0) to "设备已进入厂测模式" })
        if (checks["固件版本"]!!.isChecked) queue.add(versionStep("固件版本"))
        if (checks["SN"]!!.isChecked) queue.add(step("SN", FactoryProtocol.command(0x06), 0xFF, 0x06) { p -> true to String(p.payload, Charsets.US_ASCII).trimEnd(0.toChar()) })
        if (checks["蓝牙 MAC"]!!.isChecked) queue.add(step("蓝牙 MAC", FactoryProtocol.command(0x04), 0xFF, 0x04) { p -> true to p.payload.joinToString(":") { "%02X".format(it.toInt() and 255) } })
        if (checks["LED"]?.isChecked == true) queue.add(ledStep())
        if (checks["BLE 非信令"]!!.isChecked) queue.add(generic("BLE 非信令", 0x07))
        if (checks["电池"]!!.isChecked) queue.add(battery())
        if (checks["充电"]!!.isChecked) queue.add(charge())
        if (checks["G-sensor"]!!.isChecked) queue.add(gsensor())
        if (checks["温度"]!!.isChecked) queue.add(temp())
        if (checks["存储 NAND"]!!.isChecked) queue.add(generic("存储 NAND", 0x0D))
        if (checks["VAD"]!!.isChecked) queue.add(generic("VAD", FactoryProtocol.KEY_VAD))
        if (checks["mic能量"]!!.isChecked) queue.addAll(dmicSteps())
        if (checks["PPG"]!!.isChecked) queue.add(generic("PPG", FactoryProtocol.KEY_PPG))
        if (checks["马达"]!!.isChecked) queue.add(generic("马达", 0x0C))
        if (checks["喇叭"]!!.isChecked) queue.add(step("喇叭", FactoryProtocol.command(FactoryProtocol.KEY_SPEAKER, byteArrayOf(1)), 0xFF, FactoryProtocol.KEY_SPEAKER) { p -> (p.payload.lastOrNull()?.toInt() == 0) to "左喇叭响应" })
        if (checks["BioAFE 状态"]!!.isChecked) queue.add(step("BioAFE 状态", FactoryProtocol.command(FactoryProtocol.KEY_BIO, byteArrayOf(2)), 0xFF, FactoryProtocol.KEY_BIO) { p -> (p.payload.size >= 2 && p.payload[1].toInt() == 1) to "ic_type=${p.payload.getOrNull(0)?.toInt()} ic_status=${p.payload.getOrNull(1)?.toInt()}" })
        if (checks["AFE 佩戴"]!!.isChecked) {
            queue.add(step("启动 AFE 佩戴检测", FactoryProtocol.streamStart(), 0x05, 0x02) { true to "已启动，等待佩戴状态" })
            queue.add(afeWearStep())
            queue.add(step("停止 AFE 佩戴检测", FactoryProtocol.streamStop(), 0x05, 0x02) { true to "已停止" })
        }
        queue.add(step("退出厂测", FactoryProtocol.exit(), 0xFF, 0x01) { p -> (p.payload.firstOrNull()?.toInt() == 0) to "设备已退出厂测模式" })
        afeSingleRun = false
        testing = true
        result.setTextColor(Color.BLACK)
        result.text = "结果：测试中"
        nextStep()
    }
    private fun parseAfeConductivity(p: FactoryProtocol.Parsed): Pair<Boolean, String> {
        if (p.payload.size < 3) return false to "导通应答长度不足：${p.payload.size} B"
        val icType = p.payload[0].toInt() and 255
        val icStatus = p.payload[1].toInt() and 255
        val wearStatus = p.payload[2].toInt() and 255
        val pass = icType != 0 && icStatus == 1 && wearStatus == 1
        return pass to "ic_type=$icType ic_status=$icStatus wear_status=$wearStatus（EL1+EL2+RLD）"
    }
    private fun nextStep() {
        if (!testing) return
        if (queue.isEmpty()) {
            testing = false
            if (!afeSingleRun) result.text = "结果：PASS"
            afeSingleRun = false
            append("全部测试 PASS")
            return
        }
        current = queue.removeFirst()
        val c = current!!
        append("TX ${c.name}: ${FactoryProtocol.hex(c.cmd)}")
        if (c.name == "LED") {
            sendLedOnAndPrompt(c)
            return
        }
        if (c.name == "重启" || c.name == "关机" || c.name == "恢复出厂") {
            if (ble.send(c.cmd)) finishStep(true, "${c.name}指令已发送")
            else finishStep(false, "BLE 写入失败")
            return
        }
        if (c.beforeWriteDelayMs > 0) {
            if (c.name != "AFE 佩戴") result.text = "测试中：${c.name}，AFE 预热 ${c.beforeWriteDelayMs / 1000} 秒"
            if (c.name != "AFE 佩戴") append("${c.name}将在 ${c.beforeWriteDelayMs}ms 后发送导通检测指令")
            handler.postDelayed({
                if (!testing || current !== c) return@postDelayed
                if (!ble.send(c.cmd)) {
                    finishStep(false, "BLE 写入失败")
                } else {
                    if (c.name != "AFE 佩戴") result.text = "测试中：${c.name}，等待导通响应"
                    handler.postDelayed({
                        if (testing && current === c) finishStep(false, "等待响应超时")
                    }, c.timeout)
                }
            }, c.beforeWriteDelayMs)
            return
        }
        if (c.name.startsWith("mic能量")) result.text = "测试中：${c.name}"
        if (!ble.send(c.cmd)) { finishStep(false, "BLE 写入失败"); return }
        handler.postDelayed({ if (testing && current === c) finishStep(false, "等待响应超时") }, c.timeout)
    }
    private fun finishStep(pass: Boolean, value: String) {
        val c = current ?: return
        val afeWear = c.name == "AFE 佩戴"
        val afeAux = c.name == "启动 AFE 佩戴检测" || c.name == "停止 AFE 佩戴检测"
        handler.removeCallbacksAndMessages(null)
        if (afeWear) append("AFE 佩戴: ${if (pass) "PASS" else "FAIL"}")
        else if (!afeAux) append("${c.name}: ${if (pass) "PASS" else "FAIL"} - $value")
        if (c.name == "电池") showBatteryVoltage(value, pass)
        if (c.name == "充电") showChargeResult(value, pass)
        if (c.name == "mic能量 静音能量") {
            dmicQuietEnergy = pass to value
        }
        if (c.name == "mic能量 标准声音能量") {
            dmicStandardEnergy = pass to value
        }
        if (c.name.startsWith("mic能量") && (!pass || c.name.endsWith("能量") || c.name == "mic能量 关闭")) {
            showDmicEnergy(
                if (!pass) "FAIL" else if (c.name == "mic能量 关闭") "PASS" else "采集中",
                if (!pass) "${c.name}：$value" else null
            )
        }
        if (electrodeNoiseActive && !pass) {
            finishElectrodeNoise(false, value)
            return
        }
        if (c.name == "喇叭左" || c.name == "喇叭右") {
            if (pass) {
                current = null
                showSpeakerPrompt(if (c.name == "喇叭左") 1 else 2)
            } else {
                finishSpeaker(false, value)
            }
            return
        }
        if (c.name == "电极噪声启动原始流" && pass) {
            current = null
            beginElectrodeNoiseMonitoring()
            return
        }
        if (c.name == "进入厂测") { factoryMode = pass }
        if (c.name == "退出厂测" && pass) { factoryMode = false }
        if (c.name != "进入厂测" && c.name != "退出厂测" && !afeAux) {
            val state = when {
                afeWear -> if (pass) AFE_PASS_TILE_COLOR else AFE_FAIL_TILE_COLOR
                !pass -> FAIL_TILE_COLOR
                electrodeNoiseActive || (c.name.startsWith("mic能量") && queue.isNotEmpty()) -> 0xFFFFE082.toInt()
                else -> 0xFFC8E6C9.toInt()
            }
            setTile(activeTile, state)
        }
        if (c.name == "进入厂测" || c.name == "退出厂测") setFactoryTile(if (pass) 0xFFC8E6C9.toInt() else FAIL_TILE_COLOR)
        // AFE 佩戴只显示最终结果：PASS 绿色，FAIL 红色。
        if (afeWear) {
            result.setTextColor(if (pass) AFE_PASS_TEXT_COLOR else AFE_FAIL_TEXT_COLOR)
            result.text = if (pass) "AFE 佩戴：PASS" else "AFE 佩戴：FAIL"
        }
        if (!pass) {
            testing = false
            queue.clear()
            current = null
            afeSingleRun = false
            if (c.name.contains("AFE 佩戴")) {
                ble.send(FactoryProtocol.streamStop())
                append("AFE 佩戴失败，已发送停止 AFE 采集")
            }
            if (c.name.startsWith("mic能量")) ble.send(FactoryProtocol.command(FactoryProtocol.KEY_DMIC, byteArrayOf(0)))
            if (!afeWear) {
                result.setTextColor(Color.BLACK)
                result.text = "结果：FAIL（${c.name}）"
            }
            if (c.name.startsWith("电极噪声")) {
                ble.send(FactoryProtocol.streamStop())
                ble.send(FactoryProtocol.command(FactoryProtocol.KEY_BIO, byteArrayOf(0)))
            }
            if (c.name == "喇叭左" || c.name == "喇叭右") ble.send(FactoryProtocol.command(FactoryProtocol.KEY_SPEAKER, byteArrayOf(0)))
            return
        }
        current = null
        nextStep()
    }
    private fun showBatteryVoltage(value: String, pass: Boolean) {
        batteryDialog?.dismiss()
        val message = value.replace(" / ", "\n")
        batteryDialog = AlertDialog.Builder(this)
            .setTitle("电池电压 ${if (pass) "PASS" else "FAIL"}")
            .setMessage(message)
            .setPositiveButton("确定", null)
            .create()
        batteryDialog?.show()
    }
    private fun showChargeResult(value: String, pass: Boolean) {
        chargeDialog?.dismiss()
        chargeDialog = AlertDialog.Builder(this)
            .setTitle("充电测试 ${if (pass) "PASS" else "FAIL"}")
            .setMessage(value.replace(" | ", "\n"))
            .setPositiveButton("关闭", null)
            .create()
        chargeDialog?.show()
    }
    private fun chargeStatusDescription(status: Int): String = when (status) {
        0 -> "没充电"
        1 -> "充电中"
        2 -> "充满"
        else -> "未知"
    }
    private fun chargeFaultText(fault: Long): String =
        "fault:0x%X (%s)".format(Locale.US, fault, chargeFaultReason(fault))
    private fun chargeFaultReason(fault: Long): String {
        val protStatus = ((fault ushr 16) and 0xFFFFL).toInt()
        val protAlrt = (fault and 0xFFFFL).toInt()
        fun has(value: Int, bit: Int) = (value and (1 shl bit)) != 0
        return when {
            fault == 0L -> "No fault"
            has(protStatus, 15) -> "Charge watchdog timeout"
            has(protStatus, 14) -> "Overtemperature for charging"
            has(protStatus, 13) -> "Full charge detected"
            has(protStatus, 12) -> "Undertemperature for charging"
            has(protStatus, 11) -> "Overvoltage protection"
            has(protStatus, 10) -> "Overcharge current protection"
            has(protStatus, 9) -> "Q overflow protection"
            has(protStatus, 8) -> "Prequal timeout or leakage fault"
            has(protStatus, 7) -> "charging blocked"
            has(protStatus, 6) -> "Permanent failure"
            has(protStatus, 5) -> "Die overtemperature or charging undervoltage"
            has(protStatus, 4) -> "Overtemperature for discharging"
            has(protStatus, 3) -> "Undervoltage protection"
            has(protStatus, 2) -> "Overdischarge current protection"
            has(protStatus, 1) -> "Discharging blocked or undertemperature"
            has(protStatus, 0) -> "Shutdown event"
            has(protAlrt, 15) -> "Charge watchdog timeout or leakage fault"
            has(protAlrt, 14) -> "Overtemperature for charging"
            has(protAlrt, 13) -> "Full charge detected"
            has(protAlrt, 12) -> "Undertemperature for charging"
            has(protAlrt, 11) -> "Overvoltage protection"
            has(protAlrt, 10) -> "Overcharge current protection"
            has(protAlrt, 9) -> "Q overflow protection"
            has(protAlrt, 6) -> "Temperature region change"
            has(protAlrt, 5) -> "Die overtemperature"
            has(protAlrt, 4) -> "Overtemperature for discharging"
            has(protAlrt, 3) -> "Undervoltage protection"
            has(protAlrt, 2) -> "Overdischarge current protection"
            else -> "Unknown protection fault"
        }
    }
    private fun showDmicEnergy(state: String, failure: String?) {
        val title = "mic能量 $state"
        dmicEnergyDialog?.takeIf { it.isShowing }?.let {
            it.setTitle(title)
            renderDmicEnergyContent(failure)
            return
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        dmicEnergyContent = content
        renderDmicEnergyContent(failure)
        dmicEnergyDialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("确定", null)
            .create()
        dmicEnergyDialog?.show()
    }
    private fun renderDmicEnergyContent(failure: String?) {
        val content = dmicEnergyContent ?: return
        content.removeAllViews()
        addDmicEnergySection(content, "静音能量", dmicQuietEnergy, dmicQuietValues)
        addDmicEnergySection(content, "标准声音能量", dmicStandardEnergy, dmicStandardValues)
        failure?.let { content.addView(tv(it, 13f).apply { setTextColor(0xFFB00020.toInt()) }) }
    }
    private fun addDmicEnergySection(
        root: LinearLayout,
        label: String,
        reading: Pair<Boolean, String>?,
        values: List<Int>?
    ) {
        val status = when {
            reading == null -> "未采集"
            reading.first -> "PASS"
            else -> "FAIL"
        }
        root.addView(tv("$label  $status", 14f).apply {
            setTextColor(if (reading?.first == false) 0xFFB00020.toInt() else Color.BLACK)
            setPadding(dp(8), 0, dp(8), 0)
        })
        if (values != null) root.addView(dmicGlassesDiagram(values))
        if (reading != null) root.addView(tv(reading.second, 16f).apply {
            setTextColor(Color.DKGRAY)
            setPadding(dp(8), 0, dp(8), 0)
        }) else root.addView(tv("暂无数据", 12f).apply { setTextColor(Color.DKGRAY) })
        root.addView(Space(this).apply { minimumHeight = dp(2) })
    }
    private fun dmicGlassesDiagram(values: List<Int>): FrameLayout {
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            minimumHeight = dp(145)
        }
        val glasses = ImageView(this).apply {
            setImageResource(R.drawable.ic_glasses_dmic)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "眼镜麦克风位置示意图"
        }
        frame.addView(glasses, FrameLayout.LayoutParams(dp(140), dp(127), Gravity.CENTER))
        addMicMarker(frame, "MIC3\n${values.getOrElse(2) { 0 }}", Gravity.TOP or Gravity.START, 14)
        addMicMarker(frame, "MIC2\n${values.getOrElse(1) { 0 }}", Gravity.TOP or Gravity.END, 14)
        addMicMarker(frame, "MIC4\n${values.getOrElse(3) { 0 }}", Gravity.TOP or Gravity.START, 96)
        addMicMarker(frame, "MIC1\n${values.getOrElse(0) { 0 }}", Gravity.TOP or Gravity.END, 96)
        return frame
    }
    private fun addMicMarker(frame: FrameLayout, text: String, gravity: Int, top: Int) {
        val marker = tv(text, 14f).apply {
            setTextColor(Color.BLACK)
            setBackgroundColor(0xFFE8F5E9.toInt())
            this.gravity = Gravity.CENTER
            minWidth = dp(62)
        }
        val lp = FrameLayout.LayoutParams(dp(72), dp(46), gravity).apply {
            topMargin = dp(top)
            if (gravity and Gravity.END != 0) rightMargin = dp(2) else leftMargin = dp(2)
        }
        frame.addView(marker, lp)
    }
    private fun stopTest(reason:String){
        if(micPerfActive){finishMicPerformance(false,reason);return}
        if(!testing)return
        if(activeTile=="mic能量") ble.send(FactoryProtocol.command(FactoryProtocol.KEY_DMIC, byteArrayOf(0)))
        testing=false;afeSingleRun=false;queue.clear();current=null
        handler.removeCallbacksAndMessages(null)
        ble.send(FactoryProtocol.exit())
        result.setTextColor(Color.BLACK);result.text="结果：已停止";append(reason)
    }
    override fun onDestroy(){translationPrepId++;translationPreparing=false;releaseEnglishTts();scanDialog?.dismiss();ledDialog?.dismiss();dmicEnergyDialog?.dismiss();if(electrodeNoiseActive)finishElectrodeNoise(false,"页面关闭");if(micPerfActive)finishMicPerformance(false,"页面关闭");if(meetingLive)stopMeetingLive("页面关闭");stopTranslationMode("页面关闭");closeOpusRecorder();stopTest("页面关闭");ble.disconnect();super.onDestroy()}
}
