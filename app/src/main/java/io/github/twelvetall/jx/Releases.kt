package io.github.twelvetall.jx

import android.app.Application
import androidx.compose.runtime.*
import androidx.core.content.edit
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*

private const val limit = 1024 * 1024
private val tagPattern = Regex("""v[0-9]+\.[0-9]+\.[0-9]+""")

fun compareTags(left: String, right: String): Int {
    require(tagPattern.matches(left) && tagPattern.matches(right))
    val a = left.drop(1).split('.')
    val b = right.drop(1).split('.')
    for (i in a.indices) {
        val x = a[i].trimStart('0')
        val y = b[i].trimStart('0')
        if (x.length != y.length) return x.length.compareTo(y.length)
        if (x != y) return x.compareTo(y)
    }
    return 0
}

fun newestTag(bytes: ByteArray): String? {
    require(bytes.size <= limit)
    val input = JsonReader(bytes.decodeToString(throwOnInvalidSequence = true).reader())
    input.strictness = Strictness.STRICT
    input.beginArray()
    var best: String? = null
    while (input.hasNext()) {
        input.beginObject()
        var draft = true
        var tag = ""
        while (input.hasNext()) {
            when (input.nextName()) {
                "draft" -> draft = input.nextBoolean()
                "tag_name" -> if (input.peek() == JsonToken.STRING) tag = input.nextString() else input.skipValue()
                else -> input.skipValue()
            }
        }
        input.endObject()
        if (!draft && tagPattern.matches(tag) && (best == null || compareTags(tag, best) > 0)) best = tag
    }
    input.endArray()
    require(input.peek() == JsonToken.END_DOCUMENT)
    return best
}

fun releasePage(tag: String): String {
    require(tagPattern.matches(tag))
    return "https://github.com/12Tall/JX-Android/releases/tag/$tag"
}

object Releases {
    @Volatile var fetch: () -> ByteArray = {
        val url = URL("https://api.github.com/repos/12Tall/JX-Android/releases?per_page=20")
        val connection = url.openConnection() as HttpsURLConnection
        try {
            with(connection) {
                connectTimeout = 5000
                readTimeout = 5000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "JX-Android")
                check(java.net.CookieHandler.getDefault() == null)
                val status = responseCode
                if (status != 200) throw HttpError(status)
                require(contentLengthLong <= limit)
                inputStream.use { input ->
                    val data = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(data.size() + count <= limit)
                        data.write(buffer, 0, count)
                    }
                    data.toByteArray()
                }
            }
        } finally { connection.disconnect() }
    }
}

private class HttpError(val status: Int) : Exception()

class Updates(private val app: Application, private val scope: CoroutineScope) {
    private val prefs = app.getSharedPreferences("updates", 0)
    var automatic by mutableStateOf(prefs.getBoolean("automatic", true))
        private set
    var available by mutableStateOf<String?>(null)
        private set
    init {
        val found = prefs.getString("found", null)
        if (automatic && found != null && newer(found) && found != prefs.getString("ignored", null)) available = found
    }

    private fun newer(tag: String) = compareTags(tag, "v${BuildConfig.VERSION_NAME}") > 0

    var message by mutableStateOf<String?>(null)
        private set
    var checking by mutableStateOf(false)
        private set

    fun enable(value: Boolean) {
        automatic = value
        prefs.edit { putBoolean("automatic", value) }
    }

    fun ignore() {
        prefs.edit { putString("ignored", available) }
        available = null
    }

    fun check(manual: Boolean = false) {
        val now = System.currentTimeMillis()
        if (checking || !manual && (!automatic || now - prefs.getLong("last", 0) < 86400000)) return
        checking = true
        message = null
        scope.launch {
            try {
                val tag = withContext(Dispatchers.IO) { newestTag(Releases.fetch()) }
                prefs.edit { putLong("last", now).putString("found", tag) }
                if (!manual && !automatic) return@launch
                if (tag != null && newer(tag)) {
                    if (manual || tag != prefs.getString("ignored", null)) available = tag
                } else if (manual) {
                    available = null
                    message = app.getString(R.string.current_version)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) message = when (e) {
                    is HttpError -> app.getString(R.string.update_http, e.status)
                    is java.net.SocketTimeoutException -> app.getString(R.string.update_timeout)
                    is java.net.UnknownHostException, is java.net.SocketException, is javax.net.ssl.SSLException ->
                        app.getString(R.string.update_network)
                    else -> app.getString(R.string.update_invalid)
                }
            } finally { checking = false }
        }
    }
}
