package fr.cabinet.porte

import android.content.Context

/**
 * Fonctions que le praticien peut allumer ou éteindre lui-même (Réglages → Apparence, Réglages avancés → Fonctions).
 * Rien de dangereux ici : la sécurité (empreinte, couplage, serveur) a ses propres réglages.
 * Par défaut, tout est allumé (sauf la bannière en plus de l'appel) et le thème suit le téléphone.
 */
object Fonctions {
    private fun p(c: Context) = c.getSharedPreferences("fonctions", Context.MODE_PRIVATE)

    /** Boutons « J'arrive · 2 min / 5 min » sous chaque personne qui attend. */
    fun jArrive(c: Context) = p(c).getBoolean("jArrive", true)
    /** 2ᵉ sonnerie si personne n'a répondu au bout de 2 minutes (sinon : mise à jour silencieuse). */
    fun rappel(c: Context) = p(c).getBoolean("rappel", true)
    /** Écran plein « Quelqu'un attend » quand le téléphone est verrouillé. */
    fun pleinEcran(c: Context) = p(c).getBoolean("pleinEcran", true)
    /** Petite vibration quand la porte s'est ouverte (un échec vibre toujours). */
    fun vibration(c: Context) = p(c).getBoolean("vibration", true)
    /** Liste « Déjà entrés » en bas de l'accueil. */
    fun dejaEntres(c: Context) = p(c).getBoolean("dejaEntres", true)

    /** Bannière Android en plus de l'écran d'appel ou de la carte. Éteinte : l'appel seul, comme sur un téléphone. */
    fun banniere(c: Context) = p(c).getBoolean("banniere", false)

    fun regler(c: Context, cle: String, v: Boolean) = p(c).edit().putBoolean(cle, v).apply()

    const val THEME_AUTO = 0
    const val THEME_CLAIR = 1
    const val THEME_SOMBRE = 2
    fun theme(c: Context) = p(c).getInt("theme", THEME_AUTO)
    fun reglerTheme(c: Context, t: Int) = p(c).edit().putInt("theme", t).apply()

    fun reinitialiser(c: Context) = p(c).edit().clear().apply()
}
