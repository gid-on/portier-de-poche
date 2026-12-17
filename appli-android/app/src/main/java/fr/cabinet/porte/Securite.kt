package fr.cabinet.porte

import android.app.Activity
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.WindowManager
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Protections communes aux écrans qui montrent des visiteurs ou ouvrent la porte. */
object Securite {

    /**
     *  - Cache les fenêtres d'autres applis posées par-dessus (Android 12+) : personne ne peut
     *    faire « maintenir » le bouton à l'insu de l'utilisateur avec un calque transparent.
     *  - Pas de vignette lisible dans la liste des applis récentes (les noms des visiteurs n'y
     *    apparaissent pas). Avant Android 13, seul FLAG_SECURE le permet (il bloque aussi les captures).
     */
    fun proteger(a: Activity) {
        if (Build.VERSION.SDK_INT >= 31) a.window.setHideOverlayWindows(true)
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(false)
        else a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    // ---------------------------------------------------------------- chiffrement des données locales

    /**
     * Chiffrement des données des visiteurs rangées sur le téléphone (AES-GCM, clé du coffre-fort
     * Android). Cette clé reste utilisable téléphone verrouillé : les alertes doivent pouvoir être
     * enregistrées à leur arrivée, même dans la poche. Le fichier ne contient plus qu'un bloc illisible.
     */
    private fun cle(alias: String): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return gen.generateKey()
    }

    /** Clé devenue inutilisable : la prochaine écriture en fabriquera une neuve. Ce qu'elle protégeait est illisible. */
    fun oublierCle(alias: String) = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)

    fun chiffrer(alias: String, texte: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, cle(alias))
        return Base64.encodeToString(c.iv + c.doFinal(texte.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    /** Déchiffre ; lève une exception si le bloc est abîmé ou si la clé a changé. */
    fun dechiffrer(alias: String, bloc: String): String {
        val b = Base64.decode(bloc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, cle(alias), GCMParameterSpec(128, b, 0, 12))
        return String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
    }
}
