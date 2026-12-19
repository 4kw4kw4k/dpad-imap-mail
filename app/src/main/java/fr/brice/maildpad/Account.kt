package fr.brice.maildpad

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Mot de passe d'application chiffré AES-GCM, clé dans Android Keystore.
// Jamais en clair, jamais dans les logs.
data class MailConfig(
    val email: String, val username: String,
    val imapHost: String, val imapPort: Int, val imapSecurity: String,
    val smtpHost: String, val smtpPort: Int, val smtpSecurity: String
)

object Providers {
    // Ensembles créés une fois : preset() est appelé à chaque config(),
    // donc à chaque opération réseau.
    private val GMAIL = setOf("gmail.com", "googlemail.com")
    private val OUTLOOK = setOf(
        "outlook.com", "hotmail.com", "hotmail.fr", "live.com", "live.fr", "msn.com"
    )
    private val ICLOUD = setOf("icloud.com", "me.com", "mac.com")
    private val ORANGE = setOf("orange.fr", "wanadoo.fr")
    private val SFR = setOf("sfr.fr", "neuf.fr", "numericable.fr")

    fun preset(email: String): MailConfig {
        val domain = email.substringAfter('@', "").lowercase().trim()
        fun c(i: String, ip: Int, isec: String, sm: String, sp: Int, ssec: String) =
            MailConfig(email, email, i, ip, isec, sm, sp, ssec)
        return when {
            domain in GMAIL ->
                c("imap.gmail.com", 993, "SSL", "smtp.gmail.com", 465, "SSL")
            domain in OUTLOOK ->
                c("outlook.office365.com", 993, "SSL", "smtp.office365.com", 587, "STARTTLS")
            domain.startsWith("yahoo.") ->
                c("imap.mail.yahoo.com", 993, "SSL", "smtp.mail.yahoo.com", 465, "SSL")
            domain in ICLOUD ->
                c("imap.mail.me.com", 993, "SSL", "smtp.mail.me.com", 587, "STARTTLS")
            domain in ORANGE ->
                c("imap.orange.fr", 993, "SSL", "smtp.orange.fr", 465, "SSL")
            domain == "free.fr" ->
                c("imap.free.fr", 993, "SSL", "smtp.free.fr", 465, "SSL")
            domain in SFR ->
                c("imap.sfr.fr", 993, "SSL", "smtp.sfr.fr", 465, "SSL")
            domain == "laposte.net" ->
                c("imap.laposte.net", 993, "SSL", "smtp.laposte.net", 465, "SSL")
            domain.isNotBlank() ->
                c("imap.$domain", 993, "SSL", "smtp.$domain", 587, "STARTTLS")
            else -> c("", 993, "SSL", "", 587, "STARTTLS")
        }
    }
}

object Account {
    private const val PREFS = "maildpad"
    private const val ALIAS = "maildpad_key"

    fun email(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("email", "") ?: ""

    fun hasAccount(ctx: Context): Boolean =
        email(ctx).isNotBlank() &&
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains("pw_ct")

    fun config(ctx: Context): MailConfig {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val email = email(ctx)
        val preset = Providers.preset(email)
        return MailConfig(
            email,
            prefs.getString("username", "")?.ifBlank { email } ?: email,
            prefs.getString("imap_host", "")?.ifBlank { preset.imapHost } ?: preset.imapHost,
            prefs.getInt("imap_port", preset.imapPort),
            prefs.getString("imap_security", preset.imapSecurity) ?: preset.imapSecurity,
            prefs.getString("smtp_host", "")?.ifBlank { preset.smtpHost } ?: preset.smtpHost,
            prefs.getInt("smtp_port", preset.smtpPort),
            prefs.getString("smtp_security", preset.smtpSecurity) ?: preset.smtpSecurity
        )
    }

    fun save(ctx: Context, config: MailConfig, password: String) {
        val email = config.email
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("email", email.trim())
            .putString("username", config.username.trim())
            .putString("imap_host", config.imapHost.trim())
            .putInt("imap_port", config.imapPort)
            .putString("imap_security", config.imapSecurity)
            .putString("smtp_host", config.smtpHost.trim())
            .putInt("smtp_port", config.smtpPort)
            .putString("smtp_security", config.smtpSecurity)
            .putString("pw_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("pw_ct", Base64.encodeToString(ct, Base64.NO_WRAP))
            .apply()
    }

    fun password(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val iv = Base64.decode(prefs.getString("pw_iv", ""), Base64.NO_WRAP)
        val ct = Base64.decode(prefs.getString("pw_ct", ""), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }
}
