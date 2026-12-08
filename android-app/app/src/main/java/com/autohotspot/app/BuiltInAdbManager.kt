package com.autohotspot.app

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.conscrypt.Conscrypt
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Built-In Wireless Debugging (ADB-over-TLS + SPAKE2+) Client & Local UID 2000 Daemon Manager.
 *
 * Replaces the need for an external Shizuku app on Xiaomi 13 Ultra (HyperOS 1.0/2.0, Android 14–15):
 *  1. Generates a persistent 2048-bit RSA identity & X.509 certificate stored encrypted at rest
 *     in `noBackupFilesDir` using a hardware-backed `AndroidKeyStore` AES-256-GCM master key.
 *  2. Pairs with the local `adbd` Wireless Debugging daemon on `127.0.0.1` using the user's
 *     6-digit pairing code (via [WirelessPairingService] notification quick-reply).
 *  3. Connects to `127.0.0.1` as UID 2000 (`shell`) and launches [PrivilegedHotspotDaemon] via
 *     `app_process`, passing a per-boot 256-bit random session token over private `stdin`.
 *  4. Communicates with [PrivilegedHotspotDaemon] over an abstract Linux Unix domain socket
 *     (`LocalSocket`), remaining 100% functional on 4G/5G after Wi-Fi & Wireless Debugging turn OFF.
 */
object BuiltInAdbManager {

    private const val TAG = "BuiltInAdbManager"
    private const val LOOPBACK_HOST = "127.0.0.1"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val WRAPPER_KEY_ALIAS = "autohotspot_adb_identity_aes_gcm"
    private const val PRIVATE_KEY_ENC_FILE = "adb_rsa_pkcs8.enc"
    private const val CERT_FILE = "adb_cert.der"

    @Volatile
    private var conscryptInstalled = false

    @Volatile
    private var cachedManager: InternalAdbConnectionManager? = null

    data class DaemonCommandResult(
        val success: Boolean,
        val response: String
    )

    private class InternalAdbConnectionManager(
        private val adbPrivateKey: PrivateKey,
        private val adbCertificate: Certificate
    ) : AbsAdbConnectionManager() {
        init {
            setApi(Build.VERSION.SDK_INT)
        }

        override fun getPrivateKey(): PrivateKey = adbPrivateKey

        override fun getCertificate(): Certificate = adbCertificate

        override fun getDeviceName(): String = "AutoHotspot-Local"
    }

    private fun ensureConscryptInitialized() {
        if (conscryptInstalled) return
        synchronized(this) {
            if (conscryptInstalled) return
            runCatching {
                if (Security.getProvider("Conscrypt") == null) {
                    Security.insertProviderAt(Conscrypt.newProvider(), 1)
                }
            }.onFailure { e ->
                Log.w(TAG, "Conscrypt provider setup warning: ${e.javaClass.simpleName}")
            }
            conscryptInstalled = true
        }
    }

