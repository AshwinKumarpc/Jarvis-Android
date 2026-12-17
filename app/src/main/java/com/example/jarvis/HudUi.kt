package com.example.jarvis

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** One line of the setup checklist. */
class Step(
    val title: String,
    val why: String,
    val optional: Boolean,
    val granted: () -> Boolean,
    val request: () -> Unit,
)

private val Cyan = Color(0xFF39D9FF)
private val Red = Color(0xFFFF4D4D)
private val Ink = Color(0xFF050B16)
private val Panel = Color(0xCC0A1725)
private val Muted = Color(0xFF8AAFC4)
private val Green = Color(0xFF3DDC84)

@Composable
fun JarvisApp(
    prefs: Prefs,
    tick: Int,
    steps: List<Step>,
    onActivate: () -> Unit,
    onStop: () -> Unit,
    onGrantAll: () -> Unit,
    onSos: () -> Unit,
    onStep: (Step) -> Unit,
) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Cyan, onPrimary = Color.Black, secondary = Cyan,
            background = Ink, surface = Ink, onSurface = Color.White, onBackground = Color.White, outline = Muted,
        )
    ) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF07172B), Color(0xFF02050C))))) {
            Column(
                Modifier.fillMaxSize().systemBarsPadding().imePadding()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val accent = if (JarvisBus.emergency) Red else Cyan

                Text("J.A.R.V.I.S.", color = accent, fontSize = 29.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                Text("PERSONAL AI INTERFACE", color = Muted, fontSize = 10.sp, letterSpacing = 3.sp)

                ArcReactor(JarvisBus.level, JarvisBus.emergency, JarvisBus.running)

                Text(JarvisBus.status, color = accent, fontSize = 12.sp, letterSpacing = 2.sp)
                if (JarvisBus.partial.isNotBlank()) {
                    Text("“${JarvisBus.partial}”", color = Muted, fontSize = 14.sp)
                }

                if (JarvisBus.running) {
                    HudButton("STOP JARVIS", Red, onStop)
                } else {
                    HudButton("ACTIVATE JARVIS", Cyan, onActivate)
                }

                SosButton(onSos)

                HudCard("SAY IT LIKE THIS") {
                    Hint("“Jarvis, call Mom. Password 1 2 4 4 2 1.”")
                    Hint("“Jarvis, message Rahul saying I'll be late. Password 1 2 4 4 2 1.”")
                    Hint("“Jarvis, open YouTube.”  “Jarvis, set a timer for 10 minutes.”")
                    Hint("“Jarvis, emergency.”  No password needed, and it works silently.")
                }

                if (JarvisBus.log.isNotEmpty()) {
                    HudCard("LIVE LOG") {
                        JarvisBus.log.take(8).forEach { Text(it, color = Color.White, fontSize = 13.sp) }
                    }
                }

                SetupCard(tick, steps, onGrantAll, onStep)
                SecurityCard(prefs)
                EmergencyCard(prefs)
                PreferencesCard(prefs)

                Text(
                    "JARVIS acts only on what you say, runs only on this phone, and never records or stores audio.",
                    color = Muted, fontSize = 10.sp, modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------- reactor

@Composable
private fun ArcReactor(level: Float, emergency: Boolean, running: Boolean) {
    val transition = rememberInfiniteTransition(label = "reactor")
    val spin by transition.animateFloat(
        0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "spin"
    )
    val counter by transition.animateFloat(
        360f, 0f, infiniteRepeatable(tween(14000, easing = LinearEasing)), label = "counter"
    )
    val pulse by transition.animateFloat(
        0.92f, 1.08f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse"
    )
    val lvl by animateFloatAsState(level, label = "level")
    val color = if (emergency) Red else Cyan

    Canvas(Modifier.size(270.dp).alpha(if (running) 1f else 0.45f)) {
        val c = center
        val r = size.minDimension / 2f
        drawCircle(color.copy(alpha = 0.25f), radius = r * 0.98f, center = c, style = Stroke(2.dp.toPx()))
        rotate(spin, c) {
            drawCircle(
                color.copy(alpha = 0.7f), radius = r * 0.9f, center = c,
                style = Stroke(3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 14f))),
            )
        }
        rotate(counter, c) {
            for (i in 0 until 3) {
                drawArc(
                    color = color, startAngle = i * 120f, sweepAngle = 70f, useCenter = false,
                    topLeft = Offset(c.x - r * 0.74f, c.y - r * 0.74f), size = Size(r * 1.48f, r * 1.48f),
                    style = Stroke(6.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        drawCircle(color.copy(alpha = 0.5f), radius = r * (0.5f + 0.12f * lvl), center = c, style = Stroke(2.dp.toPx()))
        val core = r * 0.42f * pulse
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.95f), color.copy(alpha = 0.8f), Color.Transparent),
                center = c, radius = core,
            ),
            radius = core, center = c,
        )
    }
}

// ---------------------------------------------------------------------------- building blocks

@Composable
private fun HudCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, color = Cyan, fontSize = 10.sp, letterSpacing = 2.sp)
        content()
    }
}

