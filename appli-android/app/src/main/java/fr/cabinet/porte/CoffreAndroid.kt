package fr.cabinet.porte

import android.annotation.SuppressLint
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

/** Le coffre branché sur le vrai téléphone : fichier « reglages » et puce de sécurité Android. */
fun Coffre(context: Context): Coffre =
    Coffre(TiroirAndroid(context.getSharedPreferences("reglages", Context.MODE_PRIVATE)), PuceAndroid)

/** Le fichier de réglages Android (mêmes noms et mêmes types qu'avant : rien à convertir). */
private class TiroirAndroid(private val prefs: SharedPreferences) : Tiroir {
    override fun contient(cle: String) = prefs.contains(cle)
    override fun texte(cle: String): String? = prefs.getString(cle, null)
    override fun entier(cle: String, defaut: Int) = prefs.getInt(cle, defaut)
    override fun long(cle: String, defaut: Long) = prefs.getLong(cle, defaut)
    override fun booleen(cle: String, defaut: Boolean) = prefs.getBoolean(cle, defaut)

    @SuppressLint("ApplySharedPref") // écriture immédiate voulue pour la clé et sa protection
    override fun ecrire(changements: Map<String, Any?>, immediat: Boolean) {
        val e = prefs.edit()
        for ((k, v) in changements) when (v) {
            null -> e.remove(k)
            is String -> e.putString(k, v)
            is Int -> e.putInt(k, v)
            is Long -> e.putLong(k, v)
            is Boolean -> e.putBoolean(k, v)
            else -> error("type non rangeable : $k")
        }
        if (immediat) e.commit() else e.apply()
    }
}

/**
 * La puce de sécurité Android (Android Keystore) : la clé ne peut pas être extraite du téléphone,
 * même en copiant les fichiers de l'appli. La clé [CoffreSerrure.ALIAS] n'est utilisable que
 * téléphone déverrouillé (setUnlockedDeviceRequired).
 */
private object PuceAndroid : PuceSecurite {

    private fun cle(alias: String): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        fun creer(puceDediee: Boolean): SecretKey {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    // Clé « déverrouillage exigé » : illisible tant que le téléphone est verrouillé
                    // (sauf la clé « libre »).
                    .setUnlockedDeviceRequired(alias != CoffreSerrure.ALIAS_LIBRE)
                    // Puce de sécurité dédiée (StrongBox) si le téléphone en a une.
                    .setIsStrongBoxBacked(puceDediee)
                    .build()
            )
            return gen.generateKey()
        }
        return try { creer(true) } catch (_: android.security.keystore.StrongBoxUnavailableException) { creer(false) }
    }

    override fun chiffrer(alias: String, donnees: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, cle(alias))
        return Base64.encodeToString(c.iv + c.doFinal(donnees), Base64.NO_WRAP)
    }

    override fun dechiffrer(alias: String, texte: String): ByteArray {
        try {
            val b = Base64.decode(texte, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, cle(alias), GCMParameterSpec(128, b, 0, 12))
            return c.doFinal(b, 12, b.size - 12)
        } catch (_: android.security.keystore.UserNotAuthenticatedException) {
            throw PuceVerrouillee()
        }
    }

    override fun supprimer(alias: String) {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }
}
