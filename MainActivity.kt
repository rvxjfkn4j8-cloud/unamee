package com.unly.optimization

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.pow
import kotlin.math.sqrt

// ── Цвета ─────────────────────────────────────────────
private val Bg = Color(0xFF070A14)
private val Card = Color(0xFF121935)
private val CardHi = Color(0xFF18204A)
private val TextC = Color(0xFFEAF0FF)
private val Mut = Color(0xFF8893BE)
private val Cyan = Color(0xFF27E5FF)
private val Blue = Color(0xFF3B82F6)
private val Violet = Color(0xFF8B5CF6)
private val Green = Color(0xFF33E39A)
private val Amber = Color(0xFFFFB23E)
private val Line = Color(0x24788CDC)

// DNS без AdGuard / Google / Cloudflare / Quad9
data class Dns(val name: String, val ip: String)
private val DNS_LIST = listOf(
    Dns("OpenDNS", "208.67.222.222"),
    Dns("Yandex DNS", "77.88.8.8"),
    Dns("Comodo Secure", "8.26.56.26"),
    Dns("ControlD", "76.76.2.0"),
    Dns("Mullvad", "194.242.2.2"),
    Dns("DNS.Watch", "84.200.69.80"),
)

// Игровые регионы — реальные региональные дата-центры (TCP/443).
// Пинг до ближайшего = реалистичный прокси игрового пинга.
data class Region(val name: String, val host: String)
private val REGIONS = listOf(
    Region("Франкфурт (EU)", "s3.eu-central-1.amazonaws.com"),
    Region("Ирландия (EU)", "s3.eu-west-1.amazonaws.com"),
    Region("Вирджиния (US-E)", "s3.us-east-1.amazonaws.com"),
    Region("Калифорния (US-W)", "s3.us-west-1.amazonaws.com"),
    Region("Сингапур", "s3.ap-southeast-1.amazonaws.com"),
    Region("Токио", "s3.ap-northeast-1.amazonaws.com"),
    Region("Мумбаи", "s3.ap-south-1.amazonaws.com"),
    Region("Бахрейн (ME)", "s3.me-south-1.amazonaws.com"),
)

private val STAGES = listOf(
    "Поиск игровых серверов…", "Замер по регионам…", "Выбор лучшего сервера…",
    "Замер DNS…", "Подбор лучшего DNS…", "Готово"
)

data class GameApp(val name: String, val pkg: String, val icon: ImageBitmap)
data class PingStat(val avg: Double?, val jitter: Double, val loss: Int)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme(background = Bg)) { UnlyApp() } }
    }
}

// ── РЕАЛЬНЫЙ замер: TCP-подключение и время round-trip ──
private suspend fun tcpPing(host: String, port: Int, timeoutMs: Int = 2000): Long? =
    withContext(Dispatchers.IO) {
        try {
            Socket().use { s ->
                val start = System.nanoTime()
                s.connect(InetSocketAddress(host, port), timeoutMs)
                (System.nanoTime() - start) / 1_000_000
            }
        } catch (e: Exception) { null }
    }

