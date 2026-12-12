package com.example.chessoverlay

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val reqCapture = 1
    private lateinit var modeBtn: Button
    private lateinit var linesBtn: Button
    private lateinit var panelBtn: Button
    private lateinit var modeInfo: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            textSize = 16f
            text = "Melhor Jogador Blitz\n\n" +
                "DOIS MODOS:\n\n" +
                "A) NAVEGADOR DO APP (recomendado, online e bots)\n" +
                "O chess.com abre dentro do app e o tabuleiro e lido pela propria pagina: " +
                "sem captura de tela, sem calibracao e sem seta piscando. Funciona em partida online, " +
                "contra bots e invertido (jogando de pretas).\n" +
                "1. Toque em Abrir no navegador do app.\n" +
                "2. Entre com usuario e senha (login pelo Google costuma ser recusado dentro do app).\n" +
                "3. Escolha uma partida. As setas aparecem na sua vez.\n" +
                "4. Ative Auto para jogar sozinho. Rapido usa uma busca curta para partidas de 1 minuto.\n" +
                "5. Variar vale quando Rapido esta desligado.\n\n" +
                "B) SOBREPOSICAO (modo antigo, so para bots/analise)\n" +
                "1. Escolha o modo e o no de setas abaixo.\n" +
                "2. Toque em Iniciar e conceda as permissoes.\n" +
                "3. Abra o chess.com numa partida NOVA (posicao inicial) para calibrar.\n" +
                "4. Na notificacao ha Pausar/Retomar."
        })
        fun btn(label: String, action: () -> Unit): Button = Button(this).apply {
            text = label
            setOnClickListener { action() }
            root.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        btn("Abrir no navegador do app (online)") {
            startActivity(Intent(this, BrowserActivity::class.java))
        }

        modeBtn = btn("") { Settings.nextMode(this); refresh() }
        modeInfo = TextView(this).apply { textSize = 13f }
        root.addView(modeInfo)
        linesBtn = btn("") { Settings.nextLines(this); refresh() }
        panelBtn = btn("") { Settings.nextPanel(this); refresh() }

        btn("Iniciar sobreposicao (modo antigo)") { start() }
        btn("Parar sobreposicao") {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
        }
        btn("Recalibrar (apagar calibracao)") {
            getSharedPreferences("calib", 0).edit().clear().apply()
            Toast.makeText(this, "Calibracao apagada", Toast.LENGTH_SHORT).show()
        }
        refresh()
        setContentView(ScrollView(this).apply { addView(root) })
        if (intent?.getBooleanExtra("autostart", false) == true) window.decorView.post { start() }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra("autostart", false) == true) window.decorView.post { start() }
    }

    private fun refresh() {
        val m = Settings.mode(this)
        modeBtn.text = "Modo: " + Settings.MODES[m]
        modeInfo.text = Settings.MODES[m] + ": " + Settings.MODE_INFO[m] + ". Vale na proxima vez que tocar em Iniciar."
        linesBtn.text = "Setas (melhores lances): " + Settings.lines(this)
        panelBtn.text = "Painel de texto: " + Settings.PANELS[Settings.panel(this)]
    }

    private fun start() {
        if (!AndroidSettings.canDrawOverlays(this)) {
            startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCapture && resultCode == RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, CaptureService::class.java).putExtra("code", resultCode).putExtra("data", data)
            )
            moveTaskToBack(true)
        }
    }
}
