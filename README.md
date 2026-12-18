<p align="center"><img src="docs/images/banniere.png" alt="Portier de poche : on sonne, vous voyez qui c'est, vous ouvrez sans quitter votre place"></p>

# Portier de poche

Portier de poche relie une sonnette vidéo, un téléphone Android et une serrure connectée. Quand un visiteur sonne, le
téléphone affiche sa photo et un bouton pour ouvrir la porte.

C'est un projet **sur mesure**, conçu pour les besoins d'un praticien qui reçoit seul, sans secrétaire. Le code est
ouvert : chacun peut le reprendre et l'adapter à son activité. Ce n'est pas un produit prêt à brancher : l'installation
demande des connaissances en informatique.

| On sonne | La porte s'ouvre | Les réglages |
|:---:|:---:|:---:|
| <img src="docs/images/appel.png" width="230" alt="Écran d'appel avec la photo du visiteur et le bouton Ouvrir"> | <img src="docs/images/ouverte.png" width="230" alt="Écran vert Porte ouverte"> | <img src="docs/images/reglages.png" width="230" alt="Réglages du son, du volume et de la durée"> |

*Illustrations réalisées à partir des écrans de l'appli. L'écran vert est reconstitué et le visiteur est dessiné.*

## À qui c'est utile

À toute personne qui reçoit du public et travaille seule :

- **Santé** : kinésithérapie, ostéopathie, dentaire, psychologie, podologie…
- **Beauté et bien-être** : coiffure, esthétique, tatouage, massage…
- **Ateliers et bureaux** : artisanat, photographie, réparation, droit, comptabilité…

Dans tous ces métiers, aller ouvrir oblige à interrompre ce qu'on fait.

## Comment ça fonctionne

1. Le visiteur appuie sur la sonnette.
2. Le téléphone sonne comme pour un appel, même verrouillé. La photo du visiteur s'affiche dès qu'elle est
   disponible ; si elle manque, on peut quand même ouvrir.
3. On garde le doigt sur **Ouvrir** une demi-seconde. Dehors, une sonnette sans fil retentit pour prévenir le visiteur
   (facultatif).
4. Le téléphone envoie l'ordre à la serrure en Bluetooth, et la porte s'ouvre.

```mermaid
flowchart TB
    A[Sonnette vidéo<br>Imou] --> B[Cloud Imou]
    B --> C[Petit serveur<br>Cloudflare]
    C -- alerte chiffrée --> D[Firebase]
    D --> E[Votre téléphone<br>Android]
    E -- Bluetooth --> F[Serrure Nuki]
    E -- Bluetooth --> G[Robot SwitchBot]
    G --> H[La sonnette dehors<br>retentit]
```

Le serveur prévient le téléphone, mais il **ne peut pas ouvrir la porte**. L'ordre part toujours du téléphone, à
quelques mètres de la serrure.

## Comment ça se présente

**L'écran d'appel** montre la photo et trois boutons :

| Bouton | Ce qu'il fait |
|---|---|
| **Ouvrir** | Ouvre la porte. Il faut le maintenir, pour éviter les ouvertures par erreur. |
| **Rappel dans 3 min** | Coupe la sonnerie et prévient de nouveau environ 3 minutes plus tard. |
| **Parler via Imou** | Ouvre l'appli de la sonnette, pour parler au visiteur. |

**L'accueil** montre les personnes qui attendent et le bouton « Ouvrir ». **Les réglages** permettent de choisir le
son, le volume, la durée de la sonnerie et la vibration.

| Situation | Ce qui se passe |
|---|---|
| Le téléphone est verrouillé | On ouvre sans code pendant les 5 minutes qui suivent la sonnerie. Il reste verrouillé ensuite. |
| Plus de 5 minutes après | Le code ou l'empreinte du téléphone est demandé. |
| Personne ne répond | Un rappel arrive environ 2 minutes plus tard. |
| Deux visiteurs se suivent | Le second est signalé aussi, mais parfois avec 30 secondes de retard. Deux appuis à moins de 5 secondes comptent pour un seul. |
| Le téléphone est en silencieux ou en vibreur | La sonnerie ne s'entend pas. L'accueil le signale. |
| Quelqu'un passe devant la sonnette | Le téléphone peut sonner sans appui. Un réglage l'évite, mais la sonnerie arrive alors 30 secondes après l'appui. |
| Plus d'Internet | Le téléphone ne sonne plus. La serrure s'ouvre toujours en Bluetooth, et le carillon de la sonnette reste un secours. |
| Le téléphone vient de redémarrer | Il faut le déverrouiller une première fois pour qu'il puisse sonner. |
| L'appli ne marche plus | On ouvre avec la clé ou avec l'appli Nuki. |

## Le matériel

| Quoi | Modèle utilisé |
|---|---|
| Serrure connectée | Nuki Smart Lock Go (5<sup>e</sup> génération, en Bluetooth ; les anciennes ne sont pas prises en charge) |
| Sonnette vidéo | Imou Doorbell 3 Kit, sur batterie, avec son carillon |
| Signal « entrez » (facultatif) | SwitchBot Bot, qui appuie sur le bouton d'une sonnette sans fil |
| Téléphone | Android 10 ou plus récent (pas d'iPhone) |

Le serveur tient dans les offres gratuites de Cloudflare et de Firebase à la date de publication. Vérifiez leurs
conditions, et celles d'Imou, avant de vous lancer.

## Les possibilités

Le système est fait de briques séparées : la sonnette, le serveur, l'appli, la serrure. On peut en changer une sans tout
refaire, et les possibilités sont immenses. Quelques pistes, **qui ne sont pas incluses** et restent à développer :

- une autre marque de sonnette ou de serrure ;
- plusieurs portes, ou plusieurs personnes prévenues à tour de rôle ;
- l'alerte et le bouton « Ouvrir » sur une montre connectée ;
- des horaires d'ouverture, avec un message pour le visiteur en dehors ;
- un lien avec l'agenda, pour savoir qui est attendu ;
- un signal lumineux pour les visiteurs ou les professionnels malentendants.

## ⚠️ À lire avant d'installer

- **Cette appli ouvre une vraie porte.** Elle est fournie sans aucune garantie. Gardez toujours une clé.
- Ce n'est pas un produit prêt à brancher : il faut être à l'aise avec l'informatique. Chacun crée ses propres comptes
  et fabrique sa propre appli.
- Une sonnette vidéo filme des gens : lisez [les données personnelles](docs/DONNEES-PERSONNELLES.md).
- Projet indépendant, sans lien avec Nuki, Imou, SwitchBot, Cloudflare ou Google. Les marques citées appartiennent à
  leurs propriétaires.
- Le code a été écrit avec l'aide d'une intelligence artificielle (Claude Code).

## Pour aller plus loin

- [Installer le système](docs/INSTALLATION.md)
- [Données personnelles et RGPD](docs/DONNEES-PERSONNELLES.md)
- [Sécurité](SECURITY.md)
- [Les mots du projet](docs/GLOSSAIRE.md)

| Dossier | Contenu |
|---|---|
| `appli-android/` | L'appli (Kotlin, une seule bibliothèque : Firebase Messaging). |
| `serveur/` | Le serveur à coller dans Cloudflare, et ses tests. |
| `docs/` | Les guides. |

Dans le code, « le praticien » désigne la personne qui utilise l'appli, quel que soit son métier.

## Licence

[MIT](LICENSE) : vous pouvez utiliser, modifier et partager ce code, sans garantie.
Le son « ding-dong », l'icône et les images ont été créés pour le projet.