private fun loadInstalledGames(pm: PackageManager): List<GameApp> {
    val apps = try { pm.getInstalledApplications(PackageManager.GET_META_DATA) } catch (e: Exception) { emptyList() }
    return apps.filter { info ->
        val isGame = info.category == ApplicationInfo.CATEGORY_GAME
        @Suppress("DEPRECATION")
        val legacyGame = (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        (isGame || legacyGame) && pm.getLaunchIntentForPackage(info.packageName) != null
    }.mapNotNull { info ->
        try {
            GameApp(
                name = pm.getApplicationLabel(info).toString(),
                pkg = info.packageName,
                icon = pm.getApplicationIcon(info).toImageBitmap()
            )
        } catch (e: Exception) { null }
    }.sortedBy { it.name.lowercase() }
}

private fun Drawable.toImageBitmap(size: Int = 144): ImageBitmap {
    if (this is BitmapDrawable && bitmap != null) {
        return Bitmap.createScaledBitmap(bitmap, size, size, true).asImageBitmap()
    }
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    setBounds(0, 0, canvas.width, canvas.height)
    draw(canvas)
    return bmp.asImageBitmap()
}

private suspend fun measure(host: String, port: Int, samples: Int): PingStat {
    val times = ArrayList<Long>(); var lost = 0
    repeat(samples) {
        val t = tcpPing(host, port, 2000)
        if (t != null) times.add(t) else lost++
        delay(40)
    }
    val avg = if (times.isNotEmpty()) times.average() else null
    val jit = if (times.size > 1) sqrt(times.map { (it.toDouble() - avg!!).pow(2.0) }.average()) else 0.0
    return PingStat(avg, jit, lost * (100 / samples))
}

@Composable
fun UnlyApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf("idle") } // idle | boosting | optimized
    var ping by remember { mutableStateOf<Int?>(null) }
    var jitter by remember { mutableStateOf<Int?>(null) }
    var loss by remember { mutableStateOf<Double?>(null) }
    var progress by remember { mutableStateOf(0f) }
    var stage by remember { mutableStateOf(0) }
    var dns by remember { mutableStateOf(0) }
    var dnsLat by remember { mutableStateOf<Map<Int, Int?>>(emptyMap()) }
    var regionLat by remember { mutableStateOf<Map<Int, Int?>>(emptyMap()) }
    var bestRegion by remember { mutableStateOf<Int?>(null) }
    var showGames by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<GameApp?>(null) }

    var games by remember { mutableStateOf<List<GameApp>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }

    LaunchedEffect(showGames) {
        if (showGames) {
            scanning = true
            games = withContext(Dispatchers.IO) { loadInstalledGames(context.packageManager) }
            scanning = false
        }
    }

    val accent = when (status) { "optimized" -> Green; "boosting" -> Amber; else -> Cyan }

    fun startBoost(g: GameApp) {
        chosen = g; showGames = false
        status = "boosting"; progress = 0f; stage = 0
        regionLat = emptyMap(); dnsLat = emptyMap(); bestRegion = null
        ping = null; jitter = null; loss = null
        scope.launch {
            // 1) Игровые серверы по регионам (порт 443)
            val rs = HashMap<Int, PingStat>(); val rSamp = 3
            for (i in REGIONS.indices) {
                stage = if (i < REGIONS.size - 1) 1 else 2
                val st = measure(REGIONS[i].host, 443, rSamp)
                rs[i] = st
                regionLat = rs.mapValues { it.value.avg?.toInt() }
                rs.entries.filter { it.value.avg != null }.minByOrNull { it.value.avg!! }
                    ?.let { ping = it.value.avg!!.toInt() }
                progress = (i + 1).toFloat() / REGIONS.size * 60f
            }
            val bestR = rs.entries.filter { it.value.avg != null }.minByOrNull { it.value.avg!! }
            if (bestR != null) {
                bestRegion = bestR.key
                ping = bestR.value.avg!!.toInt()
                jitter = bestR.value.jitter.toInt().coerceAtLeast(0)
            }

            // 2) DNS (порт 53)
            stage = 3
            val ds = HashMap<Int, PingStat>(); val dSamp = 2
            for (i in DNS_LIST.indices) {
                stage = if (i < DNS_LIST.size - 1) 3 else 4
                ds[i] = measure(DNS_LIST[i].ip, 53, dSamp)
                dnsLat = ds.mapValues { it.value.avg?.toInt() }
                progress = 60f + (i + 1).toFloat() / DNS_LIST.size * 40f
            }
            ds.entries.filter { it.value.avg != null }.minByOrNull { it.value.avg!! }
                ?.let { dns = it.key }

            val allLoss = rs.values.map { it.loss } + ds.values.map { it.loss }
            loss = (allLoss.average() * 10).toInt() / 10.0
            stage = 5
            status = "optimized"
        }
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 20.dp, bottom = 32.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(14.dp))
                        .background(Brush.linearGradient(listOf(Cyan, Violet))),
                    contentAlignment = Alignment.Center
                ) { Text("U", color = Color(0xFF06122A), fontWeight = FontWeight.Black, fontSize = 19.sp) }
                Spacer(Modifier.width(11.dp))
                Column {
                    Text("Unly Optimization", color = TextC, fontWeight = FontWeight.Black, fontSize = 17.sp)
                    Text("Real Ping Booster", color = Mut, fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                StatusPill(status, accent)
            }

            Spacer(Modifier.height(24.dp))

            BoostButton(status, progress, accent, chosen) {
                if (status == "optimized") {
                    status = "idle"; ping = null; jitter = null; loss = null; progress = 0f
                    chosen = null; dnsLat = emptyMap(); regionLat = emptyMap(); bestRegion = null
                } else if (status == "idle") showGames = true
            }

            Spacer(Modifier.height(16.dp))

            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(ping?.toString() ?: "—", color = accent, fontSize = 46.sp, fontWeight = FontWeight.Black)
                Text(" ms", color = Mut, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                when (status) {
                    "boosting" -> "${chosen?.name?.let { "$it · " } ?: ""}${STAGES[stage]}"
                    "optimized" -> {
                        val r = bestRegion?.let { REGIONS[it].name } ?: "—"
                        "${chosen?.name?.let { "$it · " } ?: ""}ближайший сервер: $r"
                    }
                    else -> "Нажмите СТАРТ для замера"
                },
                color = Mut, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            Spacer(Modifier.height(16.dp))

            val stab = if (loss != null && jitter != null)
                (100 - loss!! - jitter!! / 3.0).coerceIn(0.0, 100.0).toInt() else null
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Джиттер", jitter?.let { "$it ms" } ?: "—", (jitter ?: 99) < 25, Modifier.weight(1f))
                Stat("Потери", loss?.let { "$it%" } ?: "—", (loss ?: 99.0) < 5, Modifier.weight(1f))
                Stat("Стабильн.", stab?.let { "$it%" } ?: "—", (stab ?: 0) > 85, Modifier.weight(1f))
            }

            Spacer(Modifier.height(20.dp))
            SectionTitle("Игровые серверы · пинг по регионам")
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                val bestIdx = regionLat.filterValues { it != null }.minByOrNull { it.value!! }?.key
                REGIONS.forEachIndexed { i, r ->
                    LatRow(r.name, r.host, regionLat[i], i == bestIdx, i == bestRegion)
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionTitle("DNS · реальная задержка")
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                val bestIdx = dnsLat.filterValues { it != null }.minByOrNull { it.value!! }?.key
                DNS_LIST.forEachIndexed { i, d ->
                    DnsRow(d, i == dns, dnsLat[i], i == bestIdx) { dns = i }
                }
            }
            Text("AdGuard, Google, Cloudflare и Quad9 исключены. Пинг измеряется реально (TCP round-trip).",
                color = Mut, fontSize = 11.sp, modifier = Modifier.padding(vertical = 8.dp))

            RoundedButton("Как включить выбранный DNS (Private DNS)", Mut) {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }

            Spacer(Modifier.height(20.dp))
            DevButton {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/unlymng")))
            }

            Spacer(Modifier.height(14.dp))
            Text("Unly Optimization", color = Mut, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally))
        }

        if (showGames) {
            GamesSheet(scanning, games, onPick = { startBoost(it) }, onClose = { showGames = false })
        }
    }
}

