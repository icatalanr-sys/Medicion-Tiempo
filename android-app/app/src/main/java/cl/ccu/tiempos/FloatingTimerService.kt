package cl.ccu.tiempos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class FloatingTimerService : Service() {
    companion object {
        const val ACTION_STOP_TIMER = "cl.ccu.tiempos.ACTION_STOP_TIMER"
        private const val CHANNEL_ID = "ccu_floating_timer"
    }

    data class TimerItem(
        val idRegistro: String,
        val patente: String,
        val eett: String,
        val startEpochMs: Long,
        val metaMin: Int,
        val usuarioCorreo: String = "",
        val apiUrl: String = "",
        var txtTimer: TextView? = null
    )

    private lateinit var windowManager: WindowManager
    private var rootView: LinearLayout? = null
    private lateinit var txtHeader: TextView
    private lateinit var rowsContainer: LinearLayout
    private val items = LinkedHashMap<String, TimerItem>()
    private var collapsed = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            items.values.forEach { item ->
                val diff = (now - item.startEpochMs).coerceAtLeast(0L)
                val mins = (diff / 60000L).toInt()
                val secs = ((diff % 60000L) / 1000L).toInt()
                item.txtTimer?.apply {
                    text = String.format("%02d:%02d", mins, secs)
                    setTextColor(if (diff > item.metaMin * 60000L) Color.parseColor("#f87171") else Color.parseColor("#4ade80"))
                }
            }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val idRegistro = intent?.getStringExtra("idRegistro") ?: return START_NOT_STICKY
        val patente = intent.getStringExtra("patente") ?: "CAMIÓN"
        val eett = intent.getStringExtra("eett") ?: ""
        val startEpochMs = intent.getLongExtra("startEpochMs", System.currentTimeMillis())
        val metaMin = intent.getIntExtra("metaMin", 45)
        val usuarioCorreo = intent.getStringExtra("usuarioCorreo") ?: ""
        val apiUrl = intent.getStringExtra("apiUrl") ?: ""

        items[idRegistro] = TimerItem(idRegistro, patente, eett, startEpochMs, metaMin, usuarioCorreo, apiUrl)
        collapsed = false

        startForeground(101, buildNotification())
        ensureOverlay()
        rebuildRows()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Temporizador Flotante", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("CCU Tiempos (${items.size} activo/s)")
            .setContentText("Widget flotante activo")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .build()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun ensureOverlay() {
        if (rootView != null) return

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#0f172a"))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(2), Color.parseColor("#007a33"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        txtHeader = TextView(this).apply {
            text = "📌 Tiempos (0)"
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, dp(8), 0)
        }

        val btnToggle = TextView(this).apply {
            text = "▾"
            setTextColor(Color.parseColor("#cbd5e1"))
            textSize = 15f
            setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener {
                collapsed = !collapsed
                rowsContainer.visibility = if (collapsed) View.GONE else View.VISIBLE
                text = if (collapsed) "▸" else "▾"
            }
        }

        val btnClose = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#94a3b8"))
            textSize = 15f
            setPadding(dp(6), 0, dp(2), 0)
            setOnClickListener { stopSelf() }
        }

        header.addView(txtHeader)
        header.addView(btnToggle)
        header.addView(btnClose)

        rowsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(header)
        container.addView(rowsContainer)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(100)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        container.setOnTouchListener(object : View.OnTouchListener {
            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        windowManager.updateViewLayout(container, params)
                        return true
                    }
                }
                return false
            }
        })

        rootView = container
        windowManager.addView(container, params)
    }

    private fun rebuildRows() {
        txtHeader.text = "📌 Tiempos (${items.size})"
        rowsContainer.visibility = if (collapsed) View.GONE else View.VISIBLE
        rowsContainer.removeAllViews()

        if (items.isEmpty()) {
            handler.postDelayed({ if (items.isEmpty()) stopSelf() }, 1500L)
            return
        }

        items.values.forEach { item ->
            val rowBg = GradientDrawable().apply {
                setColor(Color.parseColor("#1e293b"))
                cornerRadius = dp(10).toFloat()
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(dp(8), dp(6), dp(8), dp(6))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = dp(6)
                layoutParams = lp
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, dp(10), 0)
            }
            val txtPat = TextView(this).apply {
                text = "🚛 ${item.patente}"
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
            }
            val txtTime = TextView(this).apply {
                text = "00:00"
                setTextColor(Color.parseColor("#4ade80"))
                textSize = 18f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            }
            item.txtTimer = txtTime
            infoCol.addView(txtPat)
            infoCol.addView(txtTime)

            val btnBg = GradientDrawable().apply {
                setColor(Color.parseColor("#dc2626"))
                cornerRadius = dp(7).toFloat()
            }
            val btnStop = Button(this).apply {
                text = "⏹ PARAR"
                setTextColor(Color.WHITE)
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                background = btnBg
                setPadding(dp(10), dp(4), dp(10), dp(4))
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setOnClickListener {
                    val stopMs = System.currentTimeMillis()
                    finalizarEnServidorDesdeServicio(item, stopMs)
                    val stopIntent = Intent(ACTION_STOP_TIMER).apply {
                        setPackage(packageName)
                        putExtra("idRegistro", item.idRegistro)
                    }
                    sendBroadcast(stopIntent)
                    items.remove(item.idRegistro)
                    rebuildRows()
                }
            }

            val btnUnpin = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#94a3b8"))
                textSize = 13f
                setPadding(dp(8), dp(2), dp(2), dp(2))
                setOnClickListener {
                    items.remove(item.idRegistro)
                    rebuildRows()
                }
            }

            row.addView(infoCol)
            row.addView(btnStop)
            row.addView(btnUnpin)
            rowsContainer.addView(row)
        }
    }

    private fun finalizarEnServidorDesdeServicio(item: TimerItem, stopMs: Long) {
        if (item.apiUrl.isBlank() || item.usuarioCorreo.isBlank()) return
        val appCtx = applicationContext
        Thread {
            try {
                val payload = JSONObject().apply {
                    put("action", "finalizarDescarga")
                    put("args", JSONArray().apply {
                        put(item.idRegistro)
                        put(item.usuarioCorreo)
                        put("")
                        put(stopMs)
                    })
                }
                val conn = (URL(item.apiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    instanceFollowRedirects = true
                    doOutput = true
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("Content-Type", "text/plain;charset=utf-8")
                }
                OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(payload.toString()) }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                conn.disconnect()
                if (body.isNotBlank()) {
                    val json = JSONObject(body)
                    if (json.optBoolean("ok", false)) {
                        val data = json.optJSONObject("data")
                        val mins = data?.optDouble("duracionMin", 0.0) ?: 0.0
                        handler.post {
                            Toast.makeText(appCtx, "✅ ${item.patente} finalizada ($mins min)", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        items.clear()
        rootView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        rootView = null
        super.onDestroy()
    }
}
