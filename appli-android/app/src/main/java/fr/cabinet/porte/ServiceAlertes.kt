package fr.cabinet.porte

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Réception des messages Firebase (même appli fermée).
 *
 * Règles de sécurité :
 *  - le contenu est chiffré pour CE téléphone : un message illisible est ignoré ;
 *  - un message ne peut JAMAIS ouvrir la porte, ni marquer quelqu'un « entré », ni se faire passer
 *    pour une fausse arrivée : il ne fait qu'AJOUTER une alerte (vérifiée champ par champ) ou
 *    faire sonner de nouveau une alerte qui attend ;
 *  - un message déjà reçu (même identifiant) ou trop vieux est ignoré.
 */
class ServiceAlertes : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        Serveur.majToken(this, token)
    }

    override fun onMessageReceived(m: RemoteMessage) {
        val d = m.data
        val type = d["type"] ?: return
        val contenu = Serveur.dechiffrer(this, d) ?: return
        // Google peut rétrograder un message urgent : il arrive alors en retard. À voir dans le rapport.
        if (m.originalPriority == RemoteMessage.PRIORITY_HIGH && m.priority != RemoteMessage.PRIORITY_HIGH)
            Porte.log("Message urgent rétrogradé par Google : Android peut le retarder")
        Serveur.signeDeVie(this) // Internet marche : on en profite pour renvoyer ce qui attendait
        val id = contenu.optString("id")
        when (type) {
            "alerte", "test" -> {
                val a = Alerte.depuisServeur(
                    id = id,
                    motif = contenu.optString("motif"),
                    nom = contenu.optString("nom"),
                    tel = contenu.optString("tel"),
                    langue = contenu.optString("langue"),
                    envoi = contenu.optLong("t"),
                    maintenant = System.currentTimeMillis(),
                    test = type == "test",
                )
                if (a == null) { Porte.log("Alerte du serveur refusée (contenu invalide ou trop ancien)"); return }
                if (Alertes.ajouter(this, a)) {
                    Porte.log("Alerte reçue du serveur (${a.motif}${if (a.essai) ", test" else ""})")
                    Serveur.accuserReception(this, a.id) // page du visiteur : « Message bien reçu »
                    if (!a.essai) Porte.preparerSonnette(this)
                    if (a.motif == "sonnette") {
                        fr.cabinet.porte.sonnette.BulleSonnette.surSonnerie(this, a.id)
                        fr.cabinet.porte.sonnette.JournalSonnette.recue(this, a, contenu.optLong("t"))
                        // Android laisse l'appli éveillée tant que cette fonction n'a pas fini : on attend la 1re photo, 6 s au plus.
                        fr.cabinet.porte.sonnette.PhotoSonnette.suivre(this, a).await(6, java.util.concurrent.TimeUnit.SECONDS)
                    }
                }
            }
            "rappel" -> {
                Alertes.rappeler(this, id)
                // Téléphone en main : la carte revient aussi, sinon ça sonnerait sans rien montrer.
                if (Fonctions.rappel(this) && Alertes.liste(this).any { it.id == id && !it.ouverte && it.motif == "sonnette" })
                    fr.cabinet.porte.sonnette.BulleSonnette.surSonnerie(this, id)
            }
            "etat" -> {
                // Vieux message (téléphone longtemps éteint) : l'accueil redemandera l'état au serveur.
                if (kotlin.math.abs(System.currentTimeMillis() - contenu.optLong("t")) < 30 * 60_000L)
                    fr.cabinet.porte.sonnette.SanteSonnette.recue(this, contenu.optString("code"))
            }
            else -> Porte.log("Message du serveur de type inconnu ignoré")
        }
    }
}