@Composable
private fun StatusPill(status: String, accent: Color) {
    val label = when (status) { "optimized" -> "ОПТИМ."; "boosting" -> "ЗАМЕР"; else -> "ГОТОВ" }
    Box(
        Modifier.clip(CircleShape).background(accent.copy(alpha = 0.11f))
            .border(1.dp, accent.copy(alpha = 0.4f), CircleShape).padding(horizontal = 11.dp, vertical = 6.dp)
    ) { Text("● $label", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun BoostButton(status: String, progress: Float, accent: Color, chosen: GameApp?, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, spring(0.4f, 380f), label = "scale")

    val infinite = rememberInfiniteTransition(label = "ring")
    val angle by infinite.animateFloat(0f, 360f,
        infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "ang")

    val mainLabel = when (status) { "boosting" -> "${progress.toInt()}%"; "optimized" -> "ГОТОВО"; else -> "СТАРТ" }
    val subLabel = when (status) {
        "boosting" -> chosen?.name ?: "Измерение…"
        "optimized" -> "Нажмите для повтора"; else -> "Выбрать игру"
    }

    Box(Modifier.fillMaxWidth().height(268.dp), contentAlignment = Alignment.Center) {
        if (status == "boosting") {
            Box(Modifier.size(248.dp).rotate(angle).clip(CircleShape)
                .border(3.dp, Brush.sweepGradient(listOf(Color.Transparent, accent, Color.Transparent)), CircleShape))
        }
        Box(Modifier.size(252.dp).clip(CircleShape).border(2.dp, accent.copy(0.2f), CircleShape))
        Box(
            Modifier.size(200.dp).scale(scale).clip(CircleShape)
                .background(Brush.radialGradient(
                    listOf(accent, when (status) {
                        "optimized" -> Color(0xFF0F9E6B); "boosting" -> Color(0xFFC97C12); else -> Blue }),
                    center = Offset(70f, 60f)
                ))
                .clickable(interactionSource = interaction, indication = null) { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(mainLabel, color = Color(0xFF04101F),
                    fontSize = if (status == "boosting") 46.sp else 30.sp, fontWeight = FontWeight.Black)
                Spacer(Modifier.height(6.dp))
                Text(subLabel, color = Color(0xCC04101F), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, ok: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Card).border(1.dp, Line, RoundedCornerShape(16.dp))
            .padding(vertical = 13.dp), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(value, color = if (ok) Green else TextC, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Mut, fontSize = 11.sp)
    }
}

@Composable
private fun SectionTitle(t: String) =
    Text(t.uppercase(), color = Mut, fontSize = 12.sp, fontWeight = FontWeight.Black,
        modifier = Modifier.padding(bottom = 11.dp))

@Composable
private fun LatRow(name: String, host: String, lat: Int?, best: Boolean, chosen: Boolean) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (chosen) Green.copy(0.10f) else Card)
            .border(1.dp, if (chosen) Green.copy(0.5f) else Line, RoundedCornerShape(16.dp))
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text((if (chosen) "★ " else "") + name, color = TextC, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(host, color = Mut, fontSize = 10.5.sp, maxLines = 1)
        }
        Text(lat?.let { "$it ms" } ?: "…", color = if (best) Green else Mut,
            fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DnsRow(d: Dns, on: Boolean, lat: Int?, best: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(CircleShape)
            .background(if (on) Cyan.copy(0.12f) else Card)
            .border(1.5.dp, if (on) Cyan else Line, CircleShape)
            .clickable { onClick() }.padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text((if (on) "● " else "") + d.name, color = TextC, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(d.ip, color = Mut, fontSize = 11.sp)
        }
        Text(lat?.let { "$it ms" } ?: "", color = if (best) Green else Mut,
            fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun RoundedButton(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card)
            .border(1.5.dp, Line, RoundedCornerShape(16.dp)).clickable { onClick() }
            .padding(vertical = 14.dp), contentAlignment = Alignment.Center
    ) { Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun DevButton(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(CardHi, Card)))
            .border(1.5.dp, Line, RoundedCornerShape(18.dp)).clickable { onClick() }
            .padding(15.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF2AABEE), Color(0xFF229ED9)))),
            contentAlignment = Alignment.Center) { Text("✈", fontSize = 17.sp) }
        Spacer(Modifier.width(11.dp))
        Column {
            Text("Разработчики", color = TextC, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text("Telegram · @unlymng", color = Mut, fontSize = 12.sp)
        }
        Spacer(Modifier.weight(1f))
        Text("→", color = Mut, fontSize = 20.sp)
    }
}

