package fr.cabinet.porte

import fr.cabinet.porte.Porte.Etat
import fr.cabinet.porte.Porte.Issue

/** Teinte d'un résultat (chaque écran la traduit dans ses couleurs). */
enum class Teinte { VERT, ORANGE, ROUGE, GRIS }

/**
 * Comment montrer le résultat d'une Ouverture : la MÊME règle sur l'accueil, l'écran
 * « Quelqu'un attend » et le panneau rapide (widget, menu du haut). Testée.
 */
class Affichage(
    val issue: Issue,
    /** ✓ ⚠ ✕ 🧪 ⏹ : dessinés en icônes à l'écran (voir [Ui.signes]). */
    val signe: String,
    val titre: String,
    val conseil: String?,
    val teinte: Teinte,
    /** L'écran de résultat se ferme seul après ce délai (null = il reste : il faut le voir). */
    val fermerApresMs: Long?,
    /** Le bouton devient « Réessayer ». */
    val reessayer: Boolean,
    /** Grand écran coloré sur l'accueil (jamais pour une annulation : le praticien vient de la demander). */
    val grandEcran: Boolean,
) {
    /** Le résultat en une ou deux lignes (petits écrans). */
    val ligne: String get() = "$signe $titre" + (conseil?.let { "\n$it" } ?: "")

    companion object {
        const val FERMER_REUSSIE_MS = 2_000L
        const val FERMER_ESSAI_MS = 2_500L

        fun de(f: Etat.Fini): Affichage = de(f.issue, f.message, f.conseil)

        fun de(issue: Issue, message: String, conseil: String?): Affichage {
            val titre = (if (issue == Issue.ECHEC) "Échec : $message" else message).replaceFirstChar { it.uppercase() }
            return when (issue) {
                Issue.REUSSIE -> Affichage(issue, "✓", titre, conseil, Teinte.VERT, FERMER_REUSSIE_MS, false, true)
                Issue.ESSAI -> Affichage(issue, "🧪", titre, conseil ?: "Version de test : la vraie porte est restée fermée.",
                    Teinte.ORANGE, FERMER_ESSAI_MS, false, true)
                Issue.INCERTAIN -> Affichage(issue, "⚠", titre, conseil, Teinte.ORANGE, null, false, true)
                Issue.ECHEC -> Affichage(issue, "✕", titre, conseil, Teinte.ROUGE, null, true, true)
                Issue.ANNULEE -> Affichage(issue, "⏹", titre, conseil ?: "La porte n'a pas bougé.", Teinte.GRIS, null, false, false)
            }
        }
    }
}

/**
 * Quel résultat est NOUVEAU pour un écran : jamais montré deux fois, jamais un résultat de plus de
 * 2 minutes (par exemple en revenant dans l'appli le lendemain).
 */
class SuiviResultats(dernierVu: Long = 0L) {
    var dernierVu: Long = dernierVu
        private set

    /** Ce qui est déjà affiché quand l'écran s'ouvre ne compte pas comme nouveau. */
    fun dejaVu(e: Etat) { (e as? Etat.Fini)?.let { dernierVu = maxOf(dernierVu, it.quand) } }

    /** Le résultat à montrer maintenant, ou null. */
    fun nouveau(e: Etat, maintenant: Long = System.currentTimeMillis()): Etat.Fini? {
        val f = e as? Etat.Fini ?: return null
        if (f.quand <= dernierVu) return null
        dernierVu = f.quand
        return if (maintenant - f.quand > PERIME_MS) null else f
    }

    companion object {
        const val PERIME_MS = 120_000L
    }
}
