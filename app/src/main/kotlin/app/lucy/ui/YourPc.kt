package app.lucy.ui

import android.Manifest
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.pc.CantPair
import app.lucy.core.pc.PairLink
import app.lucy.core.pc.PairProblem
import app.lucy.core.pc.cleanCode
import app.lucy.core.pc.parseAddress
import app.lucy.core.pc.parsePairLink
import app.lucy.data.PcPhase
import app.lucy.data.help
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch

/** Music from Lucy on the PC. */
@Composable
fun YourPc() {
    val sync = LocalModel.current.app.pc
    val state by sync.store.state.collectAsState()
    SectionTitle("Your PC", note = if (state.pc == null) "Send music from your PC to this phone over your own Wi-Fi." else null)
    Column(Modifier.padding(horizontal = 20.dp)) { if (state.pc == null) Connect(state.dropped) else Connected() }
}

@Composable
private fun Connect(dropped: Boolean) {
    val model = LocalModel.current
    val sync = model.app.pc
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var typing by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var lost by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    fun pair(link: PairLink) {
        if (busy) return
        busy = true
        note = null
        scope.launch {
            try { sync.pair(link) } catch (e: CantPair) { note = e.help; if (e.problem == PairProblem.NOT_FOUND) { lost = true; code = link.code; typing = true } }
            busy = false
        }
    }
    fun typed() {
        val c = cleanCode(code)
        val a = parseAddress(address)
        if (c == null) note = "The code has 10 letters and digits."
        else if (address.isNotBlank() && a == null) note = "The address looks like 192.168.1.20."
        else pair(if (a == null) PairLink(c) else PairLink(c, hosts = listOf(a.first), port = a.second))
    }
    fun scan() {
        note = null
        GmsBarcodeScanning.getClient(context, GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()).startScan()
            .addOnSuccessListener { b -> parsePairLink(b.rawValue.orEmpty())?.let(::pair) ?: run { note = "That's not a code from Lucy on the PC." } }
            .addOnFailureListener { note = "The scanner isn't ready on this phone. Type the code instead."; typing = true }
    }

    ServiceCard("Lucy for PC", false, if (busy) "Connecting" else "Not connected") {
        Label(if (dropped) "Your PC no longer knows this phone. Connect it again to go on." else "Start Lucy on your PC and choose Connect your phone. Then scan the code you see there.", Type.body, Ink.soft, lines = 4)
        if (typing) {
            Field(code, "Code from the PC", action = if (lost) ImeAction.Next else ImeAction.Done, onSubmit = { if (!lost) typed() }) { code = it }
            if (lost) Field(address, "Address of the PC, like 192.168.1.20", action = ImeAction.Done, onSubmit = { typed() }) { address = it }
        }
        note?.let { Label(it, Type.small, accent, lines = 6) }
        Buttons {
            if (typing) MainButton("Connect", R.drawable.ic_link, enabled = !busy) { typed() } else MainButton("Scan code", R.drawable.ic_smartphone, enabled = !busy) { scan() }
            if (typing) QuietButton("Scan code") { scan() } else QuietButton("Type the code") { typing = true }
            QuietButton("Get Lucy for PC", R.drawable.ic_external_link) { model.view("https://github.com/codeaposthropic/lucy/releases/latest") }
        }
    }
}

@Composable
private fun Connected() {
    val model = LocalModel.current
    val sync = model.app.pc
    val state by sync.store.state.collectAsState()
    val s by sync.status.collectAsState()
    val pc = state.pc ?: return
    var sure by remember { mutableStateOf(false) }
    // The line works without this. It only lets Android show the notification that belongs to it.
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val on = s.phase == PcPhase.CONNECTED || s.phase == PcPhase.RECEIVING
    ServiceCard(pc.name, on, when (s.phase) { PcPhase.CONNECTED -> "Connected"; PcPhase.RECEIVING -> "${s.left} to go"; PcPhase.LOOKING -> "Looking"; PcPhase.AWAY -> "Not reachable" }) {
        when (s.phase) {
            PcPhase.RECEIVING -> {
                Label("Getting ${s.song}", Type.body, Ink.soft)
                Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Ink.line)) { Box(Modifier.fillMaxWidth(s.part.coerceIn(0f, 1f)).height(3.dp).background(accent)) }
            }
            PcPhase.CONNECTED -> Label("Songs and changes you make on the PC arrive here.", Type.body, Ink.soft, lines = 3)
            else -> Label("Last reached ${DateUtils.getRelativeTimeSpanString(state.seen)}. The PC has to be on, with Lucy running, on the same Wi-Fi.", Type.body, Ink.soft, lines = 4)
        }
        Buttons {
            if (!on) QuietButton("Look now", R.drawable.ic_refresh_cw) { sync.look() }
            if (sure) QuietButton("Yes, disconnect", tint = accent) { sync.unpair() } else QuietButton("Disconnect", tint = Ink.soft) { sure = true }
        }
    }
    Column(Modifier.padding(top = 6.dp)) {
        SwitchRow("Always ready", "Songs arrive within seconds with Lucy closed. Uses a little more battery and shows a quiet notification. When off, Android looks every 15 minutes or later.", state.always) { on ->
            if (on && Build.VERSION.SDK_INT >= 33) allow.launch(Manifest.permission.POST_NOTIFICATIONS)
            sync.always(on)
        }
    }
}
