# Installer Portier de poche

Comptez une demi-journée. Il faut un ordinateur, un téléphone Android et la serrure déjà posée.

> 🔑 **Ne partagez jamais** : la clé Firebase, les codes Imou, votre code d'inscription, le dossier `signature/` et le
> code de la serrure. Ne les mettez jamais sur GitHub.

Téléchargez d'abord le projet :

```bash
git clone https://github.com/raphou31-rgb/portier-de-poche.git && cd portier-de-poche
```

Activez ensuite le garde-fou, qui refuse d'enregistrer une clé dans l'historique :

```bash
git config core.hooksPath .githooks
```

## 1. Firebase (livre les alertes)

1. Sur https://console.firebase.google.com, créez un projet, sans Google Analytics.
2. Ajoutez une appli **Android** avec le nom de package `fr.cabinet.porte`.
3. Téléchargez `google-services.json` et placez-le dans `appli-android/app/`.
4. Pour l'appli de test, ajoutez une seconde appli Android `fr.cabinet.porte.test`, puis téléchargez de nouveau le
   fichier : il contient les deux.
5. **Paramètres du projet → Comptes de service → Générer une nouvelle clé privée.** Ce fichier est **secret** : il va
   seulement dans Cloudflare, à l'étape 2.

## 2. Serveur (Cloudflare)

1. Sur https://dash.cloudflare.com, créez un **Worker**, puis remplacez son code par `serveur/cloudflare-worker.js`.
2. Créez une base **D1** et reliez-la au Worker sous le nom `DB`. Les tables se créent toutes seules.
3. Dans **Paramètres → Variables et secrets**, ajoutez ces valeurs, de type **Secret** :

   | Nom | Valeur |
   |---|---|
   | `FCM_COMPTE_SERVICE` | Tout le contenu du fichier secret de Firebase |
   | `CODE_INSCRIPTION` | Un code inventé, de 12 caractères ou plus |
   | `IMOU_APP_ID` et `IMOU_APP_SECRET` | Voir l'étape 3 |

4. Ajoutez un **déclencheur Cron** `* * * * *` (rappels et effacement automatique).
5. Vérifiez : `https://VOTRE-SERVEUR/api/version` affiche un numéro de version.

## 3. Sonnette Imou

1. Installez la sonnette avec l'appli **Imou Life**.
2. Créez un compte développeur sur https://open.imoulife.com, avec le même identifiant que dans Imou Life.
3. Dans **My Application**, copiez l'**AppId** et l'**AppSecret** dans Cloudflare.

## 4. Fabriquer l'appli

Il faut Android Studio, qui contient aussi Java. Si le terminal répond qu'il ne trouve pas Java, indiquez-lui celui
d'Android Studio. Sur Mac :

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

Créez d'abord **votre** clé de signature :

```bash
mkdir -p appli-android/signature && keytool -genkeypair -keystore appli-android/signature/cle.jks -alias porte -keyalg RSA -keysize 4096 -validity 10000
```

Créez ensuite `appli-android/signature/signature.properties` :

```text
fichier=cle.jks
alias=porte
motDePasse=VOTRE-MOT-DE-PASSE
```

**Sauvegardez ce dossier ailleurs.** Sans lui, vous ne pourrez plus mettre l'appli à jour sans la désinstaller.

```bash
cd appli-android && ./gradlew testDebugUnitTest assembleRelease
```

L'appli se trouve dans `appli-android/app/build/outputs/apk/release/`. Copiez-la sur le téléphone et ouvrez-la.

Pour essayer sans risque, fabriquez l'appli de test, qui s'installe à côté de la vraie :

```bash
./gradlew assembleEssai
```

Elle se trouve dans `appli-android/app/build/outputs/apk/essai/`. Dans ses réglages avancés, elle sait créer de fausses
arrivées, qui n'ouvrent jamais la porte.

> ⚠️ **Ne couplez pas la serrure avec l'appli de test.** Une fois couplée, elle ouvre la vraie porte, sauf pour une
> fausse arrivée ou pendant le « Mode essai », qui se coupe tout seul après 30 minutes.

## 5. Relier le tout

Dans l'appli : **Réglages → 7 appuis sur la version, tout en bas → Réglages avancés**.

1. **Relier au serveur** : l'adresse du Worker et votre code d'inscription. Puis **Envoyer une alerte de test**.
2. **Brancher la sonnette Imou**. Attendez une minute, puis regardez **Voir les dernières sonneries**.
3. **Coupler la serrure**, à moins de 2 mètres : tapez son code à 6 chiffres, puis appuyez 5 secondes sur son bouton.
4. Facultatif : **Voyant extérieur** (la sonnette sans fil qui prévient le visiteur), pour choisir le SwitchBot.

## 6. Essayer avant de s'en servir

- Sonnez avec le téléphone verrouillé, puis déverrouillé.
- Sonnez deux fois à 10 secondes d'écart.
- Coupez le Bluetooth, puis Internet : sachez ce qui se passe, et comment ouvrir autrement.
- Gardez une clé sur vous.

## Vérifier le serveur après une modification

```bash
node serveur/serveur.test.mjs
```

Les tests n'envoient rien sur Internet. Il faut une version récente de Node.js (avec `node:sqlite`).
