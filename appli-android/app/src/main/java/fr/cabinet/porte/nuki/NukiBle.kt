package fr.cabinet.porte.nuki

import android.content.Context

/**
 * Point d'entrée utilisé par l'appli : la conversation [NukiSession] sur le transport Bluetooth
 * [LiaisonBle]. (Les tests branchent la même conversation sur une serrure simulée.)
 * Fonctions BLOQUANTES : à appeler hors de l'écran.
 */
object NukiBle {
    /** Nouvelle conversation sur le Bluetooth (une par opération). */
    fun session(context: Context, journal: (String) -> Unit) = NukiSession(LiaisonBle(context, journal), journal)
}