    private fun getOrCreateWrapperSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(WRAPPER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            WRAPPER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encryptAndWritePrivateKey(context: Context, pkcs8Bytes: ByteArray) {
        val secretKey = getOrCreateWrapperSecretKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(pkcs8Bytes)

        val outFile = File(context.noBackupFilesDir, PRIVATE_KEY_ENC_FILE)
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        outFile.writeBytes(combined)
    }

    private fun readAndDecryptPrivateKey(context: Context): PrivateKey? {
        val inFile = File(context.noBackupFilesDir, PRIVATE_KEY_ENC_FILE)
        if (!inFile.exists()) return null
        return runCatching {
            val combined = inFile.readBytes()
            val ivLen = combined[0].toInt() and 0xFF
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)

            val secretKey = getOrCreateWrapperSecretKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            val pkcs8Bytes = cipher.doFinal(ciphertext)
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8Bytes))
        }.getOrNull()
    }

    @Synchronized
    private fun getOrCreateConnectionManager(context: Context): InternalAdbConnectionManager {
        cachedManager?.let { return it }
        ensureConscryptInitialized()

        val appCtx = context.applicationContext
        val certFile = File(appCtx.noBackupFilesDir, CERT_FILE)
        val existingKey = readAndDecryptPrivateKey(appCtx)
        val existingCert = if (certFile.exists()) {
            runCatching {
                CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(certFile.readBytes()))
            }.getOrNull()
        } else {
            null
        }

        if (existingKey != null && existingCert != null) {
            return InternalAdbConnectionManager(existingKey, existingCert).also {
                cachedManager = it
            }
        }

        // First run: generate 2048-bit RSA keypair + self-signed X.509 cert for ADB-over-TLS
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val keyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 10L * 365L * 86_400_000L)
        val subject = X500Name("CN=AutoHotspot Local ADB")
        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger.valueOf(now),
            notBefore,
            notAfter,
            subject,
            keyPair.public
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
        val x509Cert = JcaX509CertificateConverter().getCertificate(certBuilder.build(signer))

        encryptAndWritePrivateKey(appCtx, keyPair.private.encoded)
        certFile.writeBytes(x509Cert.encoded)

        return InternalAdbConnectionManager(keyPair.private, x509Cert).also {
            cachedManager = it
        }
    }

    fun getCurrentBootCount(context: Context): Int {
        return runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        }.getOrDefault(0)
    }

    private fun generateRandomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        val sb = StringBuilder(byteCount * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    /**
     * Pairs AutoHotspot with the on-device Android Wireless Debugging daemon strictly over loopback.
     */
    suspend fun pairWithLocalAdb(
        context: Context,
        pairingPort: Int,
        pairingCode: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            check(SecurityValidator.isLoopbackHost(LOOPBACK_HOST)) { "Loopback host violation" }
            check(SecurityValidator.isValidLocalPort(pairingPort)) { "Invalid pairing port: $pairingPort" }
            check(SecurityValidator.isValidPairingCode(pairingCode)) { "Pairing code must be 6 digits" }

            val manager = getOrCreateConnectionManager(context)
            val paired = manager.pair(LOOPBACK_HOST, pairingPort, pairingCode.trim())
            check(paired) { "Wireless Debugging rejected pairing code (code may have expired)" }

            PreferencesRepository(context.applicationContext).setBuiltInAdbPaired(true)
            Unit
        }
    }

    /**
     * Connects to the local Wireless Debugging daemon on `127.0.0.1` and launches the resident
     * UID 2000 [PrivilegedHotspotDaemon] (`app_process`) that survives turning Wireless Debugging OFF.
     */
    suspend fun connectAndLaunchDaemon(
        context: Context,
        connectPort: Int? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            // If daemon is already alive from earlier in this boot, reuse it immediately
            if (isDaemonAliveBlocking(appCtx)) {
                return@runCatching "Built-in UID 2000 Hotspot Engine is already active."
            }

            check(SecurityValidator.isLoopbackHost(LOOPBACK_HOST)) { "Loopback host violation" }
            val manager = getOrCreateConnectionManager(appCtx)

            val connected = if (connectPort != null && SecurityValidator.isValidLocalPort(connectPort)) {
                manager.connect(LOOPBACK_HOST, connectPort)
            } else {
                manager.autoConnect(appCtx, 5_000L)
            }
            check(connected) {
                "Could not connect to local Wireless Debugging. Make sure Wireless Debugging is turned ON."
            }

            // Build validated APK classpath for app_process
            val apkPaths = buildList {
                add(appCtx.applicationInfo.sourceDir)
                appCtx.applicationInfo.splitSourceDirs?.forEach { add(it) }
            }.joinToString(":")
            check(SecurityValidator.isSafeApkClasspath(apkPaths)) {
                "Unexpected APK classpath characters rejected by security guard"
            }

            val myAppUid = Process.myUid()
            val socketName = "autohotspot_ipc_${generateRandomHex(12)}"
            val sessionToken = generateRandomHex(32)

            // Also grant WRITE_SETTINGS to AutoHotspot cleanly while we have UID 2000 shell
            val launchScript = buildString {
                append("trap '' HUP\n")
                append("read -r AUTOHOTSPOT_TOKEN\n")
                append("export AUTOHOTSPOT_TOKEN\n")
                append("appops set com.autohotspot.app WRITE_SETTINGS allow >/dev/null 2>&1\n")
                append("CLASSPATH='")
                append(apkPaths)
                append("' nohup /system/bin/app_process /system/bin --nice-name=autohotspot_privileged ")
                append("com.autohotspot.app.PrivilegedHotspotDaemon ")
                append(myAppUid)
                append(' ')
                append(socketName)
                append(" </dev/null >/dev/null 2>&1 &\n")
                append("echo DAEMON_STARTED\n")
                append("exit\n")
            }

            val stream = manager.openStream("shell:")
            try {
                val out = stream.openOutputStream()
                val reader = BufferedReader(InputStreamReader(stream.openInputStream(), StandardCharsets.UTF_8))

                // Send script + secret token over private TLS ADB stream (token never enters argv)
                out.write(launchScript.toByteArray(StandardCharsets.UTF_8))
                out.write("$sessionToken\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()

                // Read until DAEMON_STARTED or brief timeout
                val deadline = System.currentTimeMillis() + 2_000L
                while (System.currentTimeMillis() < deadline) {
                    if (reader.ready()) {
                        val line = reader.readLine() ?: break
                        if (line.contains("DAEMON_STARTED")) break
                    } else {
                        Thread.sleep(50L)
                    }
                }
            } finally {
                runCatching { stream.close() }
                runCatching { manager.disconnect() }
            }

            // Wait up to 2.5s for PrivilegedHotspotDaemon's Unix socket to come online & answer PING
            val pingDeadline = System.currentTimeMillis() + 2_500L
            var aliveResponse: String? = null
            while (System.currentTimeMillis() < pingDeadline) {
                val ping = sendRawSocketCommand(socketName, sessionToken, "PING")
                if (ping.success && ping.response.startsWith("OK:UID=")) {
                    aliveResponse = ping.response
                    break
                }
                Thread.sleep(140L)
            }

            check(aliveResponse != null) {
                "UID 2000 helper did not respond on local IPC socket. Ensure 'USB debugging (Security settings)' is enabled on Xiaomi HyperOS."
            }

            val prefsRepo = PreferencesRepository(appCtx)
            prefsRepo.setBuiltInAdbPaired(true)
            prefsRepo.saveDaemonSession(
                socketName = socketName,
                sessionToken = sessionToken,
                bootCount = getCurrentBootCount(appCtx)
            )

            "Built-in Hotspot Engine started ($aliveResponse) — safe to turn Wireless Debugging OFF now."
        }
    }

    /**
     * Checks whether the built-in UID 2000 [PrivilegedHotspotDaemon] is currently alive and responding.
     */
    suspend fun isDaemonAlive(context: Context): Boolean = withContext(Dispatchers.IO) {
        isDaemonAliveBlocking(context)
    }

    fun isDaemonAliveBlocking(context: Context): Boolean {
        val prefs = kotlinx.coroutines.runBlocking {
            PreferencesRepository(context.applicationContext).getSnapshot()
        }
        if (prefs.daemonSocketName.isBlank() || prefs.daemonSessionToken.isBlank()) {
            return false
        }
        val currentBoot = getCurrentBootCount(context)
        if (prefs.daemonBootCount != -1 && prefs.daemonBootCount != currentBoot) {
            return false
        }
        val ping = sendRawSocketCommand(prefs.daemonSocketName, prefs.daemonSessionToken, "PING")
        return ping.success && ping.response.startsWith("OK:UID=")
    }

    /**
     * Sends an authenticated `START_WIFI_HOTSPOT` or `STOP_WIFI_HOTSPOT` command to the live
     * UID 2000 [PrivilegedHotspotDaemon] over the abstract Linux Unix domain socket.
     */
    fun sendHotspotCommandBlocking(context: Context, enable: Boolean): DaemonCommandResult {
        val prefs = kotlinx.coroutines.runBlocking {
            PreferencesRepository(context.applicationContext).getSnapshot()
        }
        if (prefs.daemonSocketName.isBlank() || prefs.daemonSessionToken.isBlank()) {
            return DaemonCommandResult(false, "Built-in UID 2000 engine not active")
        }
        val currentBoot = getCurrentBootCount(context)
        if (prefs.daemonBootCount != -1 && prefs.daemonBootCount != currentBoot) {
            return DaemonCommandResult(false, "Phone rebooted — reactivate built-in engine via Wireless Debugging")
        }
        val cmd = if (enable) "START_WIFI_HOTSPOT" else "STOP_WIFI_HOTSPOT"
        return sendRawSocketCommand(prefs.daemonSocketName, prefs.daemonSessionToken, cmd)
    }

    private fun sendRawSocketCommand(
        socketName: String,
        sessionToken: String,
        command: String
    ): DaemonCommandResult {
        if (!SecurityValidator.isValidSocketName(socketName)) {
            return DaemonCommandResult(false, "Invalid IPC socket name")
        }
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
            socket.soTimeout = 4_500

            val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, StandardCharsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8))

            writer.write("$sessionToken $command\n")
            writer.flush()

            val response = reader.readLine()?.trim().orEmpty()
            if (response.startsWith("OK:")) {
                DaemonCommandResult(true, response)
            } else {
                DaemonCommandResult(false, response.ifBlank { "Empty daemon response" })
            }
        } catch (e: Throwable) {
            DaemonCommandResult(false, e.javaClass.simpleName)
        } finally {
            runCatching { socket.close() }
        }
    }
}
