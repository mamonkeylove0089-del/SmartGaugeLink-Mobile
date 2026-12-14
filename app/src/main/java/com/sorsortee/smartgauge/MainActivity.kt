package com.sorsortee.smartgauge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Locale
import java.security.MessageDigest

private val Bg = Color(0xFF070B14)
private val Panel = Color(0xFF111B2B)
private val Cyan = Color(0xFF16C8F3)
private val Muted = Color(0xFF8EA3B8)

class MainActivity : ComponentActivity() {
    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private val foundDevices = mutableStateListOf<BluetoothDevice>()
    private val bleStatus = mutableStateOf("ยังไม่เชื่อมต่อ")
    private val gpsText = mutableStateOf("รออนุญาต GPS")
    private val speedText = mutableStateOf("--")
    private val fileName = mutableStateOf("ยังไม่ได้เลือกไฟล์")
    private val fileInfo = mutableStateOf("เลือกไฟล์เพื่อดูขนาดและ SHA-256")
    private val fileValid = mutableStateOf(false)
    private val selectedTab = mutableStateOf("HOME")
    private val selectedHonda = mutableStateOf("ยังไม่ได้เลือกรุ่น")
    private val selectedYear = mutableStateOf("ไม่ระบุ")
    private val ecuCode = mutableStateOf("")
    private var locationManager: LocationManager? = null
    private var locationListener: LocationListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Cyan, background = Bg, surface = Panel,
                onBackground = Color.White, onSurface = Color.White
            )) {
                SmartGaugeScreen(
                    bleStatus = bleStatus.value,
                    devices = foundDevices.toList(),
                    gpsText = gpsText.value,
                    speedText = speedText.value,
                    fileName = fileName.value,
                    fileInfo = fileInfo.value,
                    fileValid = fileValid.value,
                    selectedTab = selectedTab.value,
                    selectedHonda = selectedHonda.value,
                    selectedYear = selectedYear.value,
                    ecuCode = ecuCode.value,
                    onHonda = { selectedHonda.value = it },
                    onYear = { selectedYear.value = it },
                    onEcuCode = { ecuCode.value = it },
                    onTab = { selectedTab.value = it },
                    onScan = { requestBleAndScan() },
                    onConnect = { connectDevice(it) },
                    onGps = { requestGps() },
                    onPickFile = { pickBinLauncher.launch(arrayOf("*/*")) }
                )
            }
        }
    }

    private val pickBinLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                }
                fileName.value = name ?: "เลือกไฟล์แล้ว"
                // Inspect file locally only. No ECU commands are sent.
                try {
                    contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                val isBin = (name ?: "").lowercase(Locale.ROOT).endsWith(".bin")
                try {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes != null) {
                        val hash = MessageDigest.getInstance("SHA-256")
                            .digest(bytes).joinToString("") { "%02x".format(it) }
                        fileValid.value = isBin && bytes.isNotEmpty()
                        fileInfo.value = "ชนิดไฟล์: ${if (isBin) "BIN" else "ไม่ใช่ BIN"} • ขนาด: ${bytes.size} bytes\\nSHA-256: $hash"
                    } else {
                        fileValid.value = false
                        fileInfo.value = "อ่านไฟล์ไม่สำเร็จ"
                    }
                } catch (e: Exception) {
                    fileValid.value = false
                    fileInfo.value = "ตรวจสอบไฟล์ไม่สำเร็จ: ${e.message ?: "unknown"}"
                }
            }
        }

    private fun hasPermission(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) startBleScan()
            else bleStatus.value = "ยังไม่ได้รับสิทธิ์ Bluetooth"
        }

    private fun requestBleAndScan() {
        val needed = if (Build.VERSION.SDK_INT >= 31) arrayOf(
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT
        ) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = needed.filterNot { hasPermission(it) }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
        else startBleScan()
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            bleStatus.value = "กรุณาเปิด Bluetooth"
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            bleStatus.value = "ไม่พบ BLE Scanner"; return
        }
        foundDevices.clear()
        bleStatus.value = "กำลังค้นหา SmartGauge..."
        scanning = true
        scanner.startScan(scanCallback)
        window.decorView.postDelayed({
            if (scanning) {
                try { scanner.stopScan(scanCallback) } catch (_: Exception) {}
                scanning = false
                if (foundDevices.isEmpty()) bleStatus.value = "ไม่พบอุปกรณ์ SmartGauge"
                else bleStatus.value = "พบ ${foundDevices.size} อุปกรณ์"
            }
        }, 12000)
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = try { device.name ?: result.scanRecord?.deviceName ?: "" } catch (_: Exception) { "" }
            if (name.contains("SmartGauge", true) && foundDevices.none { it.address == device.address }) {
                foundDevices.add(device)
            }
        }
        override fun onScanFailed(errorCode: Int) { bleStatus.value = "BLE Scan error: $errorCode" }
    }

    @SuppressLint("MissingPermission")
    private fun connectDevice(device: BluetoothDevice) {
        bleStatus.value = "กำลังเชื่อมต่อ ${device.address}"
        gatt?.close()
        gatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                runOnUiThread {
                    bleStatus.value = if (newState == BluetoothProfile.STATE_CONNECTED) {
                        "เชื่อมต่อแล้ว • กำลังค้นหา Services"
                    } else "การเชื่อมต่อหลุด"
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                runOnUiThread {
                    bleStatus.value = if (status == BluetoothGatt.GATT_SUCCESS)
                        "เชื่อมต่อ BLE แล้ว • พบ ${g.services.size} Services"
                    else "อ่าน BLE Services ไม่สำเร็จ"
                }
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    private val gpsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startGps() else gpsText.value = "ไม่ได้รับสิทธิ์ตำแหน่ง"
        }

    private fun requestGps() {
        if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) startGps()
        else gpsPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        locationManager = lm
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            gpsText.value = "กรุณาเปิด Location / GPS"; return
        }
        locationListener?.let { try { lm.removeUpdates(it) } catch (_: Exception) {} }
        val listener = LocationListener { loc: Location ->
            speedText.value = String.format(Locale.US, "%.1f", loc.speed * 3.6f)
            gpsText.value = "GPS FIX • ±${loc.accuracy.toInt()} m"
        }
        locationListener = listener
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, Looper.getMainLooper())
        gpsText.value = "กำลังรับสัญญาณ GPS..."
    }

    override fun onDestroy() {
        super.onDestroy()
        try { locationListener?.let { locationManager?.removeUpdates(it) } } catch (_: Exception) {}
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
    }
}

