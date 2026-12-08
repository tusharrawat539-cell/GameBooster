package com.example.gamebooster
import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.content.Intent
import android.content.pm.*
import android.net.Uri
import android.os.*
import android.os.Bundle
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import rikka.shizuku.Shizuku


object Booster {
    val bg: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
    fun shizuku() = try { Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED } catch (e: Throwable) { false }

    fun sh(cmd: String): String = try {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as java.lang.Process
        p.inputStream.bufferedReader().readText().also { p.waitFor() }
    } catch (e: Throwable) { "" }

    private fun on(p: SharedPreferences, k: String) = p.getBoolean(k, true)

    fun boost(c: Context, game: String) {
        val p = c.getSharedPreferences("cfg", 0); val s = c.getSharedPreferences("saved", 0).edit()
        val sz = shizuku(); val cr = c.contentResolver
        val nm = c.getSystemService(NotificationManager::class.java)

        if (on(p, "kill")) {
            val keep = p.getStringSet("wl", emptySet())!! + game + c.packageName +
                (c.getSystemService(TelecomManager::class.java).defaultDialerPackage ?: "")
            val am = c.getSystemService(ActivityManager::class.java)
            c.packageManager.getInstalledApplications(0)
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName !in keep }
                .map { it.packageName }.let { t -> if (sz && on(p, "force")) sh(t.joinToString(";") { "am force-stop $it" }) else t.forEach { am.killBackgroundProcesses(it) } }
            if (sz) sh("am kill-all")
        }
        if (on(p, "dnd") && nm.isNotificationPolicyAccessGranted) {
            val o = nm.notificationPolicy
            s.putInt("dnd", nm.currentInterruptionFilter).putInt("pc", o.priorityCategories)
                .putInt("pcs", o.priorityCallSenders).putInt("pms", o.priorityMessageSenders)
            nm.notificationPolicy = NotificationManager.Policy(
                NotificationManager.Policy.PRIORITY_CATEGORY_CALLS or NotificationManager.Policy.PRIORITY_CATEGORY_REPEAT_CALLERS or
                    NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA or NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS or
                    NotificationManager.Policy.PRIORITY_CATEGORY_SYSTEM,
                NotificationManager.Policy.PRIORITY_SENDERS_ANY, o.priorityMessageSenders)
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }
        if (Settings.System.canWrite(c)) {
            if (on(p, "bright")) {
                s.putInt("bm", Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 1))
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
            }
            if (on(p, "awake")) {
                s.putInt("to", Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 60000))
                Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 1800000)
            }
        }
        if (sz) {
            if (on(p, "hz")) {
                s.putString("minhz", sh("settings get system min_refresh_rate").trim())
                sh("settings put system min_refresh_rate 120; settings put system peak_refresh_rate 120")
            }
            if (on(p, "mode")) sh("cmd game set --mode performance $game; cmd game mode performance $game")
            if (on(p, "perf")) sh("cmd power set-fixed-performance-mode-enabled true; settings put global low_power 0; cmd power set-adaptive-power-saver-enabled false")
        }
        s.putString("game", game).apply()
    }

    fun restore(c: Context) {
        val p = c.getSharedPreferences("cfg", 0); val s = c.getSharedPreferences("saved", 0)
        val cr = c.contentResolver; val nm = c.getSystemService(NotificationManager::class.java)
        if (s.contains("dnd") && nm.isNotificationPolicyAccessGranted) {
            if (s.contains("pc")) nm.notificationPolicy = NotificationManager.Policy(s.getInt("pc", 0), s.getInt("pcs", 0), s.getInt("pms", 0))
            nm.setInterruptionFilter(s.getInt("dnd", 1))
        }
        if (Settings.System.canWrite(c)) {
            if (s.contains("bm")) Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, s.getInt("bm", 1))
            if (s.contains("to")) Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, s.getInt("to", 60000))
        }
        if (shizuku()) {
            val hz = s.getString("minhz", null)
            if (hz != null) sh(if (hz == "null" || hz.isEmpty()) "settings delete system min_refresh_rate; settings delete system peak_refresh_rate" else "settings put system min_refresh_rate $hz; settings delete system peak_refresh_rate")
            s.getString("game", null)?.let { if (on(p, "mode")) sh("cmd game reset $it") }
            if (on(p, "perf")) sh("cmd power set-fixed-performance-mode-enabled false; cmd power set-adaptive-power-saver-enabled true")
        }
        s.edit().clear().apply()
    }
}


class GameService : Service() {
    companion object { @Volatile var active = false }
    private val h = Handler(Looper.getMainLooper())
    private var game = ""; private var misses = 0; private var last = ""

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        game = i?.getStringExtra("pkg") ?: return START_NOT_STICKY
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("gb", "Game Boost", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "gb").setContentTitle("Boost active").setSmallIcon(android.R.drawable.ic_media_play).build())
        active = true; Booster.bg.execute { Booster.boost(this, game) }; last = game; h.postDelayed(poll, 8000)
        return START_NOT_STICKY
    }

    private val poll = object : Runnable {
        override fun run() {
            val us = getSystemService(UsageStatsManager::class.java); val now = System.currentTimeMillis()
            val ev = us.queryEvents(now - 5000, now); val e = UsageEvents.Event()
            while (ev.hasNextEvent()) { ev.getNextEvent(e); if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = e.packageName }
            misses = if (last == game) 0 else misses + 1
            if (misses >= 5) { stopSelf() } else h.postDelayed(this, 3000)   // ~15 s grace for calls/overlays
        }
    }

    override fun onDestroy() { active = false; h.removeCallbacksAndMessages(null); Booster.bg.execute { Booster.restore(this) }; super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null
}