@Composable
private fun Hint(text: String) = Text(text, color = Color.White, fontSize = 13.sp)

@Composable
private fun HudButton(text: String, color: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(54.dp),
        shape = RoundedCornerShape(27.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.Black),
    ) { Text(text, fontWeight = FontWeight.Bold, letterSpacing = 2.sp) }
}

@Composable
private fun SosButton(onSos: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) {
        if (confirm) { delay(5000); confirm = false }
    }
    OutlinedButton(
        onClick = { if (confirm) { confirm = false; onSos() } else confirm = true },
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Red),
    ) {
        Text(if (confirm) "TAP AGAIN: sends REAL alerts to your contacts" else "Test emergency alert")
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp)
            Text(desc, color = Muted, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth(),
    )
}

// ---------------------------------------------------------------------------- cards

@Composable
private fun SetupCard(tick: Int, steps: List<Step>, onGrantAll: () -> Unit, onStep: (Step) -> Unit) {
    val states = remember(tick) { steps.map { it.granted() } }
    val done = states.count { it }
    HudCard("ONE-TIME SETUP  ($done of ${steps.size})") {
        Text(
            "Android needs each of these allowed once. After that JARVIS never asks again, so you can use it without touching the phone.",
            color = Muted, fontSize = 12.sp,
        )
        HudButton(if (done == steps.size) "ALL SET" else "GRANT EVERYTHING", Cyan, onGrantAll)
        steps.forEachIndexed { i, s ->
            HorizontalDivider(color = Color(0x2239D9FF))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.title + if (s.optional) "  (optional)" else "", color = Color.White, fontSize = 14.sp)
                    Text(s.why, color = Muted, fontSize = 11.sp)
                }
                if (states[i]) Text("✓", color = Green, fontSize = 20.sp)
                else OutlinedButton(onClick = { onStep(s) }) { Text("Grant") }
            }
        }
    }
}

@Composable
private fun SecurityCard(prefs: Prefs) {
    var hasPc by remember { mutableStateOf(prefs.hasPasscode) }
    var pc by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var level by remember { mutableStateOf(prefs.protectionLevel) }
    var honorific by remember { mutableStateOf(prefs.honorific) }

    HudCard("SPOKEN PASSCODE") {
        Text(
            if (hasPc) "A passcode is set. You say it with a command: “Jarvis, call Mom, password 1 2 4 4 2 1.”"
            else "No passcode set yet. Choose 4 to 12 digits.",
            color = if (hasPc) Green else Red, fontSize = 12.sp,
        )
        Field(if (hasPc) "New passcode (digits)" else "Passcode (digits)", pc, { pc = it.filter(Char::isDigit).take(12) }, KeyboardType.NumberPassword, secret = true)
        OutlinedButton(onClick = {
            if (prefs.setPasscode(pc)) { hasPc = true; pc = ""; msg = "Passcode saved." }
            else msg = "Use 4 to 12 digits."
        }) { Text("Save passcode") }
        if (msg.isNotEmpty()) Text(msg, color = Muted, fontSize = 12.sp)

        Text("WHEN IS THE PASSCODE REQUIRED?", color = Cyan, fontSize = 10.sp, letterSpacing = 2.sp, modifier = Modifier.padding(top = 6.dp))
        listOf(
            Triple(Prefs.LEVEL_CALLS_AND_MESSAGES, "Calls, messages and screen taps", "Recommended. Everything else works without it."),
            Triple(Prefs.LEVEL_EVERYTHING, "Every command", "Strictest. Only emergency skips the passcode."),
            Triple(Prefs.LEVEL_NONE, "Never", "Anyone who says “Jarvis” can call and text as you."),
        ).forEach { (value, title, desc) ->
            Row(
                Modifier.fillMaxWidth().clickable { level = value; prefs.protectionLevel = value },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = level == value, onClick = { level = value; prefs.protectionLevel = value })
                Column {
                    Text(title, color = Color.White, fontSize = 14.sp)
                    Text(desc, color = Muted, fontSize = 11.sp)
                }
            }
        }
        Text(
            "Five wrong passcodes in a row lock passcode commands for 5 minutes, then longer. Emergency is never locked.",
            color = Muted, fontSize = 11.sp,
        )
        Field("Address me as", honorific, { honorific = it; if (it.isNotBlank()) prefs.honorific = it })
    }
}

