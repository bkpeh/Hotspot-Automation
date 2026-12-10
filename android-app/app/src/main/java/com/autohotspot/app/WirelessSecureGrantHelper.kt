package com.autohotspot.app

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.conscrypt.Conscrypt
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One-Time Phone-Only Wireless Debugging Helper (Android 11+ / Xiaomi HyperOS):
 *
 * Connects strictly to localhost (`127.0.0.1`) once via Android's built-in Wireless Debugging
 * pairing code to run:
 *   `pm grant com.autohotspot.app android.permission.WRITE_SECURE_SETTINGS`
 *
 * Once granted, `WRITE_SECURE_SETTINGS` persists permanently across reboots even after turning
 * Wireless Debugging OFF. Zero external apps and zero PC required.
 */
object WirelessSecureGrantHelper {

    private const val LOOPBACK_HOST = "127.0.0.1"
    private const val KEY_FILE_NAME = "autohotspot_local_adb.pk8"
    private const val CERT_FILE_NAME = "autohotspot_local_adb.der"

    data class GrantResult(
        val success: Boolean,
        val message: String,
        val needsXiaomiSecurityToggle: Boolean = false
    )

    fun isWirelessDebuggingSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun openDeveloperOptions(context: Context) {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            context.startActivity(devIntent)
            true
        }.getOrDefault(false)