/** Runs in the background; boosts when a game marked "Auto" comes to the foreground, restores when it leaves. */
class WatcherService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var game: String? = null; private var misses = 0; private var last = ""

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("gb", "Game Boost", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, Notification.Builder(this, "gb").setContentTitle("Auto-boost watching for games").setSmallIcon(android.R.drawable.ic_media_play).build())
        h.removeCallbacks(poll); h.post(poll)
        return START_STICKY
    }

    private val poll = object : Runnable {
        override fun run() {
            val us = getSystemService(UsageStatsManager::class.java); val now = System.currentTimeMillis()
            val ev = us.queryEvents(now - 4000, now); val e = UsageEvents.Event()
            while (ev.hasNextEvent()) { ev.getNextEvent(e); if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = e.packageName }
            val auto = getSharedPreferences("cfg", 0).getStringSet("auto", emptySet())!!
            val g = game
            if (g == null) {
                if (!GameService.active && last in auto) { val gg = last; game = gg; misses = 0; Booster.bg.execute { Booster.boost(this@WatcherService, gg) } }
            } else {
                misses = if (last == g) 0 else misses + 1
                if (misses >= 5) { Booster.bg.execute { Booster.restore(this@WatcherService) }; game = null }   // ~15 s grace
            }
            h.postDelayed(this, 3000)
        }
    }

    override fun onDestroy() { h.removeCallbacksAndMessages(null); if (game != null) Booster.bg.execute { Booster.restore(this) }; super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (c.getSharedPreferences("cfg", 0).getBoolean("auto_on", false))
            c.startForegroundService(Intent(c, WatcherService::class.java))
    }
}


val FEATURES = listOf(
    Triple("kill", "Clear background apps", ""), Triple("force", "Force-stop apps (Shizuku)", ""),
    Triple("dnd", "Priority-only DND (calls ring)", ""), Triple("bright", "Lock manual brightness", ""),
    Triple("awake", "Keep screen on (30 min)", ""), Triple("hz", "Max refresh rate (Shizuku)", ""),
    Triple("mode", "Game Mode: Performance (Shizuku)", ""), Triple("perf", "Fixed performance, battery saver off (Shizuku)", ""))

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) { super.onCreate(b); setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { Screen() } } } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Screen() {
    val c = LocalContext.current; val p = c.getSharedPreferences("cfg", 0)
    val apps = remember {
        c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(c.packageManager).toString() }
            .filter { it.first != c.packageName }.sortedBy { it.second.lowercase() }
    }
    val wl = remember { mutableStateListOf<String>().apply { addAll(p.getStringSet("wl", emptySet())!!) } }
    val auto = remember { mutableStateListOf<String>().apply { addAll(p.getStringSet("auto", emptySet())!!) } }
    fun open(a: String, uri: String? = null) = c.startActivity(Intent(a).apply { if (uri != null) data = Uri.parse(uri) })

    LazyColumn(Modifier.statusBarsPadding().padding(16.dp)) {
        item {
            Text("Game Booster", style = MaterialTheme.typography.headlineSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ open(Settings.ACTION_USAGE_ACCESS_SETTINGS) }) { Text("Usage") }
                OutlinedButton({ open(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) }) { Text("DND") }
                OutlinedButton({ open(Settings.ACTION_MANAGE_WRITE_SETTINGS, "package:${c.packageName}") }) { Text("Settings") }
                OutlinedButton({ try { Shizuku.requestPermission(0) } catch (e: Throwable) {} }) { Text("Shizuku") }
            }
        }
        item {
            var m by remember { mutableStateOf(p.getBoolean("auto_on", false)) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-boost when a marked game opens", Modifier.weight(1f))
                Switch(m, {
                    m = it; p.edit().putBoolean("auto_on", it).apply()
                    val i = Intent(c, WatcherService::class.java)
                    if (it) c.startForegroundService(i) else c.stopService(i)
                })
            }
        }
        items(FEATURES) { (k, label, _) ->
            var on by remember { mutableStateOf(p.getBoolean(k, true)) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f)); Switch(on, { on = it; p.edit().putBoolean(k, it).apply() })
            }
        }
        item { Text("Tap a checkbox to protect an app from being closed. Tap Play to boost and launch.", Modifier.padding(vertical = 12.dp)) }
        items(apps) { (pkg, name) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(pkg in wl, { if (it) wl.add(pkg) else wl.remove(pkg); p.edit().putStringSet("wl", wl.toSet()).apply() })
                Text(name, Modifier.weight(1f))
                Text("Auto"); Checkbox(pkg in auto, { if (it) auto.add(pkg) else auto.remove(pkg); p.edit().putStringSet("auto", auto.toSet()).apply() })
                Button({
                    c.startForegroundService(Intent(c, GameService::class.java).putExtra("pkg", pkg))
                    c.packageManager.getLaunchIntentForPackage(pkg)?.let { c.startActivity(it) }
                }) { Text("Play") }
            }
        }
    }
}
