# Sécurité

## Ce qui protège la porte

- Le serveur **ne peut pas ouvrir la porte** : il ne connaît ni la serrure ni ses clés.
- L'ordre part du téléphone couplé, en Bluetooth, à quelques mètres. Les clés de la serrure sont protégées par le
  coffre-fort d'Android et ne sont jamais sauvegardées ailleurs.
- L'ouverture demande le code ou l'empreinte du téléphone, sauf pendant les 5 minutes qui suivent une sonnerie (réglable).
- Le contenu des alertes est chiffré pour chaque téléphone (X25519, HKDF-SHA256, AES-256-GCM).
- Un téléphone ne se relie au serveur qu'avec un code, et le nombre d'essais est limité.

## Limites connues

- Pendant ces 5 minutes, une personne qui tient le téléphone peut ouvrir sans code. **Un voleur peut donc sonner
  lui-même, puis ouvrir avec le téléphone verrouillé.** Pour l'éviter : **Réglages → Sans code quand on vient de
  sonner**, à éteindre. Le code est alors toujours demandé.
- L'icône « Ouvrir la porte » ouvre d'un simple toucher si quelqu'un est arrivé depuis moins de 3 minutes et que le
  téléphone est déverrouillé. Une appli malveillante installée sur ce téléphone pourrait la lancer.
- Une avalanche de requêtes peut épuiser le quota gratuit de Cloudflare : le téléphone ne sonnerait plus.
- Si plusieurs visiteurs se suivent de près, ou si Firebase refuse un envoi, le rappel peut manquer.
- Le signal « entrez » part juste avant l'ordre à la serrure : il peut retentir alors que la porte reste fermée.
- Les avertissements de panne (sonnette hors ligne, batterie faible) partent du lundi au samedi, de 8 h à 19 h, heure de
  Paris.
- Le système dépend d'Internet, d'Imou, de Cloudflare et de Google.
- Aucun audit de sécurité professionnel n'a été fait.

## Téléphone perdu ou volé

1. Dans l'appli Nuki d'un autre téléphone, supprimez l'utilisateur « Portier de poche ». L'appli ne peut plus ouvrir.
2. Dans Cloudflare, supprimez la ligne de ce téléphone (base D1, table `appareils`) et changez `CODE_INSCRIPTION`.

## Signaler un problème

Utilisez **Security → Report a vulnerability** sur la page GitHub du projet, plutôt qu'un message public.
Ne joignez jamais de clé, de code, de numéro de série ni de photo de visiteur.
