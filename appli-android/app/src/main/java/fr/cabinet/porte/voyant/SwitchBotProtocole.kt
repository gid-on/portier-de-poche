package fr.cabinet.porte.voyant

import java.util.UUID

/**
 * Protocole Bluetooth du SwitchBot Bot (le petit « doigt » qui appuie sur le bouton de la sonnette
 * sans fil : le récepteur à l'extérieur sonne et son voyant s'allume).
 *
 * Source : documentation OFFICIELLE de SwitchBot (OpenWonderLabs/SwitchBotAPI-BLE, devicetypes/bot.md).
 *  - service  cba20d00-224d-11e6-9fb8-0002a5d5c51b
 *  - écriture cba20002-…   (téléphone → Bot)
 *  - réponses cba20003-…   (Bot → téléphone, notifications)
 *  - « appuyer puis revenir » : 57 01 00 ; « infos (piles…) » : 57 02
 *  - 1er octet de la réponse : 01 = OK, 03 = occupé, 05 = commande non prise en charge (Bot en
 *    mode interrupteur), 06 = piles faibles, 07/09 = Bot protégé par mot de passe…
 * Le mode avec mot de passe n'est pas décrit par SwitchBot : le Bot doit rester SANS mot de passe.
 * Ce n'est pas grave : au pire, quelqu'un fait sonner la sonnette ; le Bot n'ouvre jamais la porte.
 *
 * Fonctions pures (sans Android) : testées sur l'ordinateur.
 */
object SwitchBotProtocole {

    private fun uuid(court: String) = UUID.fromString("cba2$court-224d-11e6-9fb8-0002a5d5c51b")
    val SERVICE: UUID = uuid("0d00")
    val ECRITURE: UUID = uuid("0002")
    val REPONSE: UUID = uuid("0003")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /**
     * Données de service des annonces (nouveau Bot : fd3d ; ancien : 0d00). Le code court 0d00 est
     * écrit octets inversés dans l'annonce : selon le téléphone, il est lu « 0d00 » ou « 000d ».
     * On accepte les deux (le 1er octet doit de toute façon dire « Bot »).
     */
    val DONNEES_ANNONCE = listOf("0000fd3d-0000-1000-8000-00805f9b34fb", "00000d00-0000-1000-8000-00805f9b34fb",
        "0000000d-0000-1000-8000-00805f9b34fb")

    val APPUYER = byteArrayOf(0x57, 0x01, 0x00)
    val INFOS = byteArrayOf(0x57, 0x02)

    enum class Statut(val code: Int, val texte: String) {
        OK(0x01, "OK"),
        ERREUR(0x02, "erreur du SwitchBot"),
        OCCUPE(0x03, "SwitchBot occupé"),
        VERSION(0x04, "version du SwitchBot incompatible"),
        NON_PRIS_EN_CHARGE(0x05, "SwitchBot en mode interrupteur"),
        PILES_FAIBLES(0x06, "piles du SwitchBot faibles"),
        CHIFFRE(0x07, "SwitchBot protégé par un mot de passe"),
        NON_CHIFFRE(0x08, "SwitchBot sans mot de passe"),
        MOT_DE_PASSE(0x09, "mot de passe du SwitchBot refusé"),
        INCONNU(-1, "réponse inconnue du SwitchBot");

        companion object {
            fun de(octet: Byte): Statut = entries.firstOrNull { it.code == (octet.toInt() and 0xFF) } ?: INCONNU
        }
    }

    /** Statut d'une réponse (null si la réponse est vide). */
    fun statut(reponse: ByteArray?): Statut? = reponse?.firstOrNull()?.let { Statut.de(it) }

    /** Niveau des piles (%) dans la réponse à [INFOS], ou null. */
    fun piles(reponse: ByteArray?): Int? {
        if (reponse == null || reponse.size < 2 || statut(reponse) != Statut.OK) return null
        return (reponse[1].toInt() and 0xFF).takeIf { it in 0..100 }
    }

    /** Conseil à afficher selon la réponse (null = rien à faire). */
    fun conseil(s: Statut): String? = when (s) {
        Statut.NON_PRIS_EN_CHARGE -> "Dans l'appli SwitchBot, mets le Bot en mode « Appuyer » (pas « Interrupteur »)."
        Statut.CHIFFRE, Statut.MOT_DE_PASSE -> "Dans l'appli SwitchBot, enlève le mot de passe du Bot."
        Statut.PILES_FAIBLES -> "Change la pile du SwitchBot (CR2)."
        Statut.OCCUPE -> "Réessaie dans quelques secondes."
        else -> null
    }

    /**
     * Cette annonce Bluetooth est-elle celle d'un SwitchBot Bot ?
     * [donneesService] : données de service par UUID (texte en minuscules) ; [nom] : nom annoncé ;
     * [services] : UUID de services annoncés.
     * Le 1er octet des données de service donne le type d'appareil : 'H' (0x48) = Bot.
     */
    fun estUnBot(donneesService: Map<String, ByteArray>, nom: String?, services: List<String>): Boolean {
        val type = DONNEES_ANNONCE.firstNotNullOfOrNull { donneesService[it] }?.firstOrNull()?.let { it.toInt() and 0x7F }
        if (type != null) return type == 0x48
        return nom?.startsWith("WoHand", ignoreCase = true) == true || services.any { it.equals(SERVICE.toString(), true) }
    }
}
