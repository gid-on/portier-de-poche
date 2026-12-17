# Données personnelles

> Nous ne sommes pas juristes. Ce document décrit ce que fait le système. Pour vos obligations, adressez-vous à la
> CNIL ou à l'ordre de votre profession. La personne qui installe le système pour son activité en est responsable.

## Quand quelqu'un sonne

| Donnée | Où elle passe | Combien de temps |
|---|---|---|
| Photo du visiteur | Vidéo ouverte quelques secondes chez Imou. Le téléphone en tire **une seule image**. | Pas enregistrée par l'appli. Elle peut s'afficher dans la notification, même sur l'écran verrouillé. |
| Heure d'arrivée et état (attend, ouvert) | Serveur Cloudflare et téléphone | 12 heures, puis effacement automatique |
| Historique des ouvertures (heure et résultat, sans photo ni nom) | Téléphone seulement | 30 jours. Les lignes plus anciennes sont effacées à l'ouverture suivante. |
| Journal technique (heure, résultat, extrait filtré des messages Imou non reconnus, sans photo) | Serveur Cloudflare | 7 jours |
| Empreinte de l'adresse Internet, contre les abus | Serveur Cloudflare | Environ 1 heure |
| Identifiant de la sonnette, accès à Imou et niveau de batterie | Serveur Cloudflare | Sans limite, jusqu'à la suppression de la base |
| Modèle du téléphone relié et son adresse Firebase | Serveur Cloudflare | Tant que le téléphone est relié |

Le message qui transite par Google (Firebase) est chiffré : seul votre téléphone peut le lire.

Imou conserve ses propres données, et le carillon peut enregistrer sur sa carte SD : cela se règle dans l'appli Imou.
Imou, Cloudflare et Google sont des sociétés étrangères à l'Union européenne.

## Ce que vous devez faire

- Filmer seulement le pas de la porte, jamais la voie publique.
- Poser un panneau qui informe de la présence d'une caméra.
- Limiter la durée des enregistrements, ou les désactiver.
- Ajouter une fiche « sonnette vidéo » à votre registre des traitements.
- Professionnels de santé : se renseigner sur l'hébergement des données de santé (HDS).

## La page du visiteur (éteinte)

Le serveur contient aussi une page, ouverte par une puce NFC ou un QR code, où le visiteur donne son motif et son nom.
Elle est **éteinte** (`pagePatient: false`). Si vous la rallumez :

- le nom et le numéro facultatif traversent le serveur chiffrés, sans y être gardés ;
- la position du visiteur sert seulement à vérifier qu'il est devant la porte (elle peut être truquée) ;
- la position de votre porte devient visible par toute personne qui ouvre la page ;
- votre registre doit mentionner cette page.
