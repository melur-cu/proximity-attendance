package att.student

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

/** The student's P-256 signing key, created once in secure hardware (REG-3). */
object SigningKey {
    private const val ALIAS = "att_sign"

    fun get(): KeyPair {
        val ks = keyStore()
        val entry = ks.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry
        if (entry != null) return KeyPair(entry.certificate.publicKey, entry.privateKey)
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        gen.initialize(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return gen.generateKeyPair()
    }
}

/** Fingerprint, face or screen lock, through the system prompt (no extra libraries). */
object Auth {
    fun hasStrongBiometric(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val bm = ctx.getSystemService(BiometricManager::class.java) ?: return false
        return bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun confirm(activity: Activity, title: String, onOk: () -> Unit, onFail: (String) -> Unit) {
        val executor = activity.mainExecutor
        val b = BiometricPrompt.Builder(activity).setTitle(title).setSubtitle("Confirm it is you")
        when {
            Build.VERSION.SDK_INT >= 30 && hasStrongBiometric(activity) -> {
                b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                b.setNegativeButton("Cancel", executor) { _, _ -> onFail("Cancelled") }
            }
            Build.VERSION.SDK_INT >= 30 ->
                b.setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            Build.VERSION.SDK_INT == 29 ->
                @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
            else ->
                b.setNegativeButton("Cancel", executor) { _, _ -> onFail("Cancelled") }
        }
        try {
            b.build().authenticate(CancellationSignal(), executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onOk()
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) =
                    onFail(errString?.toString() ?: "Could not confirm")
            })
        } catch (e: Exception) {
            onFail("This phone needs a screen lock with fingerprint or face: ${e.message}")
        }
    }
}

/**
 * Beacon secrets, one per teacher, encrypted with a hardware AES key that only works for
 * [AUTH_SECONDS] after the student confirms with fingerprint or face (CRY-13). The key is
 * kept out of backups and is lost on reinstall, which forces a new registration (REG-14).
 */
object Vault {
    private const val ALIAS = "att_vault"
    private const val AUTH_SECONDS = 60

    class Locked : Exception("Confirm with fingerprint or face first")
    class Lost : Exception("Saved registrations can no longer be opened. Register again with your teachers.")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("vault", Context.MODE_PRIVATE)

    private fun key(ctx: Context): SecretKey {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val b = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= 30) {
            val type = if (Auth.hasStrongBiometric(ctx)) KeyProperties.AUTH_BIOMETRIC_STRONG else KeyProperties.AUTH_DEVICE_CREDENTIAL
            b.setUserAuthenticationParameters(AUTH_SECONDS, type)
        } else {
            @Suppress("DEPRECATION") b.setUserAuthenticationValidityDurationSeconds(AUTH_SECONDS)
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(b.build())
        return gen.generateKey()
    }

    /** Teacher tag -> beacon secret. Throws [Locked] if the student has not just confirmed. */
    fun read(ctx: Context): MutableMap<Int, ByteArray> {
        val stored = prefs(ctx).getString("blob", null) ?: return HashMap()
        val raw = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.DECRYPT_MODE, key(ctx), GCMParameterSpec(128, raw, 0, 12))
        } catch (e: android.security.keystore.UserNotAuthenticatedException) {
            throw Locked()
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            clear(ctx)
            throw Lost()
        }
        val plain = try {
            cipher.doFinal(raw, 12, raw.size - 12)
        } catch (e: Exception) {
            clear(ctx)
            throw Lost()
        }
        val d = DataInputStream(ByteArrayInputStream(plain))
        val out = HashMap<Int, ByteArray>()
        repeat(d.readInt()) {
            val tag = d.readInt()
            out[tag] = ByteArray(d.readUnsignedShort()).also { d.readFully(it) }
        }
        return out
    }

    fun write(ctx: Context, secrets: Map<Int, ByteArray>) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply {
            writeInt(secrets.size)
            for ((tag, s) in secrets) { writeInt(tag); writeShort(s.size); write(s) }
        }.flush()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key(ctx))
        } catch (e: android.security.keystore.UserNotAuthenticatedException) {
            throw Locked()
        }
        val ct = cipher.doFinal(bytes.toByteArray())
        val blob = cipher.iv + ct
        prefs(ctx).edit().putString("blob", Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().clear().apply()
        try { keyStore().deleteEntry(ALIAS) } catch (_: Exception) {}
    }
}
