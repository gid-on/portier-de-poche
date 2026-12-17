# Les mots du projet

> Ici et dans le code, « le praticien » désigne la personne qui utilise l'appli, quel que soit son métier.
> La « page » de la personne qui attend n'existe que si la page du visiteur est rallumée (elle est éteinte par défaut).

Portier de poche prévient le praticien qu'une personne attend à la porte et lui permet de l'ouvrir depuis son téléphone.

## Les personnes et leur attente

**Arrivée** :
Le signalement, par une personne devant la porte, qu'elle est là (rendez-vous, demande de rendez-vous ou facteur).
_Éviter_ : notification, message

**Personne qui attend** :
Une **Arrivée** réelle dont la personne n'est pas encore **Entrée**. Une **Arrivée d'essai** n'en est jamais une.
_Éviter_ : alerte en cours, patient en attente

**Arrivée d'essai** :
Une **Arrivée** fabriquée pour vérifier le système ; elle n'ouvre jamais la vraie porte.
_Éviter_ : fausse alerte, test

**Entrée** :
État d'une personne qui a franchi la porte : soit après une **Ouverture confirmée** (toutes les **Personnes qui attendent** au moment de l'appui entrent ensemble), soit déclarée à la main par le praticien (« Déjà entré, sans ouvrir »). Seule l'entrée fait passer la page de la personne au vert.
_Éviter_ : ouverte, traitée

## La porte

**Ouverture** :
Une demande d'ouvrir la porte faite par le praticien, en maintenant le bouton jusqu'au bout ou avec le **Cadenas** ; elle se termine par une **Issue**.
_Éviter_ : déverrouillage (c'est une des deux façons d'ouvrir, pas l'opération)

**Liste d'attente** :
Les **Arrivées** des 12 dernières heures gardées sur le téléphone (40 au plus), chacune **Personne qui attend** ou **Entrée** ; au-delà de 12 h, une arrivée est effacée du téléphone, pas seulement cachée.
_Éviter_ : historique (c'est la liste des **Ouvertures**)

**Faire entrer** :
Une **Ouverture** faite alors qu'il y a au moins une **Personne qui attend**.

**Préparation** :
La connexion à la serrure commencée dès que le doigt touche le bouton, pour que l'**Ouverture** soit rapide ; elle ne commande jamais rien à elle seule.
_Éviter_ : pré-connexion

**Issue** :
Le résultat d'une **Ouverture** : réussie, incertaine, échec, essai ou annulée. Il s'affiche de la même façon sur tous les écrans (vert, orange, rouge, gris).

**Ouverture annulée** :
Une **Ouverture** arrêtée par le praticien (« Annuler ») avant le départ de l'ordre : la porte n'a pas bougé. Ce n'est pas un échec, elle n'est jamais montrée en rouge.
_Éviter_ : échec « Annulé »

**Ordre accepté** :
La serrure a reconnu le téléphone et lance son moteur. Dès ce moment, la page des **Personnes qui attendent** passe au vert (la porte ne reste ouverte que quelques secondes) ; si l'**Ouverture** n'est finalement pas confirmée, leur page est corrigée aussitôt. La liste du praticien, elle, attend l'**Ouverture confirmée**.

**Sonnette d'abord** :
La sonnette extérieure (le SwitchBot qui appuie sur la sonnette sans fil, aussi appelée « voyant ») sonne dès la fin du maintien sur « Ouvrir », AVANT que la poignée ne s'ouvre : l'ordre à la serrure attend son appui au plus 1 seconde. Pour qu'elle parte sans délai, le téléphone se relie au SwitchBot d'avance, sans appuyer, dès que quelqu'un attend (2 minutes au plus, 3 reconnexions au plus). Jamais en mode essai.

**En consultation** :
Ce que voit une **Personne qui attend** quand le praticien touche « Plus tard » : « Merci de patienter : le praticien est en consultation ». Elle reste dans la liste (et le rappel aussi).

**Ouverture confirmée** :
Une **Ouverture** dont la serrure a annoncé l'action terminée et réussie. C'est la seule **Issue** qui fait **Entrer** les personnes.

**Issue incertaine** :
L'ordre est parti mais la serrure n'a pas confirmé que la porte est ouverte ; le praticien doit vérifier, et personne n'est **Entré** automatiquement.
_Éviter_ : semi-réussite

**Couplage** :
L'autorisation durable, créée une fois sur place, qui permet à ce téléphone de commander la serrure.
_Éviter_ : appairage, association

**Sonnette Imou** :
La sonnette vidéo **Imou Doorbell 3 Kit** (sur batterie, avec carillon) posée à la porte. Quand on appuie, le cloud d'Imou prévient notre serveur, qui fait sonner le téléphone du praticien.

**Photo du visiteur** :
L'unique image tirée de la vidéo de la **Sonnette Imou**, ouverte quelques secondes à la sonnerie puis coupée. Elle reste en mémoire, jamais enregistrée. Sans elle, l'**Ouverture** marche quand même.

**Carte** :
Ce qui s'affiche par-dessus les autres applis quand on sonne, téléphone déverrouillé : la **Photo du visiteur** et « Ouvrir » (à maintenir) ; la croix veut dire « Plus tard ».
_Éviter_ : bulle

**Écran d'appel** :
Ce qui s'affiche en grand quand on sonne, téléphone verrouillé : la même photo et les mêmes choix que la **Carte**.

**Cadenas** :
L'icône « Ouvrir la porte ». Elle ouvre dès qu'on la touche si une **Personne qui attend** est arrivée depuis moins de 3 minutes et que le téléphone est déverrouillé ; sinon, il faut maintenir le bouton.
