package com.example.babymonitor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import java.io.File

class MainActivity : AppCompatActivity() {
    // ---- paleta (layout "Noite", destaque amarelo) ----
    private val BG = Color.parseColor("#0B1220")
    private val CARD = Color.parseColor("#131E33")
    private val STROKE = Color.parseColor("#22314F")
    private val FIELD = Color.parseColor("#2B3D5E")
    private val TXT = Color.parseColor("#E8EEF7")
    private val MUTED = Color.parseColor("#9FB0C8")
    private val ACC = Color.parseColor("#F2C94C")
    private val ACC_TXT = Color.parseColor("#2A2100")
    private val ACC_DIM = Color.parseColor("#2E2810")
    private val RED = Color.parseColor("#FF8A94")
    private val RED_LINE = Color.parseColor("#7F2A33")
    private val RED_BG = Color.parseColor("#3A1519")
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private class Stat(val box: LinearLayout, val value: TextView, val sub: TextView)

    /** Medidor de nível: barras arredondadas, a mais nova à direita. */
    private class LevelView(c: Context, val on: Int, val dim: Int) : View(c) {
        private val vals = FloatArray(24)
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun push(v: Float) { System.arraycopy(vals, 1, vals, 0, vals.size - 1); vals[vals.size - 1] = v; invalidate() }
        override fun onDraw(cv: Canvas) {
            val n = vals.size; val w = width.toFloat(); val h = height.toFloat()
            val slot = w / n; val bw = slot * 0.55f
            for (i in 0 until n) {
                val bh = maxOf(bw, vals[i] * h)
                val cx = slot * i + slot / 2
                p.color = if (vals[i] > 0.04f) on else dim
                cv.drawRoundRect(cx - bw / 2, (h - bh) / 2, cx + bw / 2, (h + bh) / 2, bw / 2, bw / 2, p)
            }
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var nameEt: EditText
    private lateinit var passEt: EditText
    private lateinit var babyCard: LinearLayout
    private lateinit var parentCard: LinearLayout
    private lateinit var chip: TextView
    private lateinit var headline: TextView
    private lateinit var detail: TextView
    private lateinit var meter: LevelView
    private lateinit var sBatt: Stat
    private lateinit var sSig: Stat
    private lateinit var sDrop: Stat
    private lateinit var listenBtn: Button
    private lateinit var voxBtns: List<TextView>
    private var role = "parent"
    private var screen = 0                 // 0 início, 1 bebê, 2 pais
    private var wantListen = false
    private var pendingApk: File? = null

    private val ticker = object : Runnable {
        override fun run() {
            val fresh = SystemClock.elapsedRealtime() - ParentService.levelAt < 600
            if (screen == 2) meter.push(if (fresh) ParentService.level / 100f else 0f)
            ui.postDelayed(this, 100)
        }
    }

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) launchRole() else status.text = "Permissões necessárias negadas."
    }

