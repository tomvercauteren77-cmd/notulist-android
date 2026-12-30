package app.notulist.android

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Instellingen. De Gemini-sleutel wordt versleuteld bewaard met een sleutel uit de Android Keystore. */
object Settings {
    /// standaardmodel zoals in de Windows-versie: gemini-2.5-pro geeft sinds december 2026 HTTP 404 voor nieuwe Google-projecten
    const val DEFAULT_MODEL = "gemini-3.8-flash"
    val MODELS = Check.PREFERRED
    private const val ALIAS = "notulist-gemini"
    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("instellingen", Context.MODE_PRIVATE)
    }

    var transcribeModel: String
        get() = prefs.getString("transcribe_model", DEFAULT_MODEL)!!
        set(v) = prefs.edit().putString("transcribe_model", v).apply()

    var summaryModel: String
        get() = prefs.getString("summary_model", DEFAULT_MODEL)!!
        set(v) = prefs.edit().putString("summary_model", v).apply()

    /** Actiepunten alleen bij een concrete afspraak of opdracht (zoals actions_strict in de Windows-versie; standaard uit). */
    var actionsStrict: Boolean
        get() = prefs.getBoolean("actions_strict", false)
        set(v) = prefs.edit().putBoolean("actions_strict", v).apply()

    /** Afgewerkte stukken al tijdens de opname naar Gemini sturen (standaard uit: de audio vertrekt dan tijdens de vergadering). */
    var liveTranscribe: Boolean
        get() = prefs.getBoolean("live_transcribe", false)
        set(v) = prefs.edit().putBoolean("live_transcribe", v).apply()

    /** De gids "Eerste stappen" werd al eens getoond. */
    var guideShown: Boolean
        get() = prefs.getBoolean("guide_shown", false)
        set(v) = prefs.edit().putBoolean("guide_shown", v).apply()

    /** Laatst gebruikte deelnemers en woordenlijst, als voorstel voor een nieuwe vergadering. */
    var lastParticipants: String
        get() = prefs.getString("last_participants", "")!!
        set(v) = prefs.edit().putString("last_participants", v).apply()
    var lastGlossary: String
        get() = prefs.getString("last_glossary", "")!!
        set(v) = prefs.edit().putString("last_glossary", v).apply()

    val hasKey: Boolean get() = prefs.contains("gemini_key")

    var geminiKey: String?
        get() = prefs.getString("gemini_key", null)?.let {
            try { decrypt(it) } catch (e: Exception) { Log.write("sleutel ontcijferen mislukt: ${e.javaClass.simpleName}"); null }
        }
        set(v) {
            if (v.isNullOrBlank()) prefs.edit().remove("gemini_key").apply()
            else prefs.edit().putString("gemini_key", encrypt(v.trim())).apply()
        }

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret())
        val enc = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val (iv, enc) = s.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
        return String(c.doFinal(enc), Charsets.UTF_8)
    }
}