@Composable
private fun SmartGaugeScreen(
    bleStatus: String, devices: List<BluetoothDevice>, gpsText: String, speedText: String,
    fileName: String, fileInfo: String, fileValid: Boolean, selectedTab: String, selectedHonda: String, selectedYear: String, ecuCode: String,
    onHonda: (String) -> Unit, onYear: (String) -> Unit, onEcuCode: (String) -> Unit, onTab: (String) -> Unit,
    onScan: () -> Unit, onConnect: (BluetoothDevice) -> Unit, onGps: () -> Unit, onPickFile: () -> Unit
) {
    val tabs = listOf("HOME", "HONDA GARAGE", "ECU FLASH", "GPS RACING", "LIVE DATA")
    Surface(Modifier.fillMaxSize(), color = Bg) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("SmartGauge", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Black)
            Text("MOTERSPEED  •  BY SORSORTEE", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tabs.forEach { tab ->
                    FilterChip(selected = selectedTab == tab, onClick = { onTab(tab) },
                        label = { Text(tab, fontSize = 10.sp) })
                }
            }
            Spacer(Modifier.height(14.dp))
            when (selectedTab) {
                "HONDA GARAGE" -> {
                    HondaGaragePanel(
                        selectedHonda = selectedHonda,
                        selectedYear = selectedYear,
                        ecuCode = ecuCode,
                        onHonda = onHonda,
                        onYear = onYear,
                        onEcuCode = onEcuCode
                    )
                }
                "HOME" -> {
                    CardPanel("BLE CONNECTION", bleStatus) {
                        Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) { Text("ค้นหา ESP32 SmartGauge") }
                        devices.forEach { device ->
                            val label = try { device.name ?: device.address } catch (_: Exception) { device.address }
                            OutlinedButton(onClick = { onConnect(device) }, modifier = Modifier.fillMaxWidth()) {
                                Text("เชื่อมต่อ $label")
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    CardPanel("GPS STATUS", gpsText) {
                        Text(speedText, color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold)
                        Text("km/h", color = Muted)
                        Button(onClick = onGps, modifier = Modifier.fillMaxWidth()) { Text("เริ่มอ่าน GPS จากโทรศัพท์") }
                    }
                }
                "ECU FLASH" -> {
                    CardPanel("ECU FILE MANAGER", "เลือกไฟล์ BIN จากโทรศัพท์") {
                        Text(fileName, color = Cyan)
                        Text(fileInfo, color = Muted, fontSize = 10.sp)
                        Text(if (fileValid) "ไฟล์เป็น .BIN และอ่านได้ในเครื่อง" else "ยังไม่ผ่านการตรวจสอบไฟล์ BIN", color = if (fileValid) Color(0xFF63DDAA) else Color(0xFFFFC857), fontSize = 11.sp)
                        Button(onClick = onPickFile, modifier = Modifier.fillMaxWidth()) { Text("เลือกไฟล์ .BIN") }
                        Spacer(Modifier.height(8.dp))
                        Text("สถานะ: ECU FLASH ถูกล็อกไว้", color = Color(0xFFFFC857), fontWeight = FontWeight.Bold)
                        Text("ยังไม่ทราบปีรถ / รหัส ECU / โปรโตคอลการเขียน จึงยังไม่ส่งคำสั่งไปยัง ECU", color = Muted, fontSize = 12.sp)
                        Text("ก่อนเปิดใช้ต้องยืนยันชนิด ECU, ขนาดไฟล์, checksum, วิธีสำรองไฟล์เดิม และขั้นตอนกู้คืน", color = Muted, fontSize = 12.sp)
                        Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) { Text("เริ่ม ECU FLASH (ยังไม่พร้อมใช้งาน)") }
                    }
                }
                "GPS RACING" -> {
                    CardPanel("GPS RACING", gpsText) {
                        Text(speedText, color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.Black)
                        Text("km/h • GPS PHONE", color = Cyan)
                        Button(onClick = onGps, modifier = Modifier.fillMaxWidth()) { Text("เริ่ม GPS") }
                        Text("ขั้นต่อไป: จับเวลา 0–60 / 0–100, 201 m / 402 m และบันทึกเส้นทาง", color = Muted, fontSize = 12.sp)
                    }
                }
                else -> {
                    CardPanel("LIVE DATA", "รอข้อมูลจาก ECU ผ่าน BLE") {
                        listOf("RPM", "SPEED", "TPS", "COOLANT", "INTAKE", "BATTERY").forEach {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(it, color = Muted); Text("--", color = Color.White)
                            }
                            Divider(color = Color(0xFF26364A))
                        }
                        Text("ยังไม่แสดงค่าจำลองเป็นค่าจริง ต้องผูกกับ BLE protocol และ ECU profile ที่ตรวจสอบแล้ว", color = Muted, fontSize = 11.sp)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Text("HONDA MULTI-MODEL • ECU PROFILE: VERIFY PER VEHICLE", color = Muted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun CardPanel(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Muted, fontSize = 12.sp)
            content()
        }
    }
}


@Composable
private fun HondaGaragePanel(
    selectedHonda: String,
    selectedYear: String,
    ecuCode: String,
    onHonda: (String) -> Unit,
    onYear: (String) -> Unit,
    onEcuCode: (String) -> Unit
) {
    val models = listOf(
        "Wave 110i", "Wave 125i", "Dream", "Super Cub",
        "Click 110/125/150/160", "Scoopy", "PCX 125/150/160",
        "ADV 150/160/350", "Forza", "Lead", "Giorno+",
        "MSX125 / Grom", "CBR150R", "CBR250RR", "CB300R",
        "CB500 Series", "CB650 Series", "Africa Twin",
        "รถ Honda รุ่นอื่น"
    )
    var showModels by remember { mutableStateOf(false) }
    var year by remember { mutableStateOf(selectedYear) }
    var code by remember { mutableStateOf(ecuCode) }

    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("HONDA GARAGE", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("เลือกข้อมูลรถเพื่อจับคู่ ECU Profile", color = Muted, fontSize = 12.sp)

            OutlinedButton(onClick = { showModels = true }, modifier = Modifier.fillMaxWidth()) {
                Text("รุ่นรถ: $selectedHonda")
            }
            OutlinedTextField(
                value = year,
                onValueChange = { year = it; onYear(it) },
                label = { Text("ปีรถ / Model year") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = code,
                onValueChange = { code = it; onEcuCode(it) },
                label = { Text("รหัส ECU / Part number") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Text("ECU PROFILE STATUS", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            Text(
                if (selectedHonda == "ยังไม่ได้เลือกรุ่น" || code.isBlank())
                    "ยังไม่ยืนยัน ECU • ใช้ได้เฉพาะเมนู GPS และ BLE พื้นฐาน"
                else
                    "ข้อมูลรถถูกบันทึกแล้ว • ต้องตรวจสอบรหัส ECU และโปรโตคอลก่อนเปิดคำสั่งอ่าน/เขียน",
                color = Color(0xFFFFC857), fontSize = 12.sp
            )
            Text(
                "รองรับการเพิ่มโปรไฟล์ Honda แบบแยกตามรุ่น ปี ECU และโปรโตคอล ไม่ใช้ไฟล์จูนหรือคำสั่งเขียน ECU ชุดเดียวกับรถทุกรุ่น",
                color = Muted, fontSize = 12.sp
            )
            if (showModels) {
                AlertDialog(
                    onDismissRequest = { showModels = false },
                    title = { Text("เลือกรุ่น Honda") },
                    text = {
                        LazyColumn(Modifier.heightIn(max = 420.dp)) {
                            items(models) { model ->
                                TextButton(
                                    onClick = { onHonda(model); showModels = false },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(model, modifier = Modifier.fillMaxWidth()) }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showModels = false }) { Text("ปิด") }
                    }
                )
            }
        }
    }
}