@Composable
private fun GamesSheet(scanning: Boolean, games: List<GameApp>, onPick: (GameApp) -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xB8040712)).clickable { onClose() }, Alignment.BottomCenter) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(Card).border(1.dp, Line, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .clickable(enabled = false) {}.padding(16.dp)
        ) {
            Box(Modifier.size(44.dp, 5.dp).clip(CircleShape).background(Color(0xFF33406E))
                .align(Alignment.CenterHorizontally))
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text(if (scanning) "Сканирование…" else "Установленные игры",
                        color = TextC, fontWeight = FontWeight.Black, fontSize = 17.sp)
                    Text(if (scanning) "Ищем игры на устройстве" else "${games.size} найдено · выберите игру",
                        color = Mut, fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(36.dp).clip(CircleShape).background(CardHi)
                    .border(1.dp, Line, CircleShape).clickable { onClose() }, Alignment.Center) {
                    Text("✕", color = TextC, fontSize = 16.sp)
                }
            }
            Spacer(Modifier.height(16.dp))

            when {
                scanning -> Box(Modifier.fillMaxWidth().padding(vertical = 44.dp), Alignment.Center) {
                    CircularProgressIndicator(color = Cyan)
                }
                games.isEmpty() -> Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), Alignment.Center) {
                    Text("Игры не найдены на устройстве", color = Mut, fontSize = 13.sp)
                }
                else -> LazyVerticalGrid(columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(games) { g ->
                        Column(
                            Modifier.clip(RoundedCornerShape(18.dp)).background(CardHi)
                                .clickable { onPick(g) }.padding(top = 16.dp, bottom = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Image(bitmap = g.icon, contentDescription = g.name,
                                modifier = Modifier.size(50.dp).clip(RoundedCornerShape(15.dp)))
                            Spacer(Modifier.height(8.dp))
                            Text(g.name, color = TextC, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center, maxLines = 2,
                                modifier = Modifier.padding(horizontal = 4.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}
