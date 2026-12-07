package com.example.btscanner

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.*
import android.location.LocationManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.delay
import kotlin.math.*

data class Device(val name: String?, val address: String, val rssi: Float, val seen: Long)

private val Gold = Color(0xFFFFD21F)
private val Cyan = Color(0xFF00E5FF)
private val Panel = Color(0xCC0C0F16)

@SuppressLint("MissingPermission")
class MainActivity : ComponentActivity(), SensorEventListener {
    private val devices = mutableStateMapOf<String, Device>()
    private var scanning by mutableStateOf(false)
    private var status by mutableStateOf("اضغط لبدء البحث")
    private var tab by mutableIntStateOf(0)
    private var target by mutableStateOf<String?>(null)
    private var heading by mutableFloatStateOf(0f)
    private val sectors = mutableStateMapOf<Int, Float>()
    private val bearings = mutableStateMapOf<String, Float>()
    private var favorites by mutableStateOf(setOf<String>())
    private var ref by mutableFloatStateOf(-59f)
    private var env by mutableFloatStateOf(2.5f)

    private val prefs by lazy { getSharedPreferences("bt", MODE_PRIVATE) }
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val adapter: BluetoothAdapter?
        get() = getSystemService(BluetoothManager::class.java)?.adapter

    private val permissions =
        if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasPermissions()) startScan() else {
                status = "امنح الأذونات من إعدادات التطبيق"
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }

    private val enableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) startScan() else status = "البلوتوث مغلق"
        }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (result.rssi == 127) return
            val a = result.device.address
            val old = devices[a]
            val name = result.scanRecord?.deviceName
                ?: (if (hasPermissions()) result.device.name else null) ?: old?.name
            val rssi = old?.let { it.rssi * 0.75f + result.rssi * 0.25f } ?: result.rssi.toFloat()
            devices[a] = Device(name, a, rssi, SystemClock.elapsedRealtime())
            if (a == target && tab == 2) {
                val s = (heading / 30).toInt() % 12
                sectors[s] = sectors[s]?.let { (it + result.rssi) / 2 } ?: result.rssi.toFloat()
                if (sectors.size >= 8) bearings[a] = sectors.maxBy { it.value }.key * 30f + 15f
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            status = "فشل البحث (رمز $errorCode)"
        }
    }

    private fun hasPermissions() =
        permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun startScan() {
        if (scanning) return
        if (!hasPermissions()) return permissionLauncher.launch(permissions)
        val bt = adapter ?: run { status = "الجهاز لا يدعم البلوتوث"; return }
        if (!bt.isEnabled) return enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        if (Build.VERSION.SDK_INT < 31 &&
            !LocationManagerCompat.isLocationEnabled(getSystemService(LocationManager::class.java))
        ) {
            status = "فعّل خدمة الموقع ثم أعد المحاولة"
            return
        }
        val scanner = bt.bluetoothLeScanner ?: run { status = "تعذر تشغيل الماسح"; return }
        devices.clear()
        scanning = true
        status = "جارٍ البحث"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    }

    private fun stopScan() {
        if (!scanning) return
        if (hasPermissions()) adapter?.bluetoothLeScanner?.stopScan(callback)
        scanning = false
        status = "توقف البحث"
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        sensors.unregisterListener(this)
        super.onPause()
    }

    override fun onStop() {
        stopScan()
        super.onStop()
    }

    override fun onSensorChanged(e: SensorEvent) {
        val m = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(m, e.values)
        val o = SensorManager.getOrientation(m, FloatArray(3))
        heading = (Math.toDegrees(o[0].toDouble()).toFloat() + 360) % 360
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun distance(d: Device) = 10f.pow((ref - d.rssi) / (10 * env))
    private fun meters(d: Device) = "≈ %.1f م".format(distance(d))
    private fun title(d: Device) = (if (d.address in favorites) "★ " else "") + (d.name ?: "جهاز غير معروف")
    private fun sorted() = devices.values.sortedWith(
        compareByDescending<Device> { it.address in favorites }.thenByDescending { it.rssi })

    private fun select(a: String) {
        target = a
        sectors.clear()
        tab = 2
    }

    private fun share() {
        val text = sorted().joinToString("\n") { "${title(it)} | ${it.address} | ${it.rssi.toInt()} dBm | ${meters(it)}" }
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "مشاركة"))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        favorites = prefs.getStringSet("fav", emptySet())!!.toSet()
        ref = prefs.getFloat("ref", -59f)
        setContent {
            MaterialTheme(darkColorScheme(primary = Gold, onPrimary = Color.Black, secondary = Cyan)) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { App() }
            }
        }
    }

    @Composable
    private fun Background(id: Int) {
        Image(painterResource(id), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }

    @Composable
    private fun App() {
        var splash by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) { delay(1200); splash = false }
        LaunchedEffect(scanning) {
            while (scanning) {
                delay(1000)
                val now = SystemClock.elapsedRealtime()
                devices.values.filter { now - it.seen > 15000 }.forEach { devices.remove(it.address) }
            }
        }
        if (splash) return Background(R.drawable.bg_splash)

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Background(listOf(R.drawable.bg_radar, R.drawable.bg_list, R.drawable.bg_track, R.drawable.bg_report)[tab])
            Box(Modifier.fillMaxSize().background(Color(0x66000000)))
            Column(Modifier.safeDrawingPadding()) {
                Column(Modifier.weight(1f).padding(12.dp)) {
                    Text("$status — الأجهزة: ${devices.size}", color = Color.White)
                    when (tab) {
                        0 -> RadarPage()
                        1 -> ListPage()
                        2 -> TrackPage()
                        else -> ReportPage()
                    }
                }
                Button({ if (scanning) stopScan() else startScan() }, Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Text(if (scanning) "إيقاف" else "بدء البحث")
                }
                NavigationBar(containerColor = Panel) {
                    listOf("📡" to "الرادار", "📋" to "الأجهزة", "🎯" to "التتبع", "📊" to "التقرير")
                        .forEachIndexed { i, (icon, label) ->
                            NavigationBarItem(tab == i, { tab = i }, { Text(icon) }, label = { Text(label) })
                        }
                }
            }
        }
    }

    @Composable
    private fun RadarPage() {
        var range by remember { mutableFloatStateOf(10f) }
        val sweep by rememberInfiniteTransition(label = "r").animateFloat(
            0f, 360f, infiniteRepeatable(tween(3000, easing = LinearEasing)), label = "s")
        val points = remember { mutableMapOf<String, Offset>() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5f, 10f, 30f).forEach { FilterChip(range == it, { range = it }, { Text("${it.toInt()} م") }) }
        }
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f).pointerInput(Unit) {
            detectTapGestures { tap ->
                points.minByOrNull { (it.value - tap).getDistance() }
                    ?.takeIf { (it.value - tap).getDistance() < 32.dp.toPx() }?.let { select(it.key) }
            }
        }) {
            val r = size.width / 2 - 8.dp.toPx()
            val paint = android.graphics.Paint().apply {
                color = android.graphics.Color.WHITE
                textSize = 11.sp.toPx()
                textAlign = android.graphics.Paint.Align.CENTER
            }
            drawCircle(Panel, r)
            for (i in 1..4) {
                drawCircle(Cyan.copy(alpha = 0.45f), r * i / 4, style = Stroke(1.dp.toPx()))
                drawContext.canvas.nativeCanvas.drawText("%.1f م".format(range * i / 4), center.x, center.y - r * i / 4 + paint.textSize, paint)
            }
            drawArc(Cyan.copy(alpha = 0.22f), sweep - 50, 50f, true, center - Offset(r, r), androidx.compose.ui.geometry.Size(r * 2, r * 2))
            drawCircle(Color.White, 5.dp.toPx())
            points.clear()
            devices.values.forEach { d ->
                val real = bearings[d.address]
                val deg = real?.let { it - heading - 90 } ?: (d.address.hashCode().mod(360)).toFloat()
                val rad = Math.toRadians(deg.toDouble())
                val len = r * (distance(d) / range).coerceIn(0.08f, 1f)
                val p = center + Offset((cos(rad) * len).toFloat(), (sin(rad) * len).toFloat())
                points[d.address] = p
                drawCircle(if (real != null) Gold else Cyan, 7.dp.toPx(), p)
                drawContext.canvas.nativeCanvas.drawText((d.name ?: d.address.takeLast(5)).take(12), p.x, p.y - 10.dp.toPx(), paint)
            }
        }
        Text("المسافة تقديرية. النقاط الزرقاء زاويتها رمزية، والذهبية قيس اتجاهها من صفحة التتبع.", color = Color.White)
    }

    @Composable
    private fun DeviceCard(d: Device) {
        Card(Modifier.fillMaxWidth().clickable { select(d.address) }, colors = CardDefaults.cardColors(Panel)) {
            Column(Modifier.padding(12.dp)) {
                Text(title(d), color = Gold)
                Text("${d.address}  •  ${d.rssi.toInt()} dBm  •  ${meters(d)}")
                LinearProgressIndicator({ ((d.rssi + 100) / 60).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            }
        }
    }

    @Composable
    private fun ListPage() {
        var query by remember { mutableStateOf("") }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("بحث بالاسم أو العنوان") }, singleLine = true)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(sorted().filter { "${it.name} ${it.address}".contains(query, true) }, key = { it.address }) { DeviceCard(it) }
        }
    }

    @Composable
    private fun TrackPage() {
        val d = devices[target] ?: return Text("اختر جهازاً من الرادار أو القائمة (أو انتظر ظهور إشارته).", color = Color.White)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            DeviceCard(d)
            Text(meters(d), color = Gold, fontSize = 48.sp)
            val b = bearings[d.address]
            if (b == null) Text("لمعرفة الاتجاه: أمسك الهاتف أفقياً قريباً من صدرك ودُر ببطء دورة كاملة (${sectors.size}/8)", color = Color.White)
            else {
                Canvas(Modifier.size(140.dp)) {
                    drawCircle(Panel)
                    val a = Math.toRadians((b - heading - 90).toDouble())
                    drawLine(Gold, center, center + Offset(cos(a).toFloat(), sin(a).toFloat()) * (size.width * 0.4f), 8.dp.toPx(), StrokeCap.Round)
                }
                Text("اتجاه تقريبي لأقوى إشارة (أعلى السهم = أمامك)", color = Color.White)
            }
            Button({ sectors.clear(); bearings.remove(d.address) }) { Text("إعادة قياس الاتجاه") }
            Button({
                favorites = if (d.address in favorites) favorites - d.address else favorites + d.address
                prefs.edit().putStringSet("fav", favorites).apply()
            }) { Text("المفضلة ★") }
            Button({ ref = d.rssi; prefs.edit().putFloat("ref", ref).apply() }) { Text("معايرة: الجهاز الآن على بعد 1 متر") }
        }
    }

    @Composable
    private fun ReportPage() {
        Card(colors = CardDefaults.cardColors(Panel)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("أجهزة قريبة (أقل من 2 م): ${devices.values.count { distance(it) < 2 }}")
                Text("أجهزة لها اسم: ${devices.values.count { it.name != null }}")
                Text("أقرب جهاز: ${devices.values.maxByOrNull { it.rssi }?.let { title(it) } ?: "-"}")
                Text("معامل البيئة: %.1f (مفتوح 2 ← جدران 4)".format(env))
                Slider(env, { env = it }, valueRange = 2f..4f)
                Button({ share() }, enabled = devices.isNotEmpty()) { Text("مشاركة التقرير") }
            }
        }
    }
}
