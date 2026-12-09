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
            text = "Melhor Jogador de Xadrez v4\n\n" +
                "Uso: só em partidas contra bots, treino ou análise.\n\n" +
                "1. Escolha o modo e o nº de setas abaixo.\n" +
                "2. Toque em Iniciar e conceda as permissões.\n" +
                "3. Abra o chess.com numa partida NOVA (peças na posição inicial) para o app se calibrar. " +
                "Depois de calibrado, ele funciona até no meio de uma partida.\n" +
                "4. Quando for sua vez, as setas mostram os melhores lances (a casa de origem e a de destino ficam pintadas).\n" +
                "5. Na notificação há o botão Pausar/Retomar para esconder tudo sem parar o app."
        })
        fun btn(label: String, action: () -> Unit): Button = Button(this).apply {
            text = label
            setOnClickListener { action() }
            root.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        modeBtn = btn("") { Settings.nextMode(this); refresh() }
        modeInfo = TextView(this).apply { textSize = 13f }
        root.addView(modeInfo)
        linesBtn = btn("") { Settings.nextLines(this); refresh() }
        panelBtn = btn("") { Settings.nextPanel(this); refresh() }

        btn("Iniciar") { start() }
        btn("Parar") {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
        }
        btn("Recalibrar (apagar calibração)") {
            getSharedPreferences("calib", 0).edit().clear().apply()
            Toast.makeText(this, "Calibração apagada", Toast.LENGTH_SHORT).show()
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
        modeBtn.text = "Modo: ${Settings.MODES[m]}"
        modeInfo.text = "${Settings.MODES[m]}: ${Settings.MODE_INFO[m]}. Vale na próxima vez que tocar em Iniciar."
        linesBtn.text = "Setas (melhores lances): ${Settings.lines(this)}"
        panelBtn.text = "Painel de texto: ${Settings.PANELS[Settings.panel(this)]}"
    }

    private fun start() {
        if (!AndroidSettings.canDrawOverlays(this)) {
            startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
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