@Composable
private fun EmergencyCard(prefs: Prefs) {
    var contacts by remember { mutableStateOf(prefs.contacts) }
    var name by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    var silent by remember { mutableStateOf(prefs.silentEmergency) }
    var callFirst by remember { mutableStateOf(prefs.callOnSos) }
    var call112 by remember { mutableStateOf(prefs.callEmergencyServices) }
    var emNumber by remember { mutableStateOf(prefs.emergencyNumber) }
    var duress by remember { mutableStateOf(prefs.duressPhrase) }

    HudCard("EMERGENCY") {
        Text(
            "Say “Jarvis, emergency” (or your secret phrase). JARVIS texts these people your live location, calls the first one, " +
                "and keeps sending updates every 3 minutes until you say “Jarvis, I'm safe” with your passcode.",
            color = Muted, fontSize = 12.sp,
        )
        if (contacts.isEmpty()) Text("No trusted contacts yet. Add at least one.", color = Red, fontSize = 12.sp)
        contacts.forEachIndexed { i, c ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text((if (i == 0) "★ " else "") + c.name, color = Color.White, fontSize = 14.sp)
                    Text(c.number + if (i == 0) "  (called first)" else "", color = Muted, fontSize = 11.sp)
                }
                OutlinedButton(onClick = {
                    contacts = contacts.filterIndexed { idx, _ -> idx != i }
                    prefs.contacts = contacts
                }) { Text("Remove") }
            }
        }
        if (contacts.size < 5) {
            Field("Name", name, { name = it })
            Field("Phone number (with country code)", number, { number = it.filter { ch -> ch.isDigit() || ch == '+' } }, KeyboardType.Phone)
            OutlinedButton(onClick = {
                if (name.isNotBlank() && number.count { it.isDigit() } >= 3) {
                    contacts = contacts + TrustedContact(name.trim(), number.trim())
                    prefs.contacts = contacts
                    name = ""; number = ""
                }
            }) { Text("Add trusted contact") }
        }
        HorizontalDivider(color = Color(0x2239D9FF))
        SwitchRow("Silent emergency mode", "No spoken replies, no screen changes, no delays. Nobody nearby can tell it is happening.", silent) {
            silent = it; prefs.silentEmergency = it
        }
        SwitchRow("Call the first contact", "Places the call automatically.", callFirst) { callFirst = it; prefs.callOnSos = it }
        SwitchRow("Call emergency services instead", "Dials the number below instead of your first contact.", call112) {
            call112 = it; prefs.callEmergencyServices = it
        }
        Field("Emergency services number", emNumber, { emNumber = it.filter { ch -> ch.isDigit() || ch == '+' }; if (emNumber.isNotEmpty()) prefs.emergencyNumber = emNumber }, KeyboardType.Phone)
        Field("Secret trigger phrase (optional)", duress, { duress = it; prefs.duressPhrase = it })
        Text(
            "The secret phrase starts an emergency even without saying “Jarvis”, e.g. “blue sky”. Pick something that sounds ordinary.",
            color = Muted, fontSize = 11.sp,
        )
    }
}

@Composable
private fun PreferencesCard(prefs: Prefs) {
    var orb by remember { mutableStateOf(prefs.showOrb) }
    var auto by remember { mutableStateOf(prefs.autoStart) }
    var speak by remember { mutableStateOf(prefs.speakReplies) }
    var offline by remember { mutableStateOf(prefs.preferOffline) }
    var beep by remember { mutableStateOf(prefs.muteBeep) }
    var cc by remember { mutableStateOf(prefs.countryCode) }
    var key by remember { mutableStateOf(prefs.aiKey) }
    var model by remember { mutableStateOf(prefs.aiModel) }

    HudCard("PREFERENCES") {
        SwitchRow("Floating arc-reactor", "Small glowing orb on screen while listening. Applies next time JARVIS starts.", orb) { orb = it; prefs.showOrb = it }
        SwitchRow("Start again after reboot", "Android 14+ may ask you to tap a notification once.", auto) { auto = it; prefs.autoStart = it }
        SwitchRow("Spoken replies", "Turn off to have JARVIS act silently.", speak) { speak = it; prefs.speakReplies = it }
        SwitchRow("Prefer offline speech recognition", "Keeps what you say on the phone, if an offline language pack is installed.", offline) { offline = it; prefs.preferOffline = it }
        SwitchRow("Hide the listening beep", "Briefly mutes media volume each time listening restarts. Try it if you hear beeps.", beep) { beep = it; prefs.muteBeep = it }
        Field("Your country code (for WhatsApp)", cc, { cc = it.filter(Char::isDigit); if (cc.isNotEmpty()) prefs.countryCode = cc }, KeyboardType.Number)
        Text("ANSWER ANY QUESTION (OPTIONAL)", color = Cyan, fontSize = 10.sp, letterSpacing = 2.sp, modifier = Modifier.padding(top = 6.dp))
        Text(
            "Paste an Anthropic API key and JARVIS will answer open questions with Claude. Only the question text is sent. Leave empty to use a web search instead.",
            color = Muted, fontSize = 11.sp,
        )
        Field("Anthropic API key", key, { key = it; prefs.aiKey = it }, secret = true)
        Field("Model", model, { model = it; prefs.aiModel = it })
    }
}
