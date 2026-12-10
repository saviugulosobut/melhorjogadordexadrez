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
    private lateinit var smoothBtn: Button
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
            text = "Melhor Jogador de Xadrez v6\n\n" +
                "DOIS MODOS:\n\n" +
                "A) NAVEGADOR DO APP (recomendado, online e bots)\n" +
                "O app lê os dados do tabuleiro na página, sem captura de tela nem calibração.\n" +
                "1. Escolha o modo e o numero de setas antes de abrir o navegador.\n" +
                "2. Toque em Treinar contra bots e escolha um bot.\n" +
                "3. Toque na seta do menu para ver o estado da leitura ou recarregar a página.\n" +
                "O modo Profundo pode levar ate 60 segundos por posicao.\n\n" +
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

        btn("Treinar contra bots") {
            startActivity(Intent(this, BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_OPEN_BOTS, true))
        }
        btn("Abrir Chess.com no navegador do app") {
            startActivity(Intent(this, BrowserActivity::class.java))
        }

        smoothBtn = btn("") { Settings.setSmooth(this, !Settings.smooth(this)); refresh() }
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
        smoothBtn.text = "Suavidade: " + if (Settings.smooth(this)) "ligada" else "desligada"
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
