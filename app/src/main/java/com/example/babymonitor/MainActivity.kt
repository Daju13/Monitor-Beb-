package com.example.babymonitor

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var box: LinearLayout
    private lateinit var nameEt: EditText
    private lateinit var passEt: EditText
    private lateinit var voxBtn: Button
    private var role = ""
    private var pendingApk: File? = null

    // Paleta Baby Care: creme, carvão suave e amarelo-mel no lugar do verde.
    private val cream = Color.rgb(250, 248, 242)
    private val surface = Color.WHITE
    private val ink = Color.rgb(57, 52, 43)
    private val muted = Color.rgb(125, 116, 99)
    private val honey = Color.rgb(211, 166, 59)
    private val honeySoft = Color.rgb(255, 244, 213)
    private val line = Color.rgb(235, 228, 213)
    private val danger = Color.rgb(183, 75, 63)
    private val blue = Color.rgb(79, 116, 153)

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) launchRole() else status.text = "Permissões necessárias negadas."
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = cream
        window.navigationBarColor = cream
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(28))
            setBackgroundColor(cream)
        }
        status = bodyText("Escolha como este aparelho será usado.", 15, muted)
        buildSetupScreen()
        setContentView(ScrollView(this).apply {
            setBackgroundColor(cream)
            clipToPadding = false
            addView(box)
        })
        checkUpdate(false)
    }

    private fun buildSetupScreen() {
        box.removeAllViews()
        addEyebrow("BABÁ ELETRÔNICA")
        addTitle("Cuidado por perto.")
        addBody("Uma conexão simples e tranquila entre o aparelho do bebê e o dos pais.")
        addGap(22)

        val configCard = card()
        configCard.addView(fieldLabel("NOME DA REDE"))
        nameEt = EditText(this).apply {
            setText(Config.suffix(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 16f
            setTextColor(ink)
            setHintTextColor(muted)
            backgroundTintList = ColorStateList.valueOf(honey)
            setSingleLine(true)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        configCard.addView(nameEt, matchWrap())
        configCard.addView(fieldLabel("SENHA DA REDE"))
        passEt = EditText(this).apply {
            setText(Config.pass(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            textSize = 16f
            setTextColor(ink)
            setHintTextColor(muted)
            backgroundTintList = ColorStateList.valueOf(honey)
            setSingleLine(true)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        configCard.addView(passEt, matchWrap())
        configCard.addView(bodyText("Use o mesmo nome e senha nos dois aparelhos. A senha deve ter de 8 a 63 caracteres.", 12, muted).apply {
            setPadding(0, dp(10), 0, 0)
        })
        box.addView(configCard, matchWrap())

        addGap(22)
        addEyebrow("COMEÇAR")
        addActionButton("Este aparelho é o bebê", honey, ink) { pick("baby") }
        addActionButton("Este aparelho é dos pais", ink, Color.WHITE) { pick("parent") }
        addGap(8)
        addActionButton("Buscar atualização", surface, ink, outlined = true) { checkUpdate(true) }
        addGap(14)
        box.addView(status.apply { text = "Versão instalada: v${Updater.installedCode(this@MainActivity)}" })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = rounded(surface, 20, line, 1)
        elevation = dp(2).toFloat()
    }

    private fun rounded(color: Int, radius: Int, stroke: Int? = null, strokeWidth: Int = 0) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(strokeWidth), stroke)
        }

    private fun addEyebrow(t: String) {
        box.addView(TextView(this).apply {
            text = t
            textSize = 11f
            letterSpacing = 0.14f
            setTextColor(honey)
            setTypeface(typeface, Typeface.BOLD)
        }, matchWrap())
    }

    private fun addTitle(t: String) {
        box.addView(TextView(this).apply {
            text = t
            textSize = 30f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(6))
        }, matchWrap())
    }

    private fun addBody(t: String) {
        box.addView(bodyText(t, 15, muted), matchWrap())
    }

    private fun bodyText(t: String, size: Int, color: Int) = TextView(this).apply {
        text = t
        textSize = size.toFloat()
        setTextColor(color)
        setLineSpacing(dp(3).toFloat(), 1f)
    }

    private fun fieldLabel(t: String) = TextView(this).apply {
        text = t
        textSize = 11f
        letterSpacing = 0.09f
        setTextColor(muted)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(8), 0, dp(2))
    }

    private fun addGap(height: Int) {
        box.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun addActionButton(t: String, color: Int, textColor: Int, outlined: Boolean = false, click: () -> Unit): Button {
        val b = Button(this).apply {
            text = t
            textSize = 14f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textColor)
            background = if (outlined) rounded(surface, 14, line, 1) else rounded(color, 14)
            backgroundTintList = null
            minHeight = dp(52)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            elevation = if (outlined) 0f else dp(1).toFloat()
            setOnClickListener { click() }
        }
        box.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)).apply {
            bottomMargin = dp(10)
        })
        return b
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

    private fun voxLabel(m: Int) =
        arrayOf("VOX: desligado", "VOX: sensibilidade alta", "VOX: sensibilidade média", "VOX: sensibilidade baixa")[m]

    private fun launchRole() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName))
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

        box.removeAllViews()
        addEyebrow(if (role == "baby") "MODO BEBÊ" else "MODO PAIS")
        addTitle(if (role == "baby") "Aparelho do bebê" else "Monitoramento")
        addBody(if (role == "baby") "O aparelho está pronto para transmitir o áudio quando solicitado." else "Controles rápidos para acompanhar o ambiente do bebê.")
        addGap(18)

        val statusCard = card()
        statusCard.addView(fieldLabel("STATUS DA CONEXÃO"))
        status = bodyText("", 16, ink).apply {
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(4))
        }
        statusCard.addView(status, matchWrap())
        box.addView(statusCard, matchWrap())

        if (role == "baby") {
            startForegroundService(Intent(this, BabyService::class.java))
            status.text = "Modo BEBÊ ativo. Pode deixar o app em segundo plano.\nRede: ${Config.ssid(this)}"
        } else {
            startForegroundService(Intent(this, ParentService::class.java))
            ParentService.onStatus = { runOnUiThread { status.text = it } }
            status.text = ParentService.lastStatus
            addGap(18)
            addEyebrow("CONTROLES")
            addActionButton("Ouvir", honey, ink) { cmd(ParentService.A_LISTEN) }
            addActionButton("Parar de ouvir", surface, ink, outlined = true) { cmd(ParentService.A_STOP) }
            voxBtn = addActionButton(voxLabel(Config.voxMode(this)), honeySoft, ink) {
                val m = (Config.voxMode(this) + 1) % 4
                Config.setVox(this, m)
                voxBtn.text = voxLabel(m)
                cmd(ParentService.A_VOX)
            }
            addActionButton("Silenciar alarme", Color.rgb(250, 235, 231), danger) { cmd(ParentService.A_SILENCE) }
        }
        addGap(16)
        addActionButton("Encerrar", surface, muted, outlined = true) {
            if (role == "baby") stopService(Intent(this, BabyService::class.java)) else cmd(ParentService.A_QUIT)
            finish()
        }
    }

    // ---------------- Atualização via GitHub Releases ----------------
    private fun checkUpdate(manual: Boolean) {
        Thread {
            val info = try { Updater.check(this) } catch (e: Exception) { null }
            runOnUiThread {
                if (info != null) askUpdate(info)
                else if (manual) status.text = "Nenhuma atualização encontrada (ou sem internet)."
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
    }

    private fun cmd(a: String) { startService(Intent(this, ParentService::class.java).setAction(a)) }

    override fun onDestroy() { ParentService.onStatus = null; super.onDestroy() }
}
