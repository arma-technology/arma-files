package pl.arma.files

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import pl.arma.files.net.WebDavServer
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Ustawienia serwera WebDAV: port, login, hasło (w [SecretStore]) i foldery
 * do udostępnienia. Domyślnie tylko „Pobrane” — całą pamięć trzeba wybrać.
 */
class WebDavSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences("webdav", Context.MODE_PRIVATE)
    private val secrets by lazy { SecretStore(context) }

    var port: Int
        get() = prefs.getInt("port", WebDavServer.DEFAULT_PORT)
        set(value) = prefs.edit().putInt("port", value).apply()

    var user: String
        get() = prefs.getString("user", null) ?: "arma"
        set(value) = prefs.edit().putString("user", value).apply()

    /** Hasło losowane przy pierwszym użyciu. */
    var password: String
        get() = runCatching { secrets.get(PASSWORD) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: WebDavServer.randomPassword().also { password = it }
        set(value) = secrets.put(PASSWORD, value)

    var shared: Set<Share>
        get() = prefs.getStringSet("shares", null)?.mapNotNull { runCatching { Share.valueOf(it) }.getOrNull() }?.toSet() ?: setOf(Share.DOWNLOAD)
        set(value) = prefs.edit().putStringSet("shares", value.map { it.name }.toSet()).apply()

    /** Folder widoczny dla komputera pod nazwą [Share.label]. */
    enum class Share(val label: String) {
        DOWNLOAD("Download"),
        DOCUMENTS("Documents"),
        DCIM("DCIM"),
        ALL("Telefon");

        fun folder(): File = when (this) {
            DOWNLOAD -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            DOCUMENTS -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            DCIM -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
            ALL -> Environment.getExternalStorageDirectory()
        }
    }

    private companion object {
        const val PASSWORD = "webdav_password"
    }
}

/**
 * Serwer WebDAV w usłudze pierwszoplanowej: działa, dopóki widać powiadomienie,
 * i sam się wyłącza po [IDLE_MS] bez żadnego zapytania.
 */
class WebDavService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: WebDavServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        if (server == null) {
            val settings = WebDavSettings(this)
            val shares = settings.shared.associate { it.label to it.folder() }.filterValues { it.isDirectory }
            val started = runCatching {
                WebDavServer(shares, settings.user, settings.password, settings.port).also { it.start() }
            }
            started.onFailure {
                _state.value = State(running = false, error = it.message ?: it::class.java.simpleName)
                stopSelf()
                return START_NOT_STICKY
            }
            server = started.getOrThrow()
            val addresses = localAddresses().map { "http://$it:${settings.port}/" }
            _state.value = State(running = true, addresses = addresses)
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(addresses), foregroundType())
            scope.launch {
                while (isActive) {
                    delay(60_000)
                    val idle = System.currentTimeMillis() - (server?.idleSince ?: 0L)
                    if (idle > IDLE_MS) {
                        stopSelf()
                        break
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0

    /** Android 15 ogranicza czas usług „dataSync” — wtedy serwer się zatrzymuje. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        scope.cancel()
        _state.value = State(running = false)
        super.onDestroy()
    }

    private fun notification(addresses: List<String>) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_upload_done)
        .setContentTitle(getString(R.string.webdav_running))
        .setContentText(addresses.firstOrNull() ?: "")
        .setStyle(NotificationCompat.BigTextStyle().bigText(addresses.joinToString("\n")))
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        )
        .addAction(
            0, getString(R.string.webdav_stop),
            PendingIntent.getService(this, 1, Intent(this, WebDavService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        )
        .build()

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.webdav_title), NotificationManager.IMPORTANCE_LOW))
        }
    }

    data class State(val running: Boolean = false, val addresses: List<String> = emptyList(), val error: String? = null)

    companion object {
        private const val CHANNEL_ID = "webdav"
        private const val NOTIFICATION_ID = 1201
        private const val ACTION_STOP = "pl.arma.files.WEBDAV_STOP"
        const val IDLE_MS = 15 * 60_000L
        private val CELLULAR = listOf("rmnet", "ccmni", "pdp", "seth", "v4-rmnet", "dummy")

        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state.asStateFlow()

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, WebDavService::class.java)) }
                .onFailure { _state.value = State(error = it.message) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WebDavService::class.java))
        }

        /**
         * Adresy IPv4 telefonu w sieciach lokalnych (Wi-Fi, hotspot, Tailscale).
         * Bez sieci komórkowej (rmnet, ccmni…) — przez nią komputer i tak się
         * nie połączy, a adres tylko myli.
         */
        fun localAddresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && CELLULAR.none { prefix -> it.name.startsWith(prefix) } }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .map { it.hostAddress.orEmpty() }
                .filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }
}
