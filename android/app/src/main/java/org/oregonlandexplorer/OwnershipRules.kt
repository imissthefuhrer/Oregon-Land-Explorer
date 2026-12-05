package org.oregonlandexplorer

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import org.oregonlandexplorer.ownership.Resolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.Signature

class OwnershipRules : Application() {
    override fun onCreate() {
        super.onCreate()
        val bundled = assets.open("ownership-rules.tsv").bufferedReader().use(::Resolver)
        active = runCatching { rulesFile(this).openRead().use { decode(this, readBounded(it)) } }
            .getOrNull()?.takeIf { it.revision > BUNDLED_REVISION } ?: Rules(BUNDLED_REVISION, bundled)
    }

    private data class Rules(val revision: Long, val resolver: Resolver)

    companion object {
        private const val BUNDLED_REVISION = 16L
        private const val MAX_BYTES = 256 * 1024
        private val fileName = "ownership-rules.olerules"
        @Volatile private lateinit var active: Rules
        internal val resolver: Resolver get() = active.resolver
        internal val revision: Long get() = active.revision

        private fun rulesFile(context: Context) = AtomicFile(File(context.filesDir, fileName))

        @Synchronized internal fun install(context: Context, input: InputStream) {
            val bytes = readBounded(input)
            val rules = decode(context, bytes)
            require(rules.revision > active.revision) { "An equal or newer ownership configuration is installed" }
            val file = rulesFile(context)
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
                active = rules
            } catch (error: Exception) {
                file.failWrite(stream)
                throw error
            }
        }

        private fun readBounded(input: InputStream): ByteArray {
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                require(output.size() + count <= MAX_BYTES) { "Ownership configuration exceeds the size limit" }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }

        private fun decode(context: Context, bytes: ByteArray): Rules {
            val envelope = JSONObject(bytes.toString(Charsets.UTF_8))
            require(envelope.getInt("version") == 1) { "Unsupported ownership configuration" }
            val revision = envelope.getLong("revision")
            require(revision > 0) { "Invalid ownership configuration revision" }
            val data = Base64.decode(envelope.getString("rules"), Base64.DEFAULT)
            val signature = Base64.decode(envelope.getString("signature"), Base64.DEFAULT)
            val messagePrefix = "OLE-RULES-V1\n$revision\n".toByteArray(Charsets.UTF_8)
            require(signingKeys(context).any { key ->
                val algorithm = if (key.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"
                Signature.getInstance(algorithm).run {
                    initVerify(key)
                    update(messagePrefix)
                    update(data)
                    verify(signature)
                }
            }) { "Ownership configuration signature does not match the app" }
            return Rules(revision, data.toString(Charsets.UTF_8).reader().use(::Resolver))
        }

        @Suppress("DEPRECATION")
        private fun signingKeys(context: Context): List<java.security.PublicKey> {
            val manager = context.packageManager
            val packageName = context.packageName
            val signers = if (Build.VERSION.SDK_INT >= 28)
                manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo?.apkContentsSigners.orEmpty()
            else manager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures.orEmpty()
            val factory = java.security.cert.CertificateFactory.getInstance("X.509")
            return signers.map { factory.generateCertificate(it.toByteArray().inputStream()).publicKey }
        }
    }
}
