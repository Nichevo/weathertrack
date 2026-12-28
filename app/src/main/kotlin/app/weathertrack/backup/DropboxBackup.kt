package app.weathertrack.backup

import android.content.Context
import android.util.Base64
import app.weathertrack.core.util.DropboxAnswers
import app.weathertrack.export.DataExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDate
import java.util.concurrent.TimeUnit

data class BackupStatus(
    val connected: Boolean,
    val appKey: String,
    val lastAtMs: Long,
    val lastResult: String?,
    /** Dropbox ended the sign-in (unlinked there, or the app was deleted), so it needs connecting again. */
    val signInEnded: Boolean = false,
    /** Connect was tapped and Dropbox's code hasn't been pasted yet. */
    val waitingForCode: Boolean = false,
)

/** An error answer from Dropbox. [body] is its explanation. */
class DropboxError(val code: Int, val body: String) : Exception("Dropbox $code: ${body.take(200)}")

/** Dropbox no longer accepts this phone's sign-in. */
class DropboxSignedOut : Exception("Dropbox has ended this phone's sign-in. Connect Dropbox again in Settings.")

/**
 * Backs the whole database up to the user's own Dropbox app (App folder access, PKCE, no secret).
 * The app key is typed into Settings and kept with the tokens in private app storage, never in the code.
 */