    override fun onCreate(b: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)   // diálogos e campos escuros
        super.onCreate(b)
        supportActionBar?.hide()
        window.statusBarColor = BG; window.navigationBarColor = BG
        showHome()
        checkUpdate(false)
    }

    // ---------------- helpers de UI ----------------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun ripple(d: Drawable): Drawable = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), d, null)

    private fun tv(t: String, sp: Float = 15f, color: Int = TXT, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color)
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
    }

    private fun lp(w: Int = MATCH, h: Int = WRAP, top: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top) }

    private fun cell(start: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(start); marginEnd = dp(end) }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(24))
    }

    private fun card(pad: Int = 16) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad)); background = shape(CARD, 20, STROKE)
    }

    private fun setScreen(col: LinearLayout) {
        setContentView(ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; addView(col) })
    }

    private fun header(right: View?): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(tv("●", 12f, ACC))
        addView(tv("Babá Eletrônica", 19f, TXT, true), LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(10) })
        addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        if (right != null) addView(right)
    }

    private fun chipView(t: String, fg: Int, bg: Int) = tv(t, 13f, fg, true).apply {
        setPadding(dp(12), dp(6), dp(12), dp(6)); background = shape(bg, 99)
    }

    private fun setChip(t: String, fg: Int, bg: Int) { chip.text = t; chip.setTextColor(fg); chip.background = shape(bg, 99) }

    /** kind: 0 primário (amarelo), 1 secundário, 2 perigo, 3 texto */
    private fun button(t: String, kind: Int, click: () -> Unit): Button = Button(this).apply {
        text = t; isAllCaps = false; textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        stateListAnimator = null
        when (kind) {
            0 -> { background = ripple(shape(ACC, 16)); setTextColor(ACC_TXT) }
            1 -> { background = ripple(shape(Color.TRANSPARENT, 16, FIELD)); setTextColor(MUTED) }
            2 -> { background = ripple(shape(Color.TRANSPARENT, 16, RED_LINE)); setTextColor(RED) }
            else -> { background = ripple(shape(Color.TRANSPARENT, 16)); setTextColor(MUTED) }
        }
        setOnClickListener { click() }
    }

    private fun field(value: String, secret: Boolean) = EditText(this).apply {
        setText(value); setTextColor(TXT); setHintTextColor(MUTED); textSize = 16f; setSingleLine()
        background = shape(BG, 12, FIELD); setPadding(dp(14), 0, dp(14), 0)
        inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else 0)
    }

    private fun stat(caption: String): Stat {
        val c = card(12)
        c.addView(tv(caption, 11f, MUTED))
        val v = tv("—", 20f, TXT, true); c.addView(v, lp(top = 8))
        val s = tv("", 12f, MUTED); c.addView(s, lp(top = 2))
        return Stat(c, v, s)
    }

    // ---------------- tela inicial ----------------
    private fun roleCard(title: String, sub: String, click: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16)); minimumHeight = dp(104)
        addView(tv(title, 20f, TXT, true)); addView(tv(sub, 13f, MUTED), lp(top = 4))
        setOnClickListener { click() }
    }

    private fun selectRole(r: String) {
        role = r; Config.setRole(this, r)
        babyCard.background = shape(if (r == "baby") ACC_DIM else CARD, 20, if (r == "baby") ACC else STROKE)
        parentCard.background = shape(if (r == "parent") ACC_DIM else CARD, 20, if (r == "parent") ACC else STROKE)
    }

    private fun showHome() {
        screen = 0
        val col = column()
        col.addView(header(tv("v${Updater.installedCode(this)}", 13f, MUTED)))
        col.addView(tv("Quem é este aparelho?", 28f, TXT, true), lp(top = 24))
        col.addView(tv("Use o mesmo app nos dois celulares.", 14f, MUTED), lp(top = 6))
        babyCard = roleCard("Bebê", "Transmite o som") { selectRole("baby") }
        parentCard = roleCard("Pais", "Ouve o quarto") { selectRole("parent") }
        val roles = LinearLayout(this)
        roles.addView(babyCard, cell(end = 6)); roles.addView(parentCard, cell(start = 6))
        col.addView(roles, lp(top = 20))
        selectRole(Config.role(this))

        val f = card()
        f.addView(tv("Nome da rede", 13f, MUTED))
        nameEt = field(Config.suffix(this), false); f.addView(nameEt, lp(h = dp(48), top = 6))
        f.addView(tv("Senha da rede", 13f, MUTED), lp(top = 14))
        passEt = field(Config.pass(this), true); f.addView(passEt, lp(h = dp(48), top = 6))
        f.addView(tv("A senha deve ser igual nos dois aparelhos.", 12f, MUTED), lp(top = 10))
        col.addView(f, lp(top = 16))

        status = tv("", 13f, ACC); col.addView(status, lp(top = 12))
        col.addView(button("Continuar", 0) { pick(role) }, lp(h = dp(56), top = 12))
        col.addView(button("Buscar atualização", 3) { checkUpdate(true) }, lp(h = dp(48), top = 4))
        setScreen(col)
    }

    private fun pick(r: String) {
        val name = nameEt.text.toString().trim()
        val pass = passEt.text.toString()
        val err = Config.validate(name, pass)
        if (err != null) { status.text = err; return }
        Config.save(this, name, pass)
        role = r
        val p = mutableListOf<String>()
        if (r == "baby") p += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33) { p += Manifest.permission.POST_NOTIFICATIONS; p += Manifest.permission.NEARBY_WIFI_DEVICES }
        else p += Manifest.permission.ACCESS_FINE_LOCATION
        askPerms.launch(p.toTypedArray())
    }

    private fun launchRole() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName))
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        if (role == "baby") {
            startForegroundService(Intent(this, BabyService::class.java))
            showBaby()
        } else {
            startForegroundService(Intent(this, ParentService::class.java))
            ParentService.onStatus = { runOnUiThread { applyParentStatus(it) } }
            wantListen = false
            showParent()
            applyParentStatus(ParentService.lastStatus)
        }
    }

    // ---------------- tela do bebê ----------------
    private fun showBaby() {
        screen = 1
        val col = column()
        col.addView(header(chipView("● Ativo", ACC, ACC_DIM)))
        val c = card()
        c.addView(tv("Modo bebê", 13f, MUTED))
        c.addView(tv("Transmitindo sob comando", 24f, TXT, true), lp(top = 10))
        c.addView(tv("Os pais ligam e desligam o áudio pelo aparelho deles. Pode deixar o app em segundo plano.", 14f, MUTED), lp(top = 8))
        c.addView(tv("Rede: ${Config.ssid(this)}", 13f, MUTED), lp(top = 14))
        col.addView(c, lp(top = 20))
        col.addView(button("Encerrar", 1) {
            stopService(Intent(this, BabyService::class.java)); finish()
        }, lp(h = dp(56), top = 20))
        setScreen(col)
    }

    // ---------------- tela dos pais ----------------
    private fun showParent() {
        screen = 2
        val col = column()
        chip = chipView("● Conectando", MUTED, CARD)
        col.addView(header(chip))

        val hero = card()
        hero.addView(tv("Som do quarto", 13f, MUTED))
        meter = LevelView(this, ACC, STROKE); hero.addView(meter, lp(h = dp(72), top = 12))
        headline = tv("Iniciando…", 28f, TXT, true); hero.addView(headline, lp(top = 12))
        detail = tv("", 13f, MUTED); hero.addView(detail, lp(top = 4))
        col.addView(hero, lp(top = 20))

        sBatt = stat("BATERIA"); sSig = stat("SINAL WI-FI"); sDrop = stat("QUEDAS")
        val row = LinearLayout(this)
        row.addView(sBatt.box, cell(end = 5)); row.addView(sSig.box, cell(5, 5)); row.addView(sDrop.box, cell(start = 5))
        col.addView(row, lp(top = 14))

        val vc = card()
        vc.addView(tv("Modo VOX", 13f, MUTED))
        val seg = LinearLayout(this).apply { background = shape(BG, 14); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        voxBtns = listOf("Desl.", "Alta", "Média", "Baixa").mapIndexed { i, t ->
            tv(t, 14f, MUTED, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { Config.setVox(this@MainActivity, i); paintVox(); cmd(ParentService.A_VOX) }
            }
        }
        voxBtns.forEach { seg.addView(it, LinearLayout.LayoutParams(0, dp(44), 1f)) }
        vc.addView(seg, lp(top = 10))
        col.addView(vc, lp(top = 14))
        paintVox()

        listenBtn = button("Ouvir", 0) { toggleListen() }
        col.addView(listenBtn, lp(h = dp(56), top = 18))
        val row2 = LinearLayout(this)
        row2.addView(button("Silenciar alarme", 2) { cmd(ParentService.A_SILENCE) }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(5) })
        row2.addView(button("Encerrar", 1) { cmd(ParentService.A_QUIT); finish() }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(5) })
        col.addView(row2, lp(top = 10))
        setScreen(col)
        ui.removeCallbacks(ticker); ui.post(ticker)
    }

    private fun paintVox() {
        val m = Config.voxMode(this)
        voxBtns.forEachIndexed { i, b ->
            if (i == m) { b.background = shape(ACC, 11); b.setTextColor(ACC_TXT) }
            else { b.background = null; b.setTextColor(MUTED) }
        }
    }

    private fun toggleListen() {
        wantListen = !wantListen
        cmd(if (wantListen) ParentService.A_LISTEN else ParentService.A_STOP)
        paintListen()
    }

    private fun paintListen() {
        listenBtn.text = if (wantListen) "Parar de ouvir" else "Ouvir"
    }

    /** Traduz o texto de status do ParentService (inalterado) para os componentes da tela. */
    private fun applyParentStatus(s: String) {
        if (screen != 2) return
        val lines = s.split("\n")
        val head = lines.first()
        var battL = ""; var sigL = ""; var dropL = ""; var extra = ""
        for (l in lines.drop(1)) when {
            l.startsWith("Bateria do bebê:") -> battL = l
            l.startsWith("Sinal Wi-Fi:") -> sigL = l
            l.startsWith("Quedas de link:") -> dropL = l
            else -> extra = l
        }
        when {
            head.startsWith("Ouvindo") -> {
                wantListen = true
                setChip("● Conectado", ACC, ACC_DIM)
                headline.text = "Ouvindo"
                detail.text = when {
                    head.contains("silêncio") -> "VOX · silêncio"
                    head.contains("VOX") -> "VOX · som detectado"
                    else -> "Áudio contínuo"
                }
            }
            head.startsWith("Conectado") -> {
                wantListen = false
                setChip("● Conectado", ACC, ACC_DIM)
                headline.text = "Áudio desligado"; detail.text = "Toque em Ouvir para começar"
            }
            head.startsWith("SEM CONEXÃO") -> {
                setChip("● Sem conexão", RED, RED_BG)
                headline.text = "Sem conexão"; detail.text = if (extra.isNotEmpty()) extra else "Tentando reconectar…"
            }
            head.startsWith("Procurando") || head.startsWith("Conectando") -> {
                setChip("● Conectando", MUTED, CARD)
                headline.text = "Conectando…"; detail.text = head
            }
            else -> { setChip("● …", MUTED, CARD); headline.text = head; detail.text = extra }
        }
        paintListen()

        val bm = Regex("Bateria do bebê: (\\d+)%( \\(carregando\\))?( \\(última leitura\\))?").find(battL)
        if (bm != null) {
            val pct = bm.groupValues[1].toInt()
            val chg = bm.groupValues[2].isNotEmpty(); val old = bm.groupValues[3].isNotEmpty()
            sBatt.value.text = "$pct%"; sBatt.value.setTextColor(if (pct <= 15 && !chg) RED else TXT)
            sBatt.sub.text = if (chg) "carregando" else if (old) "última leitura" else "na bateria"
        } else { sBatt.value.text = "—"; sBatt.value.setTextColor(TXT); sBatt.sub.text = "sem leitura" }

        val sm = Regex("Sinal Wi-Fi: \\S+ (\\S+) \\((-?\\d+) dBm\\)").find(sigL)
        if (sm != null) { sSig.value.text = "${sm.groupValues[2]} dBm"; sSig.sub.text = sm.groupValues[1] }
        else { sSig.value.text = "—"; sSig.sub.text = "sem leitura" }

        val dm = Regex("Quedas de link: (\\d+) \\(última: (\\S+) ").find(dropL)
        if (dm != null) { sDrop.value.text = dm.groupValues[1]; sDrop.sub.text = "última ${dm.groupValues[2]}" }
        else { sDrop.value.text = "0"; sDrop.sub.text = "nenhuma" }
    }

    // ---------------- Atualização via GitHub Releases ----------------
    private fun checkUpdate(manual: Boolean) {
        Thread {
            val info = try { Updater.check(this) } catch (e: Exception) { null }
            runOnUiThread {
                if (info != null && (manual || screen == 0)) askUpdate(info)
                else if (manual && screen == 0) status.text = "Nenhuma atualização encontrada (ou sem internet)."
            }
        }.start()
    }

    private fun askUpdate(info: Updater.Info) {
        val notes = info.notes.trim().take(300)
        AlertDialog.Builder(this)
            .setTitle("Atualização disponível (${info.tag})")
            .setMessage((if (notes.isEmpty()) "" else notes + "\n\n") + "Atualizar agora?")
            .setPositiveButton("Sim") { _, _ -> startDownload(info) }
            .setNegativeButton("Não", null)
            .show()
    }

    private fun startDownload(info: Updater.Info) {
        status.text = "Baixando atualização… 0%"
        Thread {
            try {
                val f = Updater.download(this, info) { p -> runOnUiThread { status.text = "Baixando atualização… $p%" } }
                runOnUiThread { status.text = "Download concluído."; installOrAskPermission(f) }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Falha no download: ${e.message}" }
            }
        }.start()
    }

    private fun installOrAskPermission(f: File) {
        if (packageManager.canRequestPackageInstalls()) {
            Updater.install(this, f)
        } else {
            pendingApk = f
            status.text = "Permita instalar apps desta fonte e volte ao app para concluir."
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        }
    }

    override fun onResume() {
        super.onResume()
        pendingApk?.let {
            if (packageManager.canRequestPackageInstalls()) { pendingApk = null; Updater.install(this, it) }
        }
        if (screen == 2) { applyParentStatus(ParentService.lastStatus); ui.removeCallbacks(ticker); ui.post(ticker) }
    }

    override fun onPause() { ui.removeCallbacks(ticker); super.onPause() }

    private fun cmd(a: String) { startService(Intent(this, ParentService::class.java).setAction(a)) }

    override fun onDestroy() { ParentService.onStatus = null; ui.removeCallbacks(ticker); super.onDestroy() }
}
