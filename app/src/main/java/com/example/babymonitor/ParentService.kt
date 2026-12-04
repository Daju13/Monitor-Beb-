package com.example.babymonitor

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiInfo
import android.net.wifi.WifiNetworkSpecifier
import android.os.*
import java.io.*
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Aparelho dos pais: entra na rede do bebê (Wi-Fi comum, via WifiNetworkSpecifier), recebe áudio, toca, e alarma se o link cair. */
class ParentService : Service() {
    companion object {
        const val A_LISTEN = "listen"; const val A_STOP = "stop"; const val A_SILENCE = "silence"; const val A_QUIT = "quit"; const val A_VOX = "vox"
        @Volatile var onStatus: ((String) -> Unit)? = null
        @Volatile var lastStatus = "Iniciando…"
        @Volatile var level = 0          // nível do áudio recebido, 0..100 (medidor da tela)
        @Volatile var levelAt = 0L
    }

    private val io = Executors.newCachedThreadPool()
    private val hb = Executors.newSingleThreadScheduledExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private var cb: ConnectivityManager.NetworkCallback? = null
    private var track: AudioTrack? = null
    private var ringtone: Ringtone? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var t0 = 0L
    @Volatile private var running = false
    @Volatile private var listening = false
    @Volatile private var up = false
    @Volatile private var everUp = false
    @Volatile private var silenced = false
    @Volatile private var failCount = 0
    @Volatile private var tick = 0L          // última prova de vida do laço de rede
    @Volatile private var quitting = false
    @Volatile private var lastErr = ""
    @Volatile private var downSince = 0L
    @Volatile private var drops = 0
    @Volatile private var lastDrop = ""
    @Volatile private var vox = 0
    @Volatile private var soundNow = false
    @Volatile private var trackPlaying = false
    @Volatile private var lastAudioAt = 0L
    @Volatile private var rssi: Int? = null
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var net: Network? = null
    @Volatile private var goAddr: InetAddress? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == A_QUIT) {          // encerramento deliberado: desarma o dead-man
            quitting = true; DeadMan.cancel(this); stopSelf(); return START_NOT_STICKY
        }
        startForeground(2, fgNotification("Babá eletrônica", "Monitorando"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (!running) boot()
        when (i?.action) {
            A_LISTEN -> setListening(true)
            A_STOP -> setListening(false)
            A_SILENCE -> { silenced = true; alarm(false) }
            A_VOX -> sendVox()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    @SuppressLint("WakelockTimeout")
    private fun boot() {
        running = true; t0 = SystemClock.elapsedRealtime(); tick = t0
        DeadMan.clear(this)
        vox = Config.voxMode(this)
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bm:parent").apply { acquire() }
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "bm:wifi").apply { acquire() }

        val minBuf = AudioTrack.getMinBufferSize(Proto.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(Proto.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(minBuf, Proto.FRAME_BYTES * Proto.CHUNK_FRAMES * 4))   // ~400 ms
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)   // caminho deep-buffer do áudio
            .setTransferMode(AudioTrack.MODE_STREAM).build()

        io.execute { linkLoop() }
        // Rearma o dead-man enquanto o laço de rede estiver vivo (rearma a cada 5 s, alarme em 30 s).
        hb.scheduleAtFixedRate({
            runCatching { if (SystemClock.elapsedRealtime() - tick < 15_000) DeadMan.arm(this) }
            runCatching { net?.let { n -> val r = rssiOf(cm.getNetworkCapabilities(n)); if (r != rssi) { rssi = r; push() } } }
        }, 0, 5, TimeUnit.SECONDS)
    }

    private fun linkLoop() {
        while (running) {
            tick = SystemClock.elapsedRealtime()
            val addr = goAddr
            if (addr == null) {
                if (cb == null) requestWifi()
                sleepQuiet(3000)
                if (goAddr == null) down()
                continue
            }
            try { session(addr) } catch (e: Exception) {
                failCount++
                if (up) { drops++; lastDrop = describe(e) }   // só conta quedas de um link que estava de pé
            }
            down()
            if (failCount >= 3) { resetNet(); failCount = 0 }   // refaz a conexão do zero
            sleepQuiet(1000)
        }
    }

    /** Conecta na rede DIRECT-... do bebê como um Wi-Fi comum. O Android pede confirmação ao usuário. */
    private fun requestWifi() {
        resetNet()
        val spec = WifiNetworkSpecifier.Builder()
            .setSsidPattern(PatternMatcher("DIRECT-", PatternMatcher.PATTERN_PREFIX))
            .setWpa2Passphrase(Config.pass(this)).build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec).build()
        val c = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                net = n; goAddr = gatewayOf(cm.getLinkProperties(n))
            }
            override fun onCapabilitiesChanged(n: Network, nc: NetworkCapabilities) {
                if (n == net) { rssi = rssiOf(nc); push() }
            }
            override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) {
                if (n == net) goAddr = gatewayOf(lp)
            }
            override fun onLost(n: Network) {
                if (n == net) { net = null; goAddr = null; rssi = null }
            }
            override fun onUnavailable() {
                lastErr = "Rede do bebê indisponível (recusada ou fora de alcance)"
                status(lastErr); resetNet()
            }
        }
        cb = c
        status("Conectando à rede do bebê… (aceite o pedido na tela, se aparecer)")
        cm.requestNetwork(req, c, 60_000)
    }

    private fun gatewayOf(lp: LinkProperties?): InetAddress =
        lp?.routes?.mapNotNull { it.gateway }?.firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }
            ?: InetAddress.getByName("192.168.49.1")      // IP padrão do Group Owner no Wi-Fi Direct

    private fun resetNet() {
        cb?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        cb = null; net = null; goAddr = null; rssi = null
    }

    private fun session(addr: InetAddress) {
        val n = net ?: throw IOException("sem rede")
        n.socketFactory.createSocket().use { s ->      // socket preso à rede do bebê
            s.connect(InetSocketAddress(addr, Proto.PORT), 3000)
            s.tcpNoDelay = true
            s.soTimeout = Proto.READ_TIMEOUT_MS   // sem quadro (áudio ou heartbeat) por 6 s => exceção
            val ins = DataInputStream(BufferedInputStream(s.getInputStream(), 16384))
            val o = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            out = o
            Proto.write(o, Proto.T_VOX, byteArrayOf(vox.toByte()))
            if (listening) Proto.write(o, Proto.T_START)
            val beat = hb.scheduleAtFixedRate({
                try { Proto.write(o, Proto.T_BEAT) } catch (e: IOException) { runCatching { s.close() } }
            }, 0, 1, TimeUnit.SECONDS)
            try {
                while (running) {
                    val f = Proto.read(ins)
                    tick = SystemClock.elapsedRealtime()
                    if (!up) {
                        up = true; everUp = true; downSince = 0L; lastErr = ""; silenced = false; failCount = 0
                        alarm(false); status(linkText())
                    }
                    if (f.type == Proto.T_BATT && f.payload.size >= 2) {
                        val p = f.payload[0].toInt() and 0xFF
                        battText = if (p == 255) "" else "Bateria do bebê: $p%" + if (f.payload[1].toInt() == 1) " (carregando)" else ""
                        push()
                        checkBattery(p, f.payload[1].toInt() == 1)
                    }
                    if (f.type == Proto.T_AUDIO && listening) {
                        if (ins.available() > Proto.FRAME_BYTES * 25) continue   // >500 ms acumulados: descarta
                        lastAudioAt = SystemClock.elapsedRealtime()
                        level = levelOf(f.payload); levelAt = lastAudioAt
                        if (!trackPlaying) { track?.play(); trackPlaying = true }
                        if (!soundNow) { soundNow = true; if (vox != 0) status(linkText()) }
                        track?.write(f.payload, 0, f.payload.size)
                    } else if (vox != 0 && trackPlaying && SystemClock.elapsedRealtime() - lastAudioAt > 1500) {
                        // VOX em silêncio: stop() toca o que já está no buffer e depois deixa o áudio do aparelho dormir
                        track?.stop(); trackPlaying = false
                        if (soundNow) { soundNow = false; status(linkText()) }
                    }
                }
            } finally { beat.cancel(true); out = null }
        }
    }

    private fun describe(e: Exception): String {
        val why = when (e) {
            is SocketTimeoutException -> "sem dados por ${Proto.READ_TIMEOUT_MS / 1000} s"
            is EOFException -> "bebê encerrou a conexão"
            else -> e.message ?: e.javaClass.simpleName
        }
        return java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()) + " " + why
    }

    private fun down() {
        up = false
        val now = SystemClock.elapsedRealtime()
        if (downSince == 0L) downSince = now
        val base = if (net == null) "Procurando a rede do bebê… (aceite o pedido na tela, se aparecer)"
                   else "SEM CONEXÃO com o bebê"
        status(base + if (lastErr.isNotEmpty()) "\n$lastErr" else "")
        if (running && !silenced && (everUp || now - t0 > 15_000) && now - downSince >= Proto.ALARM_GRACE_MS) alarm(true)
    }

    private fun setListening(on: Boolean) {
        listening = on
        if (!on) { track?.pause(); track?.flush(); trackPlaying = false; soundNow = false }   // ao ouvir, o play() vem com o 1º áudio
        io.execute {
            try { out?.let { Proto.write(it, if (on) Proto.T_START else Proto.T_STOP) } } catch (e: IOException) {}
        }
        if (up) status(linkText())
    }

    private fun alarm(on: Boolean) {
        ui.post {
            val vib = getSystemService(Vibrator::class.java)
            if (on) {
                if (ringtone?.isPlaying == true) return@post
                runCatching {
                    val am = getSystemService(AudioManager::class.java)
                    am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
                }
                ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))?.apply {
                    audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    isLooping = true; play()
                }
                vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 400), 0))
            } else {
                ringtone?.stop(); vib.cancel()
            }
        }
    }

    private fun sendVox() {
        vox = Config.voxMode(this)
        if (vox == 0) soundNow = false
        io.execute {
            try { out?.let { Proto.write(it, Proto.T_VOX, byteArrayOf(vox.toByte())) } } catch (e: IOException) {}
        }
        if (up) status(linkText())
    }

    /** Nível do áudio recebido em 0..100 (escala de -60 a 0 dBFS). */
    private fun levelOf(b: ByteArray): Int {
        var sum = 0L
        var i = 0
        while (i + 1 < b.size) {
            val s = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)).toShort().toInt()
            sum += s * s
            i += 2
        }
        val rms = Math.sqrt(sum.toDouble() / (b.size / 2).coerceAtLeast(1)).coerceAtLeast(1.0)
        val db = 20 * Math.log10(rms / 32768.0)
        return ((db + 60) / 60 * 100).toInt().coerceIn(0, 100)
    }

    private fun linkText(): String = when {
        !listening -> "Conectado (áudio desligado)"
        vox != 0 -> "Ouvindo (VOX: " + (if (soundNow) "som" else "silêncio") + ")"
        else -> "Ouvindo"
    }

    private fun rssiOf(nc: NetworkCapabilities?): Int? {
        val r = (nc?.transportInfo as? WifiInfo)?.rssi ?: nc?.signalStrength
        return if (r == null || r <= -127 || r == Int.MIN_VALUE) null else r
    }

    private fun bars(r: Int) = when {
        r >= -55 -> "▂▄▆█ excelente"
        r >= -65 -> "▂▄▆▁ bom"
        r >= -75 -> "▂▄▁▁ regular"
        else -> "▂▁▁▁ fraco"
    }

    // Alertas de bateria do bebê: uma notificação em 15% e outra em 10% (só se não estiver carregando).
    @Volatile private var notified15 = false
    @Volatile private var notified10 = false

    private fun checkBattery(p: Int, charging: Boolean) {
        if (p == 255) return
        if (charging || p > 20) {                       // recuperou: rearma os alertas e limpa os avisos
            if (notified15 || notified10) {
                val nm = getSystemService(NotificationManager::class.java)
                nm.cancel(10); nm.cancel(11)
            }
            notified15 = false; notified10 = false
            return
        }
        if (p <= 10 && !notified10) { notified10 = true; notified15 = true; notifyLow(p) }
        else if (p in 11..15 && !notified15) { notified15 = true; notifyLow(p) }
    }

    private fun notifyLow(p: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("bm_batt", "Bateria do bebê", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(if (p <= 10) 11 else 10, Notification.Builder(this, "bm_batt")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Bateria do bebê em $p%")
            .setContentText("Coloque o aparelho do bebê para carregar.")
            .setContentIntent(open).setAutoCancel(true).build())
    }

    @Volatile private var base = ""
    @Volatile private var battText = ""
    private fun status(s: String) { base = s; push() }
    private fun push() {
        val suffix = if (battText.isEmpty()) "" else "\n" + (if (up) battText else "$battText (última leitura)")
        val dropTxt = if (drops > 0) "\nQuedas de link: $drops (última: $lastDrop)" else ""
        val r = rssi
        val sig = if (net != null && r != null) "\nSinal Wi-Fi: ${bars(r)} ($r dBm)" else ""
        val t = base + suffix + sig + dropTxt
        lastStatus = t
        ui.post { onStatus?.invoke(t) }
    }
    private fun sleepQuiet(ms: Long) = try { Thread.sleep(ms) } catch (e: InterruptedException) {}

    override fun onDestroy() {
        running = false
        alarm(false)
        if (quitting) DeadMan.cancel(this)   // se foi o sistema que matou, o dead-man continua armado e dispara
        resetNet()
        runCatching { track?.release() }
        wake?.release(); wifiLock?.release()
        io.shutdownNow(); hb.shutdownNow()
        super.onDestroy()
    }
}