class DropboxBackup(
    private val context: Context,
    private val exporter: DataExporter,
    /** Called once when Dropbox ends the sign-in. */
    private val onSignInEnded: () -> Unit = {},
    /** Called after each new sign-in, which may be to another account or app folder. */
    private val onConnected: () -> Unit = {},
) {
    private val prefs = context.getSharedPreferences("dropbox", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    /** One backup or restore test at a time: the weekly run and a tap in Settings can overlap. */
    private val running = Mutex()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build()

    fun status() = BackupStatus(
        connected = prefs.getString(REFRESH, null) != null,
        appKey = prefs.getString(KEY, "") ?: "",
        lastAtMs = prefs.getLong(LAST_AT, 0L),
        lastResult = prefs.getString(LAST_RESULT, null),
        signInEnded = prefs.getBoolean(ENDED, false),
        waitingForCode = prefs.getString(VERIFIER, null) != null,
    )

    /** Step 1: the Dropbox page to open. Dropbox then shows a code to paste back into the app. */
    fun authUrl(appKey: String): String {
        val bytes = ByteArray(48).also { SecureRandom().nextBytes(it) }
        val verifier = b64(bytes)
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        prefs.edit().putString(KEY, appKey.trim()).putString(VERIFIER, verifier).apply()
        return "https://www.dropbox.com/oauth2/authorize?client_id=${java.net.URLEncoder.encode(appKey.trim(), "UTF-8")}&response_type=code" +
            "&code_challenge=$challenge&code_challenge_method=S256&token_access_type=offline"
    }

    /** Step 2: swap the pasted code for a long-lived refresh token. */
    suspend fun finish(code: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val key = prefs.getString(KEY, null) ?: error("Enter the app key first")
            val verifier = prefs.getString(VERIFIER, null) ?: error("Tap Connect first")
            val body = FormBody.Builder()
                .add("code", code.trim()).add("grant_type", "authorization_code")
                .add("code_verifier", verifier).add("client_id", key).build()
            val o = post(TOKEN_URL, body, null)
            val refresh = o.str("refresh_token") ?: error("Dropbox gave no refresh token")
            prefs.edit().putString(REFRESH, refresh).remove(VERIFIER).remove(ENDED).remove(LAST_RESULT).apply()
            onConnected()
        }
    }

    fun disconnect() {
        prefs.edit().remove(REFRESH).remove(VERIFIER).remove(ENDED).apply()
    }

    /** A short-lived access token (about 4 hours). Shared with [app.weathertrack.websync.WebSync]. */
    internal fun accessToken(): String {
        val key = prefs.getString(KEY, null) ?: error("No app key")
        val refresh = prefs.getString(REFRESH, null)
            ?: if (prefs.getBoolean(ENDED, false)) throw DropboxSignedOut() else error("Not connected to Dropbox")
        val body = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).add("client_id", key).build()
        val answer = try {
            post(TOKEN_URL, body, null)
        } catch (e: DropboxError) {
            // Only this answer means the sign-in is over. Anything else (no network, a busy server) is
            // tried again later with the same sign-in, which doesn't expire by itself.
            if (!DropboxAnswers.signInEnded(e.code, e.body)) throw e
            endSignIn(refresh)
            throw DropboxSignedOut()
        }
        return answer.str("access_token") ?: error("Dropbox gave no access token")
    }

    /** Forgets the dead sign-in (unless a newer one has replaced it) and says so once. */
    @Synchronized
    private fun endSignIn(dead: String) {
        if (prefs.getString(REFRESH, null) != dead) return
        prefs.edit().remove(REFRESH).putBoolean(ENDED, true).apply()
        onSignInEnded()
    }

    /** Runs [block] once any other backup or test is done, and finishes it even if Settings is closed meanwhile. */
    private suspend fun <T> alone(block: suspend () -> T): T = running.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            clearLeftovers()
            block()
        }
    }

    /** Removes temporary copies left behind when Android closed the app partway through. */
    private fun clearLeftovers() {
        val dayAgo = System.currentTimeMillis() - 24 * 3600_000L
        context.cacheDir.listFiles { f -> f.isFile && f.lastModified() < dayAgo && LEFTOVERS.any { f.name.startsWith(it) } }
            ?.forEach { it.delete() }
    }

    /** Uploads a gzipped copy of the database and keeps the newest [KEEP] backups. */
    suspend fun backupNow(): Result<String> = alone {
        val result = runCatching {
            val token = accessToken()
            val file = File(context.cacheDir, "backup.db.gz")
            try {
                val size = exporter.snapshotGzip(file)
                // Never upload a copy that wouldn't restore.
                val check = BackupCheck.verify(context, file)
                if (!check.ok) error("The copy failed its check: ${check.message}")
                val name = "weathertrack-${LocalDate.now()}.db.gz"
                upload(token, file, "/$name")
                prune(token)
                "Backed up $name (${size / 1024} KB, checked)"
            } finally {
                file.delete()
            }
        }
        val edit = prefs.edit().putString(LAST_RESULT, result.getOrElse { "Failed: ${it.message}" })
        if (result.isSuccess) edit.putLong(LAST_AT, System.currentTimeMillis())
        edit.apply()
        result
    }

    /**
     * Restore test: downloads the newest backup, opens it as a database and checks it is intact and
     * holds what this phone holds (no fewer rows than a week-old copy could). Nothing on the phone changes.
     */
    suspend fun testLatest(): Result<String> = alone {
        runCatching {
            val token = accessToken()
            val list = rpc("$API/files/list_folder", token, """{"path":""}""")
            val name = (list["entries"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.str("name") }
                .filter { it.startsWith("weathertrack-") && it.endsWith(".db.gz") }
                .maxOrNull() ?: error("No backups in Dropbox yet")
            val file = File(context.cacheDir, "restore-test.db.gz")
            try {
                download(token, "/$name", file)
                val check = BackupCheck.verify(context, file)
                if (!check.ok) error("$name doesn't restore: ${check.message}")
                "$name restores fine: ${check.message}"
            } finally {
                file.delete()
            }
        }.also { r -> prefs.edit().putString(LAST_TEST, r.getOrElse { "Failed: ${it.message}" }).apply() }
    }

    fun lastTest(): String? = prefs.getString(LAST_TEST, null)

    /** The backups that can be restored, newest first: the weekly ones, and the daily copy Sync to web sends if there is one. */
    suspend fun listBackups(): Result<List<BackupFile>> = withContext(Dispatchers.IO) {
        runCatching {
            val token = accessToken()
            fun file(o: JsonObject, path: String, daily: Boolean): BackupFile? {
                val name = o.str("name") ?: return null
                val at = o.str("server_modified")?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
                return BackupFile(name, path, o.str("size")?.toLongOrNull() ?: 0L, at, daily)
            }
            val weekly = (rpc("$API/files/list_folder", token, """{"path":""}""")["entries"] as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
                .filter { o -> o.str("name").orEmpty().let { it.startsWith("weathertrack-") && it.endsWith(".db.gz") } }
                .mapNotNull { file(it, "/${it.str("name")}", daily = false) }
            // WebSync's copy. It isn't there unless Sync to web has run.
            val daily = try {
                file(rpc("$API/files/get_metadata", token, buildJsonObject { put("path", WEB_COPY) }.toString()), WEB_COPY, daily = true)
            } catch (e: DropboxError) {
                if (DropboxAnswers.notFound(e.code, e.body)) null else throw e
            }
            (weekly + listOfNotNull(daily)).sortedByDescending { it.modifiedMs }
        }
    }

    /**
     * Downloads [backup], checks it and leaves it ready to replace this phone's database when the app next
     * starts (see [Restore]). Nothing on the phone has changed when this returns.
     */
    suspend fun stageRestore(backup: BackupFile): Result<String> = alone {
        runCatching {
            val token = accessToken()
            val file = File.createTempFile("restore-test", ".db.gz", context.cacheDir)
            try {
                download(token, backup.path, file)
                Restore.stage(context, file, backup.name)
            } finally {
                file.delete()
            }
        }
    }

    internal fun download(token: String, path: String, to: File) {
        val arg = buildJsonObject { put("path", path) }.toString()
        val req = Request.Builder().url("$CONTENT/files/download").header("Authorization", "Bearer $token")
            .header("Dropbox-API-Arg", arg).post(ByteArray(0).toRequestBody(null)).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw DropboxError(r.code, r.body?.string().orEmpty())
            val body = r.body ?: error("Empty download")
            to.outputStream().use { out -> body.byteStream().use { it.copyTo(out) } }
        }
    }

    internal fun upload(token: String, file: File, path: String) {
        val octet = "application/octet-stream".toMediaType()
        val arg = buildJsonObject { put("path", path); put("mode", "overwrite"); put("mute", true) }.toString()
        if (file.length() <= SINGLE_MAX) {
            content("$CONTENT/files/upload", token, arg, file.readBytes().toRequestBody(octet))
            return
        }
        // Larger files go up in 8 MB pieces through an upload session.
        file.inputStream().use { input ->
            val buf = ByteArray(CHUNK)
            var offset = 0L
            var n = input.read(buf)
            val start = content("$CONTENT/files/upload_session/start", token, "{}", buf.copyOf(n).toRequestBody(octet))
            val session = start.str("session_id") ?: error("No upload session")
            offset += n
            while (true) {
                n = input.read(buf)
                if (n <= 0) break
                val cursor = """{"cursor":{"session_id":"$session","offset":$offset}}"""
                content("$CONTENT/files/upload_session/append_v2", token, cursor, buf.copyOf(n).toRequestBody(octet))
                offset += n
            }
            val finish = """{"cursor":{"session_id":"$session","offset":$offset},"commit":$arg}"""
            content("$CONTENT/files/upload_session/finish", token, finish, ByteArray(0).toRequestBody(octet))
        }
    }

    private fun prune(token: String) {
        val list = rpc("$API/files/list_folder", token, """{"path":""}""")
        val names = (list["entries"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.str("name") }
            .filter { it.startsWith("weathertrack-") && it.endsWith(".db.gz") }
            .sortedDescending()
        names.drop(KEEP).forEach { rpc("$API/files/delete_v2", token, buildJsonObject { put("path", "/$it") }.toString()) }
    }

    private fun rpc(url: String, token: String, body: String): JsonObject =
        post(url, body.toRequestBody("application/json".toMediaType()), token)

    private fun content(url: String, token: String, arg: String, body: RequestBody): JsonObject {
        val req = Request.Builder().url(url).header("Authorization", "Bearer $token")
            .header("Dropbox-API-Arg", arg).post(body).build()
        // Many uploads in a row (web sync) can hit Dropbox's write limit; it says how long to wait.
        repeat(4) {
            client.newCall(req).execute().use { r ->
                if (r.code != 429) return parse(r)
                val wait = r.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 60) ?: 5L
                Thread.sleep(wait * 1000)
            }
        }
        return call(req)
    }

    private fun post(url: String, body: RequestBody, token: String?): JsonObject {
        val req = Request.Builder().url(url).post(body).apply { token?.let { header("Authorization", "Bearer $it") } }.build()
        return call(req)
    }

    private fun call(req: Request): JsonObject = client.newCall(req).execute().use { parse(it) }

    private fun parse(r: okhttp3.Response): JsonObject {
        val text = r.body?.string().orEmpty()
        if (!r.isSuccessful) throw DropboxError(r.code, text)
        return if (text.isBlank() || text == "null") JsonObject(emptyMap()) else json.parseToJsonElement(text).jsonObject
    }

    /** Uploads [bytes] to [path] in the app folder, replacing any file there. */
    internal fun uploadBytes(token: String, bytes: ByteArray, path: String) {
        val arg = buildJsonObject { put("path", path); put("mode", "overwrite"); put("mute", true) }.toString()
        content("$CONTENT/files/upload", token, arg, bytes.toRequestBody("application/octet-stream".toMediaType()))
    }

    /** Downloads the file at [path], or returns false if Dropbox has no such file. Any other problem is thrown. */
    internal fun downloadIfThere(token: String, path: String, to: File): Boolean = try {
        download(token, path, to)
        true
    } catch (e: DropboxError) {
        if (DropboxAnswers.notFound(e.code, e.body)) false else throw e
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    companion object {
        private const val KEY = "app_key"
        private const val VERIFIER = "verifier"
        private const val REFRESH = "refresh_token"
        private const val ENDED = "sign_in_ended"
        private const val LAST_AT = "last_at"
        private const val LAST_RESULT = "last_result"
        private const val LAST_TEST = "last_test"
        private const val TOKEN_URL = "https://api.dropboxapi.com/oauth2/token"
        private const val API = "https://api.dropboxapi.com/2"
        private const val CONTENT = "https://content.dropboxapi.com/2"
        private const val SINGLE_MAX = 8L * 1024 * 1024
        private const val CHUNK = 8 * 1024 * 1024
        private val LEFTOVERS = listOf("restore-check", "restore-test", "backup.db", "snapshot")
        const val KEEP = 8
        /** The whole database as Sync to web sends it, about daily (WebSync.ROOT). */
        private const val WEB_COPY = "/web/latest.db.gz"
    }
}

/** Weekly backup while it is on and Dropbox is connected. */
class BackupWorker(context: android.content.Context, params: androidx.work.WorkerParameters) :
    androidx.work.CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as app.weathertrack.WeatherApp).container
        if (!container.settings.current.backupWeekly || !container.backup.status().connected) return Result.success()
        // A few tries, then leave it to next week's run (Settings shows why it failed).
        return if (container.backup.backupNow().isSuccess || runAttemptCount >= 3 || !container.backup.status().connected) Result.success()
        else Result.retry()
    }

    companion object {
        private const val NAME = "dropbox-backup"

        fun schedule(context: android.content.Context, on: Boolean) {
            val wm = androidx.work.WorkManager.getInstance(context)
            if (!on) { wm.cancelUniqueWork(NAME); return }
            val req = androidx.work.PeriodicWorkRequestBuilder<BackupWorker>(7, java.util.concurrent.TimeUnit.DAYS)
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.UNMETERED)
                        .setRequiresBatteryNotLow(true).build(),
                ).build()
            wm.enqueueUniquePeriodicWork(NAME, androidx.work.ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
