package com.photobridge.app.diagnostics

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.photobridge.app.BuildConfig
import java.net.URI
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

object CloudLogUpload {
    private val endpoint: String? by lazy {
        val raw = BuildConfig.DIAGNOSTIC_UPLOAD_URL.trim().trimEnd('/')
        val uri = runCatching { URI(raw) }.getOrNull()
        raw.takeIf {
            uri != null && uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null
        }
    }

    fun isAvailable(): Boolean = endpoint != null
    private const val IMMEDIATE = 7901
    private const val PERIODIC = 7902
    private const val MAX_BYTES = 2 * 1024 * 1024L
    private val uploadLock = Any()

    internal val endpointId: String? by lazy {
        endpoint?.let { url ->
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("cloud-log-registration-$endpointId", Context.MODE_PRIVATE)

    private fun receipts(context: Context) =
        context.getSharedPreferences("cloud-log-receipts-$endpointId", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("pb-log-install", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("pb-log-install",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun credential(context: Context): String? = runCatching {
        val p = prefs(context)
        val encrypted = p.getString("credential", null) ?: return null
        val iv = p.getString("iv", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    fun configured(context: Context): Boolean = credential(context) != null
    fun deviceId(context: Context): String? = if (configured(context)) prefs(context).getString("deviceId", null) else null

    private fun register(context: Context): String {
        val proof = requestJson("/v1/logs/challenge", JSONObject())
        val challenge = proof.getString("challenge")
        val bits = proof.getInt("difficulty")
        require(challenge.matches(Regex("[A-Za-z0-9_-]{20,128}")) && bits in 16..20)
        val sha = MessageDigest.getInstance("SHA-256")
        val prefix = "$challenge:".toByteArray(Charsets.US_ASCII)
        var nonce = 0
        while (nonce < 8_000_000) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            sha.update(prefix)
            val digest = sha.digest(nonce.toString().toByteArray(Charsets.US_ASCII))
            val first = ((digest[0].toInt() and 255) shl 24) or ((digest[1].toInt() and 255) shl 16) or
                ((digest[2].toInt() and 255) shl 8) or (digest[3].toInt() and 255)
            if (first ushr (32 - bits) == 0) break
            nonce++
        }
        check(nonce < 8_000_000) { "registration challenge expired" }
        val response = requestJson("/v1/logs/enroll",
            JSONObject().put("challenge", challenge).put("nonce", nonce))
        val token = response.getString("credential")
        val deviceId = response.getString("deviceId")
        require(token.matches(Regex("[A-Za-z0-9_-]{20,128}")) && deviceId.matches(Regex("[0-9a-f]{24}")))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        check(prefs(context).edit().putString("deviceId", deviceId)
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("credential", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
        return token
    }

    internal fun uploadedNames(context: Context): Set<String> =
        receipts(context).all.keys

    fun queuedCount(context: Context): Int {
        val receipts = receipts(context)
        return approvedFiles().count { !receipts.contains(it.name) }
    }

    fun schedule(context: Context) {
        runCatching {
            if (!isAvailable() || queuedCount(context) == 0) return
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val component = ComponentName(context, CloudLogUploadJob::class.java)
            fun builder(id: Int) = JobInfo.Builder(id, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            if (scheduler.getPendingJob(PERIODIC) == null) {
                check(scheduler.schedule(builder(PERIODIC).setPeriodic(6 * 60 * 60 * 1000L)
                    .setPersisted(true).build()) == JobScheduler.RESULT_SUCCESS)
            }
            if (scheduler.getPendingJob(IMMEDIATE) == null) {
                check(scheduler.schedule(builder(IMMEDIATE).build()) == JobScheduler.RESULT_SUCCESS)
            }
        }.onFailure { Diagnostics.event("cloud", "schedule failed: ${it.javaClass.simpleName}") }
    }

    private fun connection(path: String): HttpsURLConnection {
        val url = requireNotNull(endpoint) { "未配置诊断上传服务" }
        return (java.net.URL(url + path).openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "POST"
            doOutput = true
        }
    }

    private fun readResponse(connection: HttpsURLConnection): JSONObject {
        check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
        val response = connection.inputStream.use { input ->
            val buffer = ByteArray(4097)
            var count = 0
            while (count < buffer.size) {
                val n = input.read(buffer, count, buffer.size - count)
                if (n < 0) break
                count += n
            }
            check(count <= 4096) { "response too large" }
            String(buffer, 0, count, Charsets.UTF_8)
        }
        return JSONObject(response)
    }

    private fun requestJson(path: String, body: JSONObject, bearer: String? = null): JSONObject {
        val c = connection(path)
        try {
            val bytes = body.toString().toByteArray()
            c.setRequestProperty("Content-Type", "application/json")
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            return readResponse(c)
        } finally { c.disconnect() }
    }

    internal fun isApprovedArchive(file: File): Boolean =
        endpointId?.let { file.extension == "zip" && file.name.startsWith("cloud-approved-$it-") } == true

    private fun approvedFiles() = Diagnostics.directory.listFiles()?.filter(::isApprovedArchive)
        ?.sortedBy { it.lastModified() }.orEmpty()

    fun uploadPending(context: Context, only: File? = null): Boolean = synchronized(uploadLock) {
        if (!isAvailable()) return false
        val receipts = receipts(context)
        val files = approvedFiles()
        if (only != null && only !in files) return false
        if (files.none { (only == null || it == only) && !receipts.contains(it.name) }) return true
        val identity = try {
            credential(context) ?: register(context)
        } catch (error: Exception) {
            Diagnostics.event("cloud", "automatic registration failed: ${error.javaClass.simpleName}")
            return false
        }
        var success = true
        for (file in files) {
            if (only != null && only != file) continue
            if (Thread.currentThread().isInterrupted) return false
            if (receipts.contains(file.name)) continue
            if (file.length() !in 1..MAX_BYTES) {
                Diagnostics.event("cloud", "approved bundle exceeds upload limit")
                if (only != null) success = false
                continue
            }
            try {
                val sha = digest(file)
                val grant = requestJson("/v1/logs/grant",
                    JSONObject().put("sha256", sha).put("size", file.length()), identity).getString("grant")
                val c = connection("/v1/logs/$sha")
                try {
                    c.setRequestProperty("Content-Type", "application/zip")
                    c.setRequestProperty("Authorization", "Bearer $grant")
                    c.setFixedLengthStreamingMode(file.length())
                    c.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
                    val response = readResponse(c)
                    check(response.optBoolean("stored") && response.optString("id") == sha) { "receipt mismatch" }
                    check(receipts.edit().putString(file.name, sha).commit()) { "receipt persist failed" }
                    Diagnostics.reportsChanged()
                    Diagnostics.saveReport("cloud-upload-status.json", JSONObject()
                        .put("file", file.name).put("sha256", sha).put("uploadedAt", System.currentTimeMillis())
                        .put("server", endpoint).put("status", "uploaded").toString(2))
                } finally { c.disconnect() }
            } catch (error: Exception) {
                success = false
                Diagnostics.event("cloud", "approved upload failed: ${error.javaClass.simpleName}")
                break
            }
        }
        val existing = files.map { it.name }.toSet()
        receipts.edit().apply { receipts.all.keys.filter { it !in existing }.forEach { remove(it) } }.apply()
        success
    }

    private fun digest(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

class CloudLogUploadJob : JobService() {
    private val workers = java.util.concurrent.ConcurrentHashMap<Int, Thread>()
    override fun onStartJob(params: JobParameters): Boolean {
        val thread = Thread({
            var retry = true
            try { retry = !CloudLogUpload.uploadPending(applicationContext) }
            catch (error: Exception) { Diagnostics.event("cloud", "job failed: ${error.javaClass.simpleName}") }
            finally {
                if (workers.remove(params.jobId, Thread.currentThread())) jobFinished(params, retry)
            }
        }, "cloud-log-upload-${params.jobId}")
        workers[params.jobId] = thread
        thread.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        workers.remove(params.jobId)?.interrupt()
        return true
    }

    override fun onNetworkChanged(params: JobParameters) {
    }
}