        if (!opened) {
            val fallback = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    /**
     * Pairs with local Wireless Debugging on `127.0.0.1`, connects automatically via `autoConnect`
     * (or optional manual connect port), executes `pm grant ... WRITE_SECURE_SETTINGS`, and
     * immediately disables Accessibility so banking apps work right away.
     */
    suspend fun grantWriteSecureSettings(
        context: Context,
        pairingPortInput: String,
        pairingCodeInput: String,
        optionalConnectPortInput: String = ""
    ): GrantResult = withContext(Dispatchers.IO) {
        if (JustInTimeAccessibilityManager.hasWriteSecureSettings(context)) {
            JustInTimeAccessibilityManager.disableImmediately(context)
            return@withContext GrantResult(
                success = true,
                message = "Bank-Safe Mode is already active."
            )
        }

        val pairPort = pairingPortInput.trim().toIntOrNull()
        if (pairPort == null || pairPort !in 1..65535) {
            return@withContext GrantResult(
                success = false,
                message = "Enter a valid 5-digit Pairing Port from Wireless debugging."
            )
        }

        val cleanCode = pairingCodeInput.filter { it.isDigit() }
        if (cleanCode.length != 6) {
            return@withContext GrantResult(
                success = false,
                message = "Enter the 6-digit Pairing Code shown on screen."
            )
        }

        val manualConnectPort = optionalConnectPortInput.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (optionalConnectPortInput.trim().isNotEmpty() &&
            (manualConnectPort == null || manualConnectPort !in 1..65535)
        ) {
            return@withContext GrantResult(
                success = false,
                message = "Connect Port must be a valid port number (or leave blank to auto-detect)."
            )
        }

        installConscryptIfNeeded()

        val manager = runCatching { LocalAdbConnectionManager(context.applicationContext) }
            .getOrElse { e ->
                return@withContext GrantResult(
                    success = false,
                    message = "Failed to initialize local pairing keys: ${e.message}"
                )
            }

        try {
            // Step 1: Pair strictly on loopback 127.0.0.1
            val paired = runCatching {
                manager.pair(LOOPBACK_HOST, pairPort, cleanCode)
            }.getOrElse { e ->
                return@withContext GrantResult(
                    success = false,
                    message = "Pairing failed (${e.message ?: "check port & 6-digit code"})."
                )
            }

            if (!paired) {
                return@withContext GrantResult(
                    success = false,
                    message = "Pairing rejected. Open 'Pair device with pairing code' in split-screen and enter the fresh code & port."
                )
            }

            // Step 2: Connect locally (auto-discover Wireless Debugging port, or use manual connect port)
            val connected = runCatching {
                if (manualConnectPort != null) {
                    manager.connect(LOOPBACK_HOST, manualConnectPort)
                } else {
                    manager.autoConnect(context.applicationContext, 6_000L)
                }
            }.getOrDefault(false)

            if (!connected && !manager.isConnected) {
                return@withContext GrantResult(
                    success = false,
                    message = "Paired, but could not auto-connect. Keep Wireless debugging ON and enter the main Port shown under Wireless debugging."
                )
            }

            // Step 3: Grant WRITE_SECURE_SETTINGS permanently
            val pkg = context.packageName
            val cmdOutput = StringBuilder()
            val stream = manager.openStream("shell:pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")
            try {
                BufferedReader(InputStreamReader(stream.openInputStream())).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        cmdOutput.append(line).append('\n')
                        line = reader.readLine()
                    }
                }
            } finally {
                runCatching { stream.close() }
            }

            // Step 4: Verify grant immediately
            if (JustInTimeAccessibilityManager.hasWriteSecureSettings(context)) {
                JustInTimeAccessibilityManager.disableImmediately(context)
                return@withContext GrantResult(
                    success = true,
                    message = "Bank-Safe Mode enabled! Accessibility is now OFF until a hotspot toggle runs. You can turn Wireless debugging OFF."
                )
            }

            val outputStr = cmdOutput.toString().trim()
            val isXiaomiSecError = outputStr.contains("GRANT_RUNTIME_PERMISSIONS", ignoreCase = true) ||
                outputStr.contains("SecurityException", ignoreCase = true) ||
                outputStr.contains("Permission denial", ignoreCase = true)

            if (isXiaomiSecError || SecurityValidator.isXiaomiHyperOsDevice()) {
                return@withContext GrantResult(
                    success = false,
                    message = "Xiaomi blocked the grant: enable 'USB debugging (Security settings)' in Developer Options, then tap Grant again.",
                    needsXiaomiSecurityToggle = true
                )
            }

            GrantResult(
                success = false,
                message = "Grant command did not take effect${if (outputStr.isNotBlank()) ": $outputStr" else "."}"
            )
        } catch (e: Exception) {
            GrantResult(
                success = false,
                message = "Wireless Debugging error: ${e.message ?: e.javaClass.simpleName}"
            )
        } finally {
            runCatching { manager.disconnect() }
            runCatching { manager.close() }
        }
    }

    private fun installConscryptIfNeeded() {
        runCatching {
            if (Security.getProvider("Conscrypt") == null) {
                Security.insertProviderAt(Conscrypt.newProvider(), 1)
            }
        }
    }

    private class LocalAdbConnectionManager(context: Context) : AbsAdbConnectionManager() {
        private val privKey: PrivateKey
        private val cert: Certificate

        init {
            setApi(Build.VERSION.SDK_INT)
            val keyFile = File(context.filesDir, KEY_FILE_NAME)
            val certFile = File(context.filesDir, CERT_FILE_NAME)

            val loaded = runCatching {
                if (keyFile.exists() && certFile.exists()) {
                    val keySpec = PKCS8EncodedKeySpec(keyFile.readBytes())
                    val k = KeyFactory.getInstance("RSA").generatePrivate(keySpec)
                    val c = CertificateFactory.getInstance("X.509")
                        .generateCertificate(ByteArrayInputStream(certFile.readBytes()))
                    k to c
                } else {
                    null
                }
            }.getOrNull()

            if (loaded != null) {
                privKey = loaded.first
                cert = loaded.second
            } else {
                val (newKey, newCert) = generateSelfSignedRsaCredentials()
                privKey = newKey
                cert = newCert
                runCatching {
                    keyFile.writeBytes(newKey.encoded)
                    certFile.writeBytes(newCert.encoded)
                }
            }
        }

        override fun getPrivateKey(): PrivateKey = privKey
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "AutoHotspot"
    }

    /**
     * Pure-Kotlin standard `java.security` RSA-2048 + X.509 v3 DER self-signed certificate generator
     * (zero BouncyCastle or sun.security dependency; verified by `CertificateFactory.getInstance("X.509")`).
     */
    fun generateSelfSignedRsaCredentials(): Pair<PrivateKey, X509Certificate> {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()

        // OIDs: sha256WithRSAEncryption = 1.2.840.113549.1.1.11, commonName = 2.5.4.3
        val sha256RsaAlgId = derSeq(
            derOid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)),
            byteArrayOf(0x05, 0x00) // NULL
        )
        val cnAttr = derSeq(
            derOid(byteArrayOf(0x55, 0x04, 0x03)),
            derUtf8String("AutoHotspot")
        )
        val dn = derSeq(derSet(cnAttr))

        val now = System.currentTimeMillis()
        val notBefore = derUtcTime(Date(now - 86_400_000L))
        val notAfter = derUtcTime(Date(now + 10L * 365L * 86_400_000L))
        val validity = derSeq(notBefore, notAfter)

        val versionV3 = derExplicitTag(0, derInteger(BigInteger.valueOf(2)))
        val serial = derInteger(BigInteger.valueOf(now and 0x7FFFFFFFFFFFFFFFL))
        val subjectPubKeyInfo = kp.public.encoded

        val tbsCertificate = derSeq(
            versionV3,
            serial,
            sha256RsaAlgId,
            dn,
            validity,
            dn,
            subjectPubKeyInfo
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(kp.private)
        signer.update(tbsCertificate)
        val sigBytes = signer.sign()

        val fullCertDer = derSeq(
            tbsCertificate,
            sha256RsaAlgId,
            derBitString(sigBytes)
        )

        val x509 = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate

        return kp.private to x509
    }

    private fun derLength(len: Int): ByteArray {
        return when {
            len < 128 -> byteArrayOf(len.toByte())
            len < 256 -> byteArrayOf(0x81.toByte(), len.toByte())
            len < 65536 -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte())
            else -> byteArrayOf(
                0x83.toByte(),
                (len shr 16).toByte(),
                ((len shr 8) and 0xFF).toByte(),
                (len and 0xFF).toByte()
            )
        }
    }

    private fun derTlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        out.write(derLength(content.size))
        out.write(content)
        return out.toByteArray()
    }

    private fun derSeq(vararg items: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        items.forEach { body.write(it) }
        return derTlv(0x30, body.toByteArray())
    }

    private fun derSet(vararg items: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        items.forEach { body.write(it) }
        return derTlv(0x31, body.toByteArray())
    }

    private fun derExplicitTag(tagNumber: Int, inner: ByteArray): ByteArray {
        return derTlv(0xA0 or tagNumber, inner)
    }

    private fun derInteger(value: BigInteger): ByteArray = derTlv(0x02, value.toByteArray())
    private fun derOid(encodedOid: ByteArray): ByteArray = derTlv(0x06, encodedOid)
    private fun derUtf8String(text: String): ByteArray = derTlv(0x0C, text.toByteArray(StandardCharsets.UTF_8))

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derTlv(0x17, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
    }

    private fun derBitString(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size + 1)
        out.write(0x00) // unused bits = 0
        out.write(bytes)
        return derTlv(0x03, out.toByteArray())
    }
}
