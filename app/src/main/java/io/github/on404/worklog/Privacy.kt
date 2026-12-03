package io.github.on404.worklog

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected backup files: AES-256-GCM with a key made from the password
 * (PBKDF2-SHA256, 120,000 rounds, random salt). Without the password the file can't be read;
 * a changed byte makes it fail rather than restore wrong data.
 */
object CryptoBox {
    private val MAGIC = "WLENC1".toByteArray()
    private const val ROUNDS = 120_000

    fun isEncrypted(bytes: ByteArray) = bytes.size > MAGIC.size + 28 && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    /** PBKDF2-HMAC-SHA256 (written out: Android 6 and 7 don't offer it ready-made). */
    private fun key(password: String, salt: ByteArray): SecretKey {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        mac.update(salt)
        mac.update(byteArrayOf(0, 0, 0, 1))                 // block 1 gives the 32 bytes we need
        var u = mac.doFinal()
        val out = u.copyOf()
        repeat(ROUNDS - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return SecretKeySpec(out, "AES")
    }

    fun encrypt(plain: ByteArray, password: String): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
        c.updateAAD(MAGIC)
        return MAGIC + salt + iv + c.doFinal(plain)
    }

    /** Null if the password is wrong or the file was changed. */
    fun decrypt(bytes: ByteArray, password: String): ByteArray? = try {
        val salt = bytes.copyOfRange(MAGIC.size, MAGIC.size + 16)
        val iv = bytes.copyOfRange(MAGIC.size + 16, MAGIC.size + 28)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
        c.updateAAD(MAGIC)
        c.doFinal(bytes.copyOfRange(MAGIC.size + 28, bytes.size))
    } catch (e: Exception) {
        null
    }
}

/**
 * The backup password, kept so weekly automatic backups can be protected too. It is stored
 * encrypted with a key that lives in the phone's secure key store and never leaves it.
 */
object BackupPassword {
    private const val ALIAS = "worklog_backup_password"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("privacy", Context.MODE_PRIVATE)

    private fun storeKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun isSet(c: Context) = prefs(c).contains("pw")

    fun get(c: Context): String? = try {
        val data = Base64.decode(prefs(c).getString("pw", null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, storeKey(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        String(cipher.doFinal(data.copyOfRange(12, data.size)), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    fun set(c: Context, password: String?) {
        if (password.isNullOrEmpty()) {
            prefs(c).edit { remove("pw") }
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, storeKey())
        val data = cipher.iv + cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        prefs(c).edit { putString("pw", Base64.encodeToString(data, Base64.NO_WRAP)) }
    }
}

/**
 * App lock: after the app has been away for a minute, it asks for the fingerprint, face or
 * screen lock before showing anything. While locked the screen is hidden from the recent-apps view.
 */
class AppLock(private val activity: AppCompatActivity) {
    private val confirm: ActivityResultLauncher<Intent> =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            if (r.resultCode == Activity.RESULT_OK) unlocked() else activity.finishAffinity()
        }
    private var asking = false

    fun onResume() {
        val on = SettingsStore(activity).profile.appLock
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!on || !needed() || asking) return
        if (!canLock(activity)) return                 // the screen lock was removed: nothing to ask
        asking = true
        activity.window.decorView.alpha = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricPrompt.Builder(activity)
                .setTitle(activity.getString(R.string.lock_title))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = unlocked()
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        asking = false
                        activity.finishAffinity()
                    }
                })
        } else {
            @Suppress("DEPRECATION")
            val i = activity.getSystemService(KeyguardManager::class.java)
                .createConfirmDeviceCredentialIntent(activity.getString(R.string.lock_title), null)
            if (i == null) unlocked() else confirm.launch(i)
        }
    }

    fun onStart() {
        started++
    }

    /** The last of the app's screens went away: remember when (back within a minute: no need to ask). */
    fun onStop() {
        started = (started - 1).coerceAtLeast(0)
        if (started == 0 && !asking) leftAt = SystemClock.elapsedRealtime()
    }

    private fun unlocked() {
        asking = false
        unlockedOnce = true
        leftAt = 0L
        activity.window.decorView.alpha = 1f
    }

    companion object {
        private const val GRACE_MS = 60_000L
        private var unlockedOnce = false
        private var leftAt = 0L
        private var started = 0

        fun needed(): Boolean = !unlockedOnce || (leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > GRACE_MS)

        /** The phone has a screen lock (needed for the app lock). */
        fun canLock(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    }
}
