package com.emrobinso.overlaycalc

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { App(resumeTick) }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }
}

@Composable
fun App(tick: Int) {
    val ctx = LocalContext.current

    var pastel by remember { mutableStateOf(Prefs.theme(ctx) == Prefs.PASTEL) }
    var w by remember { mutableIntStateOf(Prefs.widthPct(ctx)) }
    var h by remember { mutableIntStateOf(Prefs.heightPct(ctx)) }
    var running by remember { mutableStateOf(OverlayService.running) }
    var canDraw by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }

    LaunchedEffect(tick) {
        running = OverlayService.running
        canDraw = Settings.canDrawOverlays(ctx)
        w = Prefs.widthPct(ctx)
        h = Prefs.heightPct(ctx)
        pastel = Prefs.theme(ctx) == Prefs.PASTEL
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    val pal = Themes.get(if (pastel) Prefs.PASTEL else Prefs.MODERN)
    val bg = Color(pal.bg)
    val fg = Color(pal.digitFg)
    val accent = Color(pal.opBg)
    val onAccent = Color(pal.opFg)

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            background = bg,
            onBackground = fg,
            surface = bg,
            onSurface = fg
        )
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = bg, contentColor = fg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("Overlay Calc", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("Kalkulator melayang di atas aplikasi lain. Geser lewat bilah judul, ubah ukuran lewat sudut kanan bawah.")

                if (!canDraw) {
                    Text("Izin \"tampil di atas aplikasi lain\" belum diberikan.", fontWeight = FontWeight.SemiBold)
                    Button(onClick = {
                        ctx.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                        )
                    }) { Text("Beri izin overlay") }
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (running) {
                            ctx.stopService(Intent(ctx, OverlayService::class.java))
                            running = false
                        } else if (!Settings.canDrawOverlays(ctx)) {
                            ctx.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                            )
                        } else {
                            if (Build.VERSION.SDK_INT >= 33 &&
                                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            ctx.startForegroundService(Intent(ctx, OverlayService::class.java))
                            running = true
                        }
                    }
                ) { Text(if (running) "Hentikan kalkulator" else "Tampilkan kalkulator") }

                Text("Lebar: $w%", fontWeight = FontWeight.SemiBold)
                Slider(
                    value = w.toFloat(),
                    onValueChange = {
                        w = it.roundToInt()
                        Prefs.setWidth(ctx, w)
                    },
                    valueRange = Prefs.MIN_PCT.toFloat()..Prefs.MAX_PCT.toFloat()
                )

                Text("Tinggi: $h%", fontWeight = FontWeight.SemiBold)
                Slider(
                    value = h.toFloat(),
                    onValueChange = {
                        h = it.roundToInt()
                        Prefs.setHeight(ctx, h)
                    },
                    valueRange = Prefs.MIN_PCT.toFloat()..Prefs.MAX_PCT.toFloat()
                )

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(90.dp)
                        .height(160.dp)
                        .background(Color(0x33808080), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(w / 100f)
                            .fillMaxHeight(h / 100f)
                            .background(accent, RoundedCornerShape(8.dp))
                    )
                }

                OutlinedButton(onClick = {
                    w = Prefs.DEF_W
                    h = Prefs.DEF_H
                    Prefs.setSize(ctx, w, h)
                }) { Text("Reset ukuran (${Prefs.DEF_W}% × ${Prefs.DEF_H}%)") }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Tema Pastel Maroon", fontWeight = FontWeight.SemiBold)
                        Text(if (pastel) "Aktif (saturasi 500%)" else "Nonaktif, memakai tema Modern", fontSize = 12.sp)
                    }
                    Switch(
                        checked = pastel,
                        onCheckedChange = {
                            pastel = it
                            Prefs.setTheme(ctx, if (it) Prefs.PASTEL else Prefs.MODERN)
                        }
                    )
                }
            }
        }
    }
}
