// =====================================================================================
//  Alerte « quelqu'un attend à la porte » : le serveur de Portier de poche
//  À coller tel quel dans l'éditeur d'un Worker Cloudflare (voir docs/INSTALLATION.md).
//
//  Sonnette Imou → ce serveur → alerte CHIFFRÉE envoyée par Firebase à l'appli
//  « Portier de poche » → le praticien ouvre la porte avec l'appli (Bluetooth, sur place).
//  (La page de l'affiche, puce NFC et QR code, est éteinte : voir pagePatient.)
//  Le serveur ne peut PAS ouvrir la porte : il ne fait que prévenir.
//
//  Secrets à ranger dans Cloudflare (jamais dans ce fichier) :
//    FCM_COMPTE_SERVICE  contenu du fichier de clé du compte de service Firebase (JSON)
//    CODE_INSCRIPTION    code (12 caractères ou plus) demandé pour relier un téléphone
//    IMOU_APP_ID         (facultatif) sonnette Imou : « AppId » du compte développeur Imou
//    IMOU_APP_SECRET     (facultatif) sonnette Imou : « AppSecret » du même compte
//    POSITION_CABINET    (seulement si pagePatient) position de la porte : « latitude, longitude »
//  Base de données : une base D1 reliée sous le nom DB.
//  Tâche planifiée : Déclencheurs → Cron « * * * * * » (rappels et nettoyage).
// =====================================================================================

// ---------------------------------- RÉGLAGES -----------------------------------------
const CONFIG = {
  // Page de l'affiche (puce NFC, QR code) : éteinte, tout le monde passe par la sonnette.
  // false = la page invite seulement à sonner, et aucune arrivée n'est acceptée. true = tout remarche comme avant,
  // à condition que POSITION_CABINET soit rangée dans Cloudflare (sans elle, la page reste éteinte).
  pagePatient: false,

  // Distance maximale acceptée autour de la porte, en mètres
  rayonMetres: 150,
  // Le téléphone indique sa marge d'erreur (± X m). On l'accepte dans la limite de
  // cette valeur. En « position approximative » (Android et iPhone), le téléphone
  // décale volontairement sa position de 1 à 3 km : 5000 m permet d'accepter ces
  // téléphones. Un téléphone en position PRÉCISE annonce ± 5 à 50 m : il reste refusé
  // dès qu'il est à plus de ~200 m de la porte.
  margeErreurMaxMetres: 5000,

  // Anti-abus (gardé dans la base : valable même si Cloudflare lance plusieurs copies)
  delaiParVisiteurSecondes: 60, // même personne (connexion + motif + nom) qui renvoie dans la minute : pas de 2e alerte
  maxAlertesParConnexion: 3, // personnes différentes sur une même connexion (Wi-Fi, 4G partagée) en 5 minutes
  maxAlertesPar5Minutes: 8, // au total
  maxEssaisInscription: 5, // codes faux par connexion et par 15 minutes
  maxEssaisInscriptionTotal: 20, // codes faux au total par 15 minutes (toutes connexions)
  maxTelephones: 5,

  // Rappel si personne n'a répondu ni ouvert (en minutes ; 0 = jamais)
  rappelMinutes: 2,
  // Rappel après « Plus tard » (en minutes, comptées depuis l'appui sur le bouton)
  rappelPlusTardMinutes: 3,
  // Le téléphone n'a pas confirmé la réception : l'alerte est renvoyée une fois après ce délai (en ms ; 0 = jamais)
  renvoiMs: 10000,
  // « Essai complet » de la sonnette demandé depuis l'appli : le temps de verrouiller le téléphone (en ms)
  essaiDelaiMs: 10000,
  imageVideo: true, // à la sonnerie, la vidéo d'Imou est ouverte quelques secondes : l'appli en tire UNE photo
  imagePauseMs: 2500,
  // Les alertes sont effacées de la base après ce délai (en heures)
  effacementHeures: 12,
};
// -------------------------------------------------------------------------------------

const MOTIFS = {
  rdv: { label: "Rendez-vous", nomObligatoire: true },
  demande: { label: "Demande de RDV", nomObligatoire: true },
  facteur: { label: "Facteur", sansNom: true },
};
const LANGUES = ["fr", "en", "ar", "hi", "ur", "ta", "ro"];
const INFO_CHIFFREMENT = "porte-cabinet/alerte/v1";

// Numéro de cette version du serveur : l'appli prévient si le serveur collé dans Cloudflare est trop vieux.
const VERSION = 45;

const enc = new TextEncoder();

// Position de la porte, lue dans Cloudflare (« 48.8583, 2.2944 ») : jamais écrite dans ce fichier. null = absente ou illisible.
function positionPorte(env) {
  const m = /^\s*(-?\d{1,2}(?:\.\d+)?)\s*[,;]\s*(-?\d{1,3}(?:\.\d+)?)\s*$/.exec(String(env.POSITION_CABINET || ""));
  if (!m) return null;
  const lat = Number(m[1]), lng = Number(m[2]);
  return Math.abs(lat) <= 90 && Math.abs(lng) <= 180 ? { lat, lng } : null;
}

function distanceMetres(lat1, lon1, lat2, lon2) {
  const R = 6371000;
  const rad = (d) => (d * Math.PI) / 180;
  const dLat = rad(lat2 - lat1);
  const dLon = rad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(a));
}

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" },
  });
}

function hex(octets) {
  return Array.prototype.map.call(octets, (b) => b.toString(16).padStart(2, "0")).join("");
}
function hasard(n) {
  const a = new Uint8Array(n);
  crypto.getRandomValues(a);
  return a;
}
function nouvelId() {
  return hex(hasard(16));
}
function b64(octets) {
  let s = "";
  for (const b of octets) s += String.fromCharCode(b);
  return btoa(s);
}
function deB64(texte) {
  const s = atob(String(texte).replace(/-/g, "+").replace(/_/g, "/"));
  return Uint8Array.from(s, (c) => c.charCodeAt(0));
}
function b64url(octets) {
  return b64(octets).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}
async function sha256Hex(texte) {
  return hex(new Uint8Array(await crypto.subtle.digest("SHA-256", enc.encode(texte))));
}
// Comparaison en temps constant (on compare les empreintes, de même longueur)
async function egalSecret(a, b) {
  const x = new Uint8Array(await crypto.subtle.digest("SHA-256", enc.encode(String(a))));
  const y = new Uint8Array(await crypto.subtle.digest("SHA-256", enc.encode(String(b))));
  let d = 0;
  for (let i = 0; i < x.length; i++) d |= x[i] ^ y[i];
  return d === 0;
}
function concat(...parts) {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let i = 0;
  for (const p of parts) { out.set(p, i); i += p.length; }
  return out;
}

// Lecture d'un corps JSON limité en taille : un envoi énorme est abandonné en route, jamais chargé en entier.
async function lireJson(request, max = 2000) {
  try {
    const lecteur = request.body.getReader(), morceaux = [];
    for (let lu = 0; ;) {
      const { done, value } = await lecteur.read();
      if (done) break;
      lu += value.length;
      if (lu > max * 4) { lecteur.cancel().catch(() => {}); return null; } // 4 octets au plus par caractère
      morceaux.push(value);
    }
    const texte = new TextDecoder().decode(concat(...morceaux));
    if (texte.length > max) return null;
    const d = JSON.parse(texte);
    return d && typeof d === "object" && !Array.isArray(d) ? d : null;
  } catch (e) {
    return null;
  }
}

// --------------------------------- BASE DE DONNÉES -----------------------------------
// Une base D1 (Cloudflare → Stockage et bases de données → D1), reliée sous le nom DB.
// Tables créées automatiquement au premier usage :
//  - arrivees  : chaque alerte 12 h (état : attente / vu / ouvert), sans nom ni numéro ;
//  - appareils : téléphones reliés (adresse Firebase, clé PUBLIQUE, empreinte du jeton) ;
//  - abus      : compteurs anti-abus (adresse IP réduite à une empreinte).
const basesPretes = new WeakSet(); // tables vérifiées une fois par base (par démarrage du serveur)
async function base(env) {
  if (!env.DB) return null;
  if (!basesPretes.has(env.DB)) {
    // Un SEUL aller-retour vers la base : ce travail précède la première alerte après une pause du serveur.
    const tables = env.DB.batch([
      "CREATE TABLE IF NOT EXISTS arrivees (id TEXT PRIMARY KEY, t INTEGER NOT NULL, etat TEXT NOT NULL, minutes INTEGER, rappel INTEGER NOT NULL DEFAULT 0, test INTEGER NOT NULL DEFAULT 0)",
      "CREATE TABLE IF NOT EXISTS appareils (id TEXT PRIMARY KEY, token TEXT NOT NULL, cle TEXT NOT NULL, jeton TEXT NOT NULL UNIQUE, nom TEXT, t INTEGER NOT NULL, vu INTEGER)",
      "CREATE TABLE IF NOT EXISTS abus (cle TEXT PRIMARY KEY, t INTEGER NOT NULL, n INTEGER NOT NULL, info TEXT)",
      // Sonnette Imou : journal des messages reçus d'Imou (heure, type, photo oui/non : rien d'autre), 7 jours.
      "CREATE TABLE IF NOT EXISTS sonneries (t INTEGER NOT NULL, timou INTEGER, type TEXT, photo INTEGER NOT NULL DEFAULT 0, issue TEXT)",
      // Réglages gardés par le serveur (accès à Imou : serveur Imou trouvé, jeton d'accès de 3 jours).
      "CREATE TABLE IF NOT EXISTS reglages (cle TEXT PRIMARY KEY, valeur TEXT NOT NULL)",
    ].map((sql) => env.DB.prepare(sql)));
    // Colonne « vu » ajoutée après la mise en service : refusée (sans gravité) par une base qui l'a déjà.
    const colonne = env.DB.prepare("ALTER TABLE appareils ADD COLUMN vu INTEGER").run().catch(() => null);
    // Idem : heure du dernier « Plus tard ».
    const colonne2 = env.DB.prepare("ALTER TABLE arrivees ADD COLUMN plustard INTEGER").run().catch(() => null);
    await tables; await colonne; await colonne2;
    basesPretes.add(env.DB);
  }
  return env.DB;
}

// ------------------------------- CHIFFREMENT ----------------------------------------
// Pour chaque téléphone : clé éphémère X25519, secret partagé, HKDF-SHA256, AES-256-GCM.
// Firebase (Google) ne voit qu'un bloc illisible. Identique à CryptoAlertes.kt (appli).
async function chiffrerPour(clePubTel, type, contenu) {
  const telPub = deB64(clePubTel);
  if (telPub.length !== 32) throw new Error("clé du téléphone invalide");
  const eph = await crypto.subtle.generateKey({ name: "X25519" }, true, ["deriveBits"]);
  const ephPub = new Uint8Array(await crypto.subtle.exportKey("raw", eph.publicKey));
  const pubTel = await crypto.subtle.importKey("raw", telPub, { name: "X25519" }, false, []);
  const secret = new Uint8Array(await crypto.subtle.deriveBits({ name: "X25519", public: pubTel }, eph.privateKey, 256));
  if (secret.every((b) => b === 0)) throw new Error("clé du téléphone invalide");
  const ikm = await crypto.subtle.importKey("raw", secret, "HKDF", false, ["deriveKey"]);
  const cle = await crypto.subtle.deriveKey(
    { name: "HKDF", hash: "SHA-256", salt: concat(ephPub, telPub), info: enc.encode(INFO_CHIFFREMENT) },
    ikm, { name: "AES-GCM", length: 256 }, false, ["encrypt"]
  );
  const nonce = hasard(12);
  const chiffre = new Uint8Array(await crypto.subtle.encrypt(
    { name: "AES-GCM", iv: nonce, additionalData: enc.encode("v1|" + type), tagLength: 128 },
    cle, enc.encode(JSON.stringify(contenu))
  ));
  return { v: "1", type, e: b64(ephPub), n: b64(nonce), c: b64(chiffre) };
}

// ------------------------------------ FIREBASE ---------------------------------------
// Connexion à Firebase avec le compte de service (clé RSA) : jeton d'accès valable 1 h,
// gardé en mémoire et renouvelé 5 minutes avant la fin.
let acces = null; // { jeton, fin, projet }
function compteService(env) {
  try {
    const c = JSON.parse(env.FCM_COMPTE_SERVICE || "");
    if (c.client_email && c.private_key && c.project_id) return c;
  } catch (e) {}
  return null;
}
async function jetonFirebase(env) {
  if (acces && acces.fin > Date.now() + 5 * 60000) return acces;
  const c = compteService(env);
  if (!c) throw new Error("FCM_COMPTE_SERVICE absent ou illisible");
  const der = deB64(c.private_key.replace(/-----[^-]+-----/g, "").replace(/\s+/g, ""));
  const cle = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const maintenant = Math.floor(Date.now() / 1000);
  const tete = b64url(enc.encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const corps = b64url(enc.encode(JSON.stringify({
    iss: c.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token",
    iat: maintenant,
    exp: maintenant + 3600,
  })));
  const signature = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", cle, enc.encode(tete + "." + corps)));
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    signal: AbortSignal.timeout(6000),
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: "grant_type=" + encodeURIComponent("urn:ietf:params:oauth:grant-type:jwt-bearer") +
      "&assertion=" + tete + "." + corps + "." + b64url(signature),
  });
  const d = await r.json().catch(() => ({}));
  if (!r.ok || !d.access_token) throw new Error("connexion à Firebase refusée (" + r.status + ")");
  acces = { jeton: d.access_token, fin: Date.now() + (Number(d.expires_in) || 3600) * 1000, projet: c.project_id };
  return acces;
}

// Envoie un message chiffré à un téléphone. Renvoie "ok", "oublie" (téléphone désinstallé
// ou adresse périmée : il est retiré de la base) ou "echec".
async function envoyerA(env, db, appareil, type, contenu) {
  // 2 essais : une panne d'un instant chez Google ne doit pas faire perdre une sonnerie. Si le 1er message
  // était quand même parti, le téléphone ignore le 2e (même identifiant).
  for (let essai = 1; ; essai++) {
    let raison;
    try {
      const a = await jetonFirebase(env);
      const data = await chiffrerPour(appareil.cle, type, contenu);
      const r = await fetch("https://fcm.googleapis.com/v1/projects/" + encodeURIComponent(a.projet) + "/messages:send", {
        method: "POST",
        signal: AbortSignal.timeout(6000),
        headers: { "content-type": "application/json", authorization: "Bearer " + a.jeton },
        body: JSON.stringify({ message: { token: appareil.token, data, android: { priority: "HIGH", ttl: "900s" } } }),
      });
      if (r.ok) return "ok";
      const texte = await r.text().catch(() => "");
      if (r.status === 401) acces = null;
      // Seul « UNREGISTERED » prouve que l'appli a été désinstallée ; un autre 404 (panne passagère,
      // mauvais réglage) ne doit pas faire oublier le téléphone en silence.
      if (texte.includes("UNREGISTERED")) {
        await db.prepare("DELETE FROM appareils WHERE id = ?").bind(appareil.id).run();
        console.log("téléphone retiré (adresse Firebase périmée)", appareil.nom || appareil.id.slice(0, 6));
        return "oublie";
      }
      raison = "Firebase échec " + r.status + " " + texte.slice(0, 200);
      if (r.status !== 401 && r.status < 500) { console.log(raison); return "echec"; } // réessayer ne changerait rien
    } catch (e) {
      raison = "Firebase injoignable " + String((e && e.message) || e);
    }
    console.log(raison);
    if (essai >= 2) return "echec";
    await new Promise((f) => setTimeout(f, 400));
  }
}

async function envoyerATous(env, db, type, contenu) {
  const { results } = await db.prepare("SELECT id, token, cle, nom FROM appareils").all();
  const issues = await Promise.all((results || []).map((a) => envoyerA(env, db, a, type, contenu)));
  return issues.filter((i) => i === "ok").length;
}

// Pas d'accusé de réception après 10 s : on renvoie UNE fois la même alerte. Le téléphone ignore celle qu'il a déjà.
// Le contenu n'est gardé qu'en mémoire pendant ces 10 s, jamais dans la base.
function renvoyerSiPasRecue(env, db, contenu, ctx) {
  if (!(CONFIG.renvoiMs > 0) || !ctx || !ctx.waitUntil) return;
  ctx.waitUntil((async () => {
    await new Promise((f) => setTimeout(f, CONFIG.renvoiMs));
    const l = await db.prepare("SELECT etat FROM arrivees WHERE id = ?").bind(contenu.id).first();
    if (!l || l.etat !== "attente") return;
    const recus = await envoyerATous(env, db, "alerte", contenu);
    await noterSonnerie(db, Date.now(), null, "renvoi", 0, "pas reçue par le téléphone en " + Math.round(CONFIG.renvoiMs / 1000) + " s · " + (recus ? "renvoyée" : "aucun téléphone joignable"));
  })().catch((e) => console.log("renvoi : plantage", String((e && e.message) || e))));
}

// ----------------------------------- ANTI-ABUS ---------------------------------------
async function lireCompteur(db, cle) {
  return await db.prepare("SELECT t, n, info FROM abus WHERE cle = ?").bind(cle).first();
}
async function ecrireCompteur(db, cle, t, n, info = null) {
  await db.prepare("INSERT INTO abus (cle, t, n, info) VALUES (?, ?, ?, ?) ON CONFLICT(cle) DO UPDATE SET t = excluded.t, n = excluded.n, info = excluded.info")
    .bind(cle, t, n, info).run();
}
// Prend une place sous la limite ([max] par [duree] ms), en UNE seule écriture : des requêtes envoyées toutes en
// même temps ne peuvent pas passer ensemble. false = limite atteinte.
async function reserver(db, cle, duree, max, now) {
  const r = await db.prepare(
    "INSERT INTO abus (cle, t, n) VALUES (?1, ?2, 1) ON CONFLICT(cle) DO UPDATE SET " +
    "n = CASE WHEN abus.t > ?3 THEN abus.n + 1 ELSE 1 END, t = CASE WHEN abus.t > ?3 THEN abus.t ELSE ?2 END " +
    "WHERE abus.t <= ?3 OR abus.n < ?4"
  ).bind(cle, now, now - duree, max).run();
  return r.meta.changes > 0;
}
async function rendrePlace(db, cle) {
  await db.prepare("UPDATE abus SET n = MAX(0, n - 1) WHERE cle = ?").bind(cle).run();
}
// L'adresse IP n'est jamais gardée telle quelle : seulement une empreinte courte.
// Sel SECRET (dérivé du secret Firebase, ou SEL_IP s'il existe) : sans lui, on ne peut pas retrouver
// une adresse IP à partir de son empreinte en essayant toutes les adresses possibles.
async function cleIp(request, env, prefixe, precision = "") {
  const ip = request.headers.get("cf-connecting-ip") || "inconnu";
  const sel = env.SEL_IP || (await sha256Hex("sel-ip|" + String(env.FCM_COMPTE_SERVICE || "")));
  return prefixe + ":" + (await sha256Hex(sel + "|" + ip + (precision ? "|" + precision : ""))).slice(0, 24);
}
// Les requêtes venant d'un autre site (page piégée) sont refusées.
function origineAutorisee(request, url) {
  const o = request.headers.get("origin");
  return !o || o === url.origin;
}

// ------------------------------------ ARRIVÉE ----------------------------------------
async function traiterArrivee(request, env, url, ctx) {
  if (!origineAutorisee(request, url)) return json({ etat: "erreur", code: "origine" }, 403);
  const db = await base(env);
  if (!db || !compteService(env)) {
    console.log("configuration incomplète (DB / FCM_COMPTE_SERVICE)");
    return json({ etat: "erreur", code: "configuration" }, 500);
  }
  const data = await lireJson(request, 1000);
  if (!data) return json({ etat: "erreur" }, 400);

  // 1. Motif et prénom
  const motif = typeof data.motif === "string" && Object.hasOwn(MOTIFS, data.motif) ? MOTIFS[data.motif] : null;
  if (!motif) return json({ etat: "erreur", code: "motif inconnu" }, 400);
  const nom = motif.sansNom
    ? ""
    : String(data.nom || "")
        .replace(/[\u0000-\u001f\u007f-\u009f<>]/g, "") // mêmes règles que l'appli (serveur/messages.json)
        .replace(/\s+/g, " ")
        .trim()
        .slice(0, 60);
  if (motif.nomObligatoire && !nom) return json({ etat: "erreur", code: "nom manquant" }, 400);
  // Numéro de rappel facultatif (uniquement pour une demande de rendez-vous)
  let tel = "";
  if (data.motif === "demande" && data.tel) {
    tel = String(data.tel).replace(/[\s.\-()]/g, "");
    if (!/^\+?[0-9]{8,15}$/.test(tel)) return json({ etat: "erreur", code: "numéro invalide" }, 400);
  }

  // 2. Position
  const porte = positionPorte(env); // jamais vide ici : sans elle, la page est éteinte (voir AIGUILLAGE)
  const lat = Number(data.lat);
  const lng = Number(data.lng);
  if (!Number.isFinite(lat) || !Number.isFinite(lng)) return json({ etat: "position_manquante" });
  const distance = distanceMetres(lat, lng, porte.lat, porte.lng);
  const precision = Number.isFinite(Number(data.acc)) ? Math.max(0, Number(data.acc)) : 0;
  // Accepté si le cercle d'incertitude du téléphone touche la zone autour de la porte.
  // Position approximative (marge ≥ 1 km) : le décalage réel peut dépasser la marge annoncée,
  // on applique donc toute la tolérance.
  const tolerance = precision >= 1000 ? CONFIG.margeErreurMaxMetres : Math.min(precision, CONFIG.margeErreurMaxMetres);
  if (distance - tolerance > CONFIG.rayonMetres) {
    return json({ etat: "trop_loin", distance: Math.round(distance), precision: Math.round(precision) });
  }

  // 3. Anti-abus
  const now = Date.now();
  // Même personne qui renvoie (même connexion, même motif, même nom) pendant que son alerte attend :
  // on lui redonne le suivi, sans refaire sonner. Une AUTRE personne sur la même connexion (couple,
  // parent et enfant, Wi-Fi du voisin) est une nouvelle arrivée.
  const cleDoublon = await cleIp(request, env, "dup", data.motif + "|" + nom.toLowerCase());
  const dernier = await lireCompteur(db, cleDoublon);
  if (dernier && dernier.info && now - dernier.t < CONFIG.delaiParVisiteurSecondes * 1000) {
    const l = await db.prepare("SELECT etat FROM arrivees WHERE id = ?").bind(dernier.info).first();
    if (l && l.etat !== "ouvert") return json({ etat: "ok", doublon: true, id: dernier.info, suivi: true });
  }
  // Une même connexion ne peut pas inventer des dizaines de noms : 3 alertes par 5 minutes.
  const cleCnx = await cleIp(request, env, "ip");
  if (!(await reserver(db, cleCnx, 5 * 60000, CONFIG.maxAlertesParConnexion, now))) return json({ etat: "trop_vite" });

  // 4. Envoi chiffré à chaque téléphone relié
  const id = nouvelId();
  const langue = LANGUES.includes(data.langue) && data.langue !== "fr" ? data.langue : "";
  const contenu = { id, motif: data.motif, nom, tel, langue, t: now };
  // La base ne garde ni nom ni numéro : seulement l'état, pour la page du patient. Écrit AVANT
  // l'envoi : le téléphone peut confirmer la réception (« reçu ») avant même la fin de l'envoi.
  // La limite globale est vérifiée dans la même écriture (voir [reserver]).
  const place = await db.prepare("INSERT INTO arrivees (id, t, etat, test) SELECT ?, ?, 'attente', 0 WHERE (SELECT COUNT(*) FROM arrivees WHERE t > ? AND test = 0) < ?")
    .bind(id, now, now - 5 * 60000, CONFIG.maxAlertesPar5Minutes).run();
  if (!place.meta.changes) { await rendrePlace(db, cleCnx); return json({ etat: "trop_vite" }); }
  const recus = await envoyerATous(env, db, "alerte", contenu);
  if (!recus) {
    await db.prepare("DELETE FROM arrivees WHERE id = ?").bind(id).run();
    await rendrePlace(db, cleCnx);
    console.log("alerte non envoyée : aucun téléphone joignable");
    return json({ etat: "erreur", code: "envoi" }, 502);
  }
  renvoyerSiPasRecue(env, db, contenu, ctx);
  await ecrireCompteur(db, cleDoublon, now, 1, id);
  console.log("alerte envoyée", data.motif, "téléphones :", recus);
  return json({ etat: "ok", id, suivi: true });
}

// La page du patient demande régulièrement où en est son alerte
async function etatAlerte(url, env) {
  const id = url.searchParams.get("id") || "";
  const db = /^[0-9a-f]{32}$/.test(id) ? await base(env) : null;
  if (!db) return json({ etat: "attente" });
  const l = await db.prepare("SELECT etat, minutes FROM arrivees WHERE id = ? AND test = 0").bind(id).first();
  if (!l) return json({ etat: "attente" });
  return json(l.etat === "vu" && l.minutes ? { etat: "vu", minutes: l.minutes } : { etat: l.etat });
}

// ------------------------------- TÉLÉPHONES RELIÉS -----------------------------------
// Relier un téléphone : une seule fois, avec CODE_INSCRIPTION. Il reçoit un jeton secret
// (le serveur n'en garde que l'empreinte) qui l'identifie ensuite.
async function inscrire(request, env) {
  const db = await base(env);
  if (!db || !compteService(env)) return json({ erreur: "configuration" }, 500);
  const code = String(env.CODE_INSCRIPTION || "");
  if (code.length < 12) return json({ erreur: "CODE_INSCRIPTION absent ou trop court (12 caractères minimum)" }, 500);
  const now = Date.now();
  // Seuls les codes FAUX comptent : un compteur par connexion (un inconnu ne peut pas bloquer
  // l'inscription des autres) et un compteur global plus large (contre les essais en masse).
  const cleCnx = await cleIp(request, env, "inscription");
  // La place est prise AVANT de comparer le code (des essais simultanés comptent tous), et rendue s'il est bon.
  const d = await lireJson(request, 6000);
  if (!d) return json({ erreur: "requête illisible" }, 400);
  const trop = () => json({ erreur: "trop d'essais, réessayez dans 15 minutes" }, 429);
  if (!(await reserver(db, cleCnx, 15 * 60000, CONFIG.maxEssaisInscription, now))) return trop();
  if (!(await reserver(db, "inscription", 15 * 60000, CONFIG.maxEssaisInscriptionTotal, now))) { await rendrePlace(db, cleCnx); return trop(); }
  if (!(await egalSecret(d.code || "", code))) return json({ erreur: "code refusé" }, 403);
  await rendrePlace(db, cleCnx);
  await rendrePlace(db, "inscription");
  const token = String(d.token || "");
  if (!/^[A-Za-z0-9_:\-]{20,4096}$/.test(token)) return json({ erreur: "adresse Firebase invalide" }, 400);
  let cle;
  try { cle = deB64(d.cle || ""); } catch (e) { cle = null; }
  if (!cle || cle.length !== 32) return json({ erreur: "clé invalide" }, 400);
  const nom = String(d.nom || "").replace(/[\u0000-\u001f\u007f<>]/g, "").trim().slice(0, 40);

  // Le même téléphone qui se relie de nouveau remplace son ancienne inscription
  await db.prepare("DELETE FROM appareils WHERE token = ?").bind(token).run();
  const total = await db.prepare("SELECT COUNT(*) AS n FROM appareils").first();
  if (total && total.n >= CONFIG.maxTelephones) return json({ erreur: "trop de téléphones reliés (" + CONFIG.maxTelephones + " max)" }, 409);
  const jeton = b64url(hasard(32));
  await db.prepare("INSERT INTO appareils (id, token, cle, jeton, nom, t) VALUES (?, ?, ?, ?, ?, ?)")
    .bind(nouvelId(), token, b64(cle), await sha256Hex(jeton), nom, now).run();
  await ecrireCompteur(db, cleCnx, now, 0); // code correct : compteur de cette connexion remis à zéro
  console.log("téléphone relié", nom);
  return json({ jeton });
}

async function appareilAppelant(request, db) {
  const m = /^Bearer ([A-Za-z0-9_-]{20,100})$/.exec(request.headers.get("authorization") || "");
  if (!m) return null;
  return await db.prepare("SELECT id, token, cle, nom FROM appareils WHERE jeton = ?").bind(await sha256Hex(m[1])).first();
}

function idsValides(liste) {
  if (!Array.isArray(liste) || liste.length > 20) return null;
  const ids = liste.map(String).filter((i) => /^[0-9a-f]{32}$/.test(i));
  return ids.length === liste.length ? ids : null;
}

async function routeAppli(chemin, request, env, ctx) {
  const db = await base(env);
  if (!db) return json({ erreur: "configuration" }, 500);
  const appareil = await appareilAppelant(request, db);
  if (!appareil) return json({ erreur: "téléphone non reconnu" }, 401);
  const d = (await lireJson(request, 6000)) || {};
  const limite = Date.now() - CONFIG.effacementHeures * 3600000;

  if (chemin === "/api/appareil/token") {
    const token = String(d.token || "");
    if (!/^[A-Za-z0-9_:\-]{20,4096}$/.test(token)) return json({ erreur: "adresse Firebase invalide" }, 400);
    await db.prepare("UPDATE appareils SET token = ?, vu = ? WHERE id = ?").bind(token, Date.now(), appareil.id).run();
    return json({ ok: true });
  }
  if (chemin === "/api/appareil/supprimer") {
    await db.prepare("DELETE FROM appareils WHERE id = ?").bind(appareil.id).run();
    console.log("téléphone délié", appareil.nom);
    return json({ ok: true });
  }
  if (chemin === "/api/app/ouvert") {
    const ids = idsValides(d.ids);
    if (!ids) return json({ erreur: "identifiants invalides" }, 400);
    for (const id of ids) {
      await db.prepare("UPDATE arrivees SET etat = 'ouvert' WHERE id = ? AND t > ?").bind(id, limite).run();
    }
    return json({ ok: true });
  }
  if (chemin === "/api/app/ratee") {
    // Correction : la page est passée au vert dès que la serrure a ACCEPTÉ l'ordre, mais la serrure
    // n'a pas confirmé l'ouverture. La personne repasse en attente (deuxième sonnerie comprise) et
    // sa page affiche aussitôt « Si la porte s'est refermée, merci de sonner ».
    const ids = idsValides(d.ids);
    if (!ids) return json({ erreur: "identifiants invalides" }, 400);
    for (const id of ids) {
      await db.prepare("UPDATE arrivees SET etat = 'recu', minutes = NULL WHERE id = ? AND etat = 'ouvert' AND t > ?").bind(id, limite).run();
    }
    return json({ ok: true });
  }
  if (chemin === "/api/app/recu") {
    // L'alerte est arrivée sur le téléphone : la page du patient affiche « Message bien reçu ».
    const ids = idsValides([d.id]);
    if (!ids) return json({ erreur: "identifiant invalide" }, 400);
    await db.prepare("UPDATE arrivees SET etat = 'recu' WHERE id = ? AND etat = 'attente' AND t > ?").bind(ids[0], limite).run();
    return json({ ok: true });
  }
  if (chemin === "/api/app/consultation") {
    // « Plus tard » sur le téléphone du praticien : la page du patient affiche « Merci de patienter :
    // le praticien est en consultation ». La personne reste dans la liste, et ça resonne 3 min après l'appui
    // (à chaque « Plus tard »). Sauf simple passage devant la sonnette (rappel = 2 : Imou n'a pas confirmé d'appel).
    const ids = idsValides([d.id]);
    if (!ids) return json({ erreur: "identifiant invalide" }, 400);
    await db.prepare("UPDATE arrivees SET etat = 'consultation', minutes = NULL, plustard = ?, rappel = CASE WHEN rappel = 2 THEN 2 ELSE 0 END WHERE id = ? AND etat IN ('attente', 'recu', 'vu', 'consultation') AND t > ?")
      .bind(Date.now(), ids[0], limite).run();
    return json({ ok: true });
  }
  if (chemin === "/api/app/reponse") {
    const ids = idsValides([d.id]);
    const minutes = Number(d.minutes);
    if (!ids || !Number.isInteger(minutes) || minutes < 1 || minutes > 30) return json({ erreur: "réponse invalide" }, 400);
    await db.prepare("UPDATE arrivees SET etat = 'vu', minutes = ? WHERE id = ? AND etat IN ('attente', 'recu', 'consultation') AND t > ?")
      .bind(minutes, ids[0], limite).run();
    return json({ ok: true });
  }
  if (chemin === "/api/app/imou") return await routeImou(d, new URL(request.url), env, db, ctx, appareil);
  if (chemin === "/api/app/test") {
    // Alerte de TEST : envoyée seulement au téléphone qui la demande, marquée « test » (jamais
    // comptée comme une vraie arrivée).
    const id = nouvelId();
    const now = Date.now();
    // Ligne écrite AVANT l'envoi, comme pour une vraie arrivée : l'accusé « reçu » du téléphone
    // peut arriver très vite et doit trouver sa ligne.
    await db.prepare("INSERT INTO arrivees (id, t, etat, test) VALUES (?, ?, 'attente', 1)").bind(id, now).run();
    const issue = await envoyerA(env, db, appareil, "test", { id, motif: "rdv", nom: "Test du serveur", tel: "", langue: "", t: now });
    return issue === "ok" ? json({ ok: true }) : json({ erreur: "Firebase n'a pas accepté le message" }, 502);
  }
  return json({ erreur: "inconnu" }, 404);
}

// ------------------------------- SONNETTE IMOU ---------------------------------------
// Quelqu'un appuie sur la sonnette Imou → le cloud Imou envoie un message à une adresse SECRÈTE
// de ce serveur (/api/imou/<clé>) → alerte chiffrée « 🔔 On sonne à la porte » vers le téléphone,
// exactement comme une arrivée par l'affiche (même écran, même « Faire entrer », même rappel).
// Comme pour les patients, un message d'Imou ne peut PAS ouvrir la porte : il ne fait que prévenir.
// Imou ne signe pas ses messages : l'adresse est secrète (tirée de IMOU_APP_SECRET), et le pire qu'un
// inconnu qui la devinerait puisse faire est de faire sonner le téléphone (au plus une fois par 20 s).
// Documentation officielle : open.imoulife.com (setMessageCallback, call.session.called, signature).
const IMOU_HOTES = ["openapi-fk.easy4ip.com", "openapi-sg.easy4ip.com", "openapi-or.easy4ip.com"]; // Europe (Francfort) d'abord
const IMOU_DOUBLON_MS = 20000; // un même appui peut arriver par deux canaux (capabilityEvent et alarm)
const IMOU_SANS_REPONSE = "call.session.refused"; // fin d'un appel que personne n'a pris (30 s après l'appui)
const IMOU_APPEL_MS = 30000; // durée d'un appel sans réponse : l'appui a donc eu lieu 30 s avant la fin d'appel
const IMOU_MEME_APPUI_MS = 5000; // à moins de 5 s d'un appui déjà sonné, c'est le même
const IMOU_RENDORMIE_MS = 5000; // rendormie puis réveillée : nouvel appui, même 15 s après le précédent
const IMOU_REVEIL_MS = 60000; // un réveil ne refait pas sonner dans la minute (la fin d'appel reste un filet)
const IMOU_CONFIRMATION_MS = 90000; // réveil sans aucun message d'appel après ce délai : sans doute un simple passage
const IMOU_REVEILS_MAX = 4; // réveils par 5 min au plus : des passages ne doivent pas épuiser les alertes des patients
const IMOU_PHOTO_MS = 45000; // photos en direct : seulement juste après une sonnerie
const IMOU_VUE_PHOTO_MS = 20000; // le contrôle de la sonnette peut la réveiller : ce réveil n'est pas un visiteur
const IMOU_VUE_VIDEO_MS = 60000; // idem pour la vidéo
const IMOU_TROP_VIEUX_MS = 120000; // réveil annoncé très en retard par Imou : la personne n'est plus là

// Espaces ou retour à la ligne copiés par erreur avec l'AppId ou l'AppSecret : retirés.
function imouId(env) { return String(env.IMOU_APP_ID || "").trim(); }
function imouSecret(env) { return String(env.IMOU_APP_SECRET || "").trim(); }
function imouConfigure(env) {
  return imouId(env).length > 0 && imouSecret(env).length > 0;
}
async function cleImou(env) {
  return (await sha256Hex("imou-push|" + imouSecret(env))).slice(0, 32);
}
// Signature officielle Imou : Base64(HMAC-SHA256("time:…,nonce:…,appSecret:…", hex(SHA-256(appSecret)))).
async function signeImou(secret, time, nonce) {
  const motDePasse = await sha256Hex(secret);
  const k = await crypto.subtle.importKey("raw", enc.encode(motDePasse), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return b64(new Uint8Array(await crypto.subtle.sign("HMAC", k, enc.encode("time:" + time + ",nonce:" + nonce + ",appSecret:" + secret))));
}
async function appelImou(env, hote, methode, params, delaiMs = 8000) {
  const time = Math.floor(Date.now() / 1000);
  const nonce = crypto.randomUUID();
  const r = await fetch("https://" + hote + "/openapi/" + methode, {
    method: "POST",
    signal: AbortSignal.timeout(delaiMs), // Imou qui traîne ne bloque jamais le serveur
    headers: { "content-type": "application/json" },
    body: JSON.stringify({
      system: { ver: "1.0", appId: imouId(env), sign: await signeImou(imouSecret(env), time, nonce), time, nonce },
      params, id: nouvelId(),
    }),
  });
  const d = await r.json().catch(() => ({}));
  const res = d && d.result ? d.result : {};
  return { ok: r.ok && String(res.code) === "0", code: String(res.code ?? r.status), msg: String(res.msg || ""), data: res.data || {} };
}
// Jeton d'accès Imou (valable 3 jours), gardé dans la base. Cherche aussi le bon serveur Imou (Europe d'abord).
async function jetonImou(env, db, renouveler = false) {
  const l = await db.prepare("SELECT valeur FROM reglages WHERE cle = 'imou'").first();
  let m = {};
  try { m = l ? JSON.parse(l.valeur) : {}; } catch (_) { m = {}; }
  if (!renouveler && m.jeton && m.fin > Date.now() + 3600000 && m.appId === imouId(env)) return m;
  const hotes = m.hote ? [m.hote, ...IMOU_HOTES.filter((h) => h !== m.hote)] : IMOU_HOTES;
  let derniere = "";
  for (const hote of hotes) {
    let r;
    try { r = await appelImou(env, hote, "accessToken", {}); } catch (e) { derniere = hote + " injoignable"; continue; }
    if (r.ok && r.data.accessToken) {
      const n = { hote, jeton: String(r.data.accessToken), fin: Date.now() + (Number(r.data.expireTime) || 259200) * 1000, appId: imouId(env) };
      await db.prepare("INSERT INTO reglages (cle, valeur) VALUES ('imou', ?) ON CONFLICT(cle) DO UPDATE SET valeur = excluded.valeur").bind(JSON.stringify(n)).run();
      return n;
    }
    derniere = "Imou a refusé (" + r.code + (r.msg ? " : " + r.msg : "") + ")";
  }
  throw new Error(derniere || "Imou injoignable");
}

// Est-ce un APPUI sur la sonnette ? (pas un mouvement, pas une ouverture de porte d'interphone)
function typeImou(d) {
  const t = String(d.msgType || d.type || d.alarmType || (d.data && d.data.type) || "");
  return (t === "iotEvent" && d.content ? "iotEvent " + d.content.event : t).slice(0, 40);
}
// ESSAI de la sonnette : aperçu des messages NON reconnus, pour savoir ce qu'Imou envoie quand on
// appuie. Sans numéro d'appareil, nom, jeton ni adresse de photo ; effacé avec le journal (7 jours).
const IMOU_CHAMPS_RETIRES = new Set(["deviceId", "did", "productId", "pid", "alarmId", "id", "appId", "token", "callId", "cid", "dname", "cname", "remark", "userId"]);
function apercuImou(d) {
  const texte = JSON.stringify(d, (k, v) => IMOU_CHAMPS_RETIRES.has(k) ? undefined
    : typeof v === "string" && /^https?:/.test(v) ? "<adresse>" : v) || "";
  // Les noms des réglages d'abord : le contenu est souvent trop long pour tenir en entier.
  const noms = d.properties && typeof d.properties === "object" ? "[" + Object.keys(d.properties).join(", ").slice(0, 500) + "] " : "";
  return noms + texte.slice(0, 400);
}
function estSonnerieImou(d) {
  const types = [d.msgType, d.type, d.alarmType, d.data && d.data.type].map((t) => String(t || ""));
  if (types.includes("call.session.called")) return String((d.outputData && d.outputData.modeType) || "") !== "4"; // 4 = ouverture de porte
  // Constaté lors des essais sur la Doorbell 3 : « called » n'arrive pas ; « refused » arrive 30 s après
  // le réveil de la sonnette, avec la photo. Il prouve qu'on a sonné et que personne n'a décroché.
  if (types.includes(IMOU_SANS_REPONSE)) return String((d.outputData && d.outputData.modeType) || "") !== "4";
  return types.includes("callBellEvent") || types.includes("callEvent");
}
async function recevoirImou(request, env, url, ctx) {
  if (!imouConfigure(env)) return json({ erreur: "inconnu" }, 404);
  const fournie = url.pathname.slice("/api/imou/".length);
  if (!(await egalSecret(fournie, await cleImou(env)))) return json({ erreur: "inconnu" }, 404);
  // Imou vérifie l'adresse avant de l'accepter : il faut toujours répondre 200, même à un message ignoré.
  if (request.method !== "POST") return json({ ok: true });
  const db = await base(env);
  if (!db) return json({ ok: true });
  const d = (await lireJson(request, 20000)) || {};
  const now = Date.now();
  const sonnerie = estSonnerieImou(d);
  const timou = Number(d.time) > 1e9 ? Number(d.time) * 1000 : null;
  let issue = "ignoré · " + apercuImou(d);
  if (sonnerie) {
    try { issue = await alerteSonnette(env, db, now, { finAppel: typeImou(d) === IMOU_SANS_REPONSE, timou, ctx }); } catch (e) { issue = "erreur"; console.log("sonnette : plantage", String((e && e.message) || e)); }
  } else if (estReveilImou(d) && timou && now - timou > IMOU_TROP_VIEUX_MS) {
    issue = "réveil · trop vieux (" + Math.round((now - timou) / 1000) + " s), ignoré";
  } else if (estReveilImou(d)) {
    try { issue = await reveilSonnette(env, db, d, now, ctx); } catch (e) { issue = "réveil · erreur"; console.log("sonnette : plantage", String((e && e.message) || e)); }
  }
  if (typeImou(d).startsWith("call.session.") && (sonnerie || typeImou(d) !== IMOU_SANS_REPONSE) && String((d.outputData && d.outputData.modeType) || "") !== "4") await confirmerAppel(db, d, now);
  await noterSonnerie(db, now, timou, typeImou(d) || "?", 0, issue);
  if (estReveilImou(d)) await noterBatterie(db, d, now);
  if (estEndormieImou(d)) await marquerEndormie(db, now);
  if (CONFIG.imageVideo && (issue === "réveil · envoyée" || issue === IMOU_RATTRAPE)) {
    const image = ouvrirVue(env, db, now).catch((e) => console.log("image : plantage", String((e && e.name) || e)));
    if (ctx && ctx.waitUntil) ctx.waitUntil(image); else await image;
  }
  console.log("Imou :", typeImou(d) || "?", "→", issue);
  return json({ ok: true });
}

// La sonnette est sur batterie : elle dort, et un appui la réveille. Son état de batterie n'est envoyé
// qu'au réveil (pas à l'endormissement). C'est le seul message d'Imou qui arrive TOUT DE SUITE à l'appui
// (constaté lors des essais : ni « appel entrant », ni trace dans l'historique avant la fin de l'appel).
function estReveilImou(d) {
  return typeImou(d) === "device.property.report" && !!d.deviceId && !!d.properties && "power.battery.info" in d.properties;
}
// La sonnette annonce aussi qu'elle se rendort. Le réveil suivant est donc un nouvel appui : constaté lors des essais,
// deux appuis à 56 s d'écart, et le second ne sonnait qu'à la fin de l'appel, 30 s trop tard.
function estEndormieImou(d) {
  return typeImou(d) === "device.property.report" && !!d.properties && Number(d.properties["power.sleep.status"]) === 1;
}
async function marquerEndormie(db, now) {
  await db.prepare("INSERT INTO abus (cle, t, n) VALUES ('sonnette-endormie', ?, 1) ON CONFLICT(cle) DO UPDATE SET t = excluded.t").bind(now).run();
}
async function lireReglage(db, cle) {
  const l = await db.prepare("SELECT valeur FROM reglages WHERE cle = ?").bind(cle).first();
  try { return l ? JSON.parse(l.valeur) : null; } catch (_) { return null; }
}
async function ecrireReglage(db, cle, valeur) {
  await db.prepare("INSERT INTO reglages (cle, valeur) VALUES (?, ?) ON CONFLICT(cle) DO UPDATE SET valeur = excluded.valeur").bind(cle, JSON.stringify(valeur)).run();
}
async function noterSonnerie(db, t, timou, type, photo, issue) {
  await db.prepare("INSERT INTO sonneries (t, timou, type, photo, issue) VALUES (?, ?, ?, ?, ?)").bind(t, timou, type, photo, issue).run();
}

// Réveil → on sonne tout de suite, sans photo (l'appli la demande ensuite, voir photoSonnette).
// « Provisoire » tant qu'Imou n'a pas confirmé un appel : pas de 2e sonnerie pour un simple passage.
async function reveilSonnette(env, db, d, now, ctx) {
  const prechauffe = jetonFirebase(env).catch(() => null); // l'accès à Firebase se prépare pendant les lectures
  const [coupe, connue, regarde] = await Promise.all([
    lireReglage(db, "imou-reveil-coupe"), lireReglage(db, "imou-sonnette"),
    db.prepare("SELECT t FROM abus WHERE cle = 'sonnette-regardee' AND t > ?").bind(now).first(),
  ]);
  await prechauffe;
  if (coupe === true) return "réveil · ignoré (réglage coupé)";
  // Un compte Imou peut avoir plusieurs appareils : dès qu'un appel a montré lequel est la sonnette, les autres ne comptent plus.
  if (connue && connue.sure && connue.deviceId !== String(d.deviceId)) return "réveil · autre appareil, ignoré";
  // L'appli regarde la sonnette (photo, vidéo) : c'est elle qui la réveille, pas un visiteur.
  if (regarde) return "réveil · ignoré (photo ou vidéo demandée par l'appli)";
  if (!connue || !connue.sure) await ecrireReglage(db, "imou-sonnette", { deviceId: String(d.deviceId), channelId: String(d.channelId || "0"), sure: false });
  return "réveil · " + await alerteSonnette(env, db, now, { reveil: true, ctx });
}
// Un message d'appel (pris, refusé, sans réponse…) prouve que c'est bien la sonnette, et qu'on a appuyé.
async function confirmerAppel(db, d, now) {
  if (d.deviceId) await ecrireReglage(db, "imou-sonnette", { deviceId: String(d.deviceId), channelId: String(d.channelId || "0"), sure: true });
  const r = await lireReglage(db, "imou-reveil");
  if (!r || now - r.t > IMOU_CONFIRMATION_MS) return;
  await db.prepare("UPDATE arrivees SET rappel = 0 WHERE id = ?").bind(r.id).run(); // vraie personne : 2e sonnerie permise
  await db.prepare("DELETE FROM reglages WHERE cle = 'imou-reveil'").run();
}
// L'appli affiche l'alerte : adresse de la vidéo ouverte pour CETTE sonnerie (elle en tire une photo). Rien d'autre n'est
// demandé à la sonnette : elle refuse la capture directe (19999), et la photo qu'Imou annonce à la fin de l'appel
// n'est jamais déposée (404 à chaque fois, constaté lors des essais).
async function photoSonnette(db) {
  const sonnerie = await db.prepare("SELECT MAX(t) AS t FROM abus WHERE cle IN ('sonnette', 'sonnette-essai') AND t > ?").bind(Date.now() - IMOU_PHOTO_MS).first();
  if (!sonnerie || !sonnerie.t) return json({ erreur: "personne n'a sonné à l'instant" }, 409);
  const v = await lireReglage(db, "imou-vue");
  if (!v || v.t < sonnerie.t - 3000) return json({ erreur: "pas de vidéo pour cette sonnerie" }, 502);
  // video : petite qualité, par morceaux (la voie éprouvée) ; hd : la même en grand.
  return v.hls ? json({ ok: true, video: v.hls, hd: v.hd || "" }) : json({ erreur: "Imou ouvre la vidéo" }, 502);
}
// Jusqu'à l'instant [fin], un réveil de la sonnette vient de l'appli. Court après une photo : le visiteur
// suivant ne doit pas attendre la fin d'appel (30 s) pour faire sonner.
async function marquerRegardee(db, fin) {
  await db.prepare("INSERT INTO abus (cle, t, n) VALUES ('sonnette-regardee', ?, 1) ON CONFLICT(cle) DO UPDATE SET t = MAX(abus.t, excluded.t)").bind(fin).run();
}

// Deux visiteurs rapprochés : le second appuie alors que la sonnette est encore éveillée par le premier. Aucun réveil
// n'est donc annoncé ; la seule trace attendue est une fin d'appel, 30 s après SON appui. Elle était prise pour la fin du
// premier appel (constaté lors des essais : le second visiteur ne sonnait jamais). On compare donc l'heure des appuis.
const IMOU_RATTRAPE = "envoyée (appui sans réveil)";
async function alerteSonnette(env, db, now, { finAppel = false, reveil = false, timou = null, ctx = null } = {}) {
  if (!compteService(env)) return "configuration";
  // Heure de l'appui ; celle d'Imou si elle est plausible (son message peut arriver en retard).
  const appui = finAppel ? (timou && Math.abs(now - timou) < 60000 ? timou : now) - IMOU_APPEL_MS : now;
  if (finAppel) {
    const deja = await db.prepare("SELECT t FROM abus WHERE cle = 'sonnette-appui' AND t >= ?").bind(appui - IMOU_MEME_APPUI_MS).first();
    if (deja) return "doublon (fin d'appel)";
  }
  // La limite AVANT de noter la sonnerie : sinon un réveil refusé ici ferait aussi taire la fin d'appel
  // (« doublon »), et une vraie personne ne sonnerait jamais.
  // Seules les sonneries comptent ici : de fausses arrivées envoyées par la page ne doivent jamais rendre la sonnette muette.
  const recents = await db.prepare("SELECT COUNT(*) AS n FROM sonneries WHERE t > ? AND issue IN ('envoyée', 'réveil · envoyée', ?)").bind(now - 5 * 60000, IMOU_RATTRAPE).first();
  if (recents && recents.n >= (reveil ? IMOU_REVEILS_MAX : CONFIG.maxAlertesPar5Minutes)) return "trop d'alertes";
  // Rendormie depuis la dernière sonnerie : ce réveil est un nouvel appui.
  const rendormie = reveil && await db.prepare("SELECT 1 AS x FROM abus e JOIN abus s ON s.cle = 'sonnette' WHERE e.cle = 'sonnette-endormie' AND e.t > s.t").first();
  // Un seul appui = une seule alerte, même si Imou l'envoie deux fois (écriture atomique).
  const noter = (cle, t, avant) => db.prepare(
    "INSERT INTO abus (cle, t, n) VALUES (?, ?, 1) ON CONFLICT(cle) DO UPDATE SET t = excluded.t, n = 1 WHERE abus.t < ?"
  ).bind(cle, t, avant).run();
  const r = finAppel ? await noter("sonnette-appui", appui, appui - IMOU_MEME_APPUI_MS)
    : await noter("sonnette", now, now - (rendormie ? IMOU_RENDORMIE_MS : reveil ? IMOU_REVEIL_MS : IMOU_DOUBLON_MS));
  if (!r || !r.meta || !r.meta.changes) return "doublon";
  // Panne au milieu (base de données…) : l'appui est oublié, sinon la fin d'appel, 30 s après, passerait pour un doublon
  // et cette personne ne sonnerait jamais.
  try {
    await noter(finAppel ? "sonnette" : "sonnette-appui", now, now);
    return await envoyerSonnerie(env, db, now, { finAppel, reveil, ctx });
  } catch (e) {
    await oublierAppui(db).catch((e2) => console.log("sonnette : appui pas oublié", String((e2 && e2.message) || e2)));
    throw e;
  }
}
async function oublierAppui(db) {
  await db.prepare("DELETE FROM abus WHERE cle IN ('sonnette', 'sonnette-appui')").run();
}
async function envoyerSonnerie(env, db, now, { finAppel, reveil, ctx }) {
  const id = nouvelId();
  // Réveil pas encore confirmé : rappel = 2, donc pas de 2e sonnerie (confirmerAppel la permet ensuite).
  await Promise.all([
    db.prepare("INSERT INTO arrivees (id, t, etat, rappel, test) VALUES (?, ?, 'attente', ?, 0)").bind(id, now, reveil ? 2 : 0).run(),
    reveil ? ecrireReglage(db, "imou-reveil", { id, t: now }) : null,
  ]);
  const contenu = { id, motif: "sonnette", nom: "", tel: "", langue: "", t: now };
  const recus = await envoyerATous(env, db, "alerte", contenu);
  if (!recus) {
    await db.prepare("DELETE FROM arrivees WHERE id = ?").bind(id).run();
    // Rien n'a sonné : la fin d'appel (30 s après) doit pouvoir réessayer.
    await oublierAppui(db);
    if (reveil) await db.prepare("DELETE FROM reglages WHERE cle = 'imou-reveil'").run();
    return "aucun téléphone joignable";
  }
  renvoyerSiPasRecue(env, db, contenu, ctx);
  return finAppel ? IMOU_RATTRAPE : "envoyée";
}

// « Essai complet » demandé depuis l'appli : le même chemin qu'un vrai appui (serveur, Firebase, sonnerie, écran,
// écran d'appel), sans appuyer ni photo. Envoyé seulement au téléphone qui le demande ; n'ouvre rien.
async function essaiSonnette(env, db, appareil) {
  await new Promise((f) => setTimeout(f, CONFIG.essaiDelaiMs));
  const id = nouvelId(), now = Date.now();
  // Clé à part : un essai ne fait jamais taire un vrai appui.
  await ecrireCompteur(db, "sonnette-essai", now, 1);
  await db.prepare("INSERT INTO arrivees (id, t, etat, test) VALUES (?, ?, 'attente', 1)").bind(id, now).run();
  const issue = await envoyerA(env, db, appareil, "test", { id, motif: "sonnette", nom: "", tel: "", langue: "", t: now });
  await noterSonnerie(db, now, null, "essai complet", 0, issue === "ok" ? "envoyé" : "Firebase a refusé (" + issue + ")");
}

// LA PHOTO DU VISITEUR. La sonnette refuse la capture directe (19999) et Imou ne dépose jamais la photo qu'il annonce.
// Mais elle accepte la vidéo (constaté lors des essais) : on l'ouvre à la sonnerie, l'appli en tire UNE image, et on coupe
// aussitôt (crédit gratuit d'Imou, batterie, vie privée). Jamais d'adresse ni de numéro de série au journal.
// [essai] : personne n'a appuyé, il faut d'abord réveiller la sonnette. [duree] : Cloudflare coupe tout après 30 s.
async function ouvrirVue(env, db, t, { essai = false, duree = 24000 } = {}) {
  const debut = Date.now(), notes = [];
  const s = () => Math.round((Date.now() - debut) / 1000) + " s";
  const pause = () => new Promise((f) => setTimeout(f, CONFIG.imagePauseMs));
  let direct = "", prise = false;
  try {
    const connue = await lireReglage(db, "imou-sonnette");
    if (!connue) throw new Error("sonnette pas encore reconnue");
    await ecrireReglage(db, "imou-vue", { t, hls: "" });
    const acces = await jetonImou(env, db);
    const p = { token: acces.jeton, deviceId: connue.deviceId, channelId: connue.channelId || "0" };
    if (essai) {
      await marquerRegardee(db, debut + 30000); // ce réveil-là n'est pas un visiteur
      const r = await appelImou(env, acces.hote, "wakeUpDevice", { token: p.token, deviceId: p.deviceId }, 5000).catch(() => ({ code: "muet" }));
      notes.push("réveil " + r.code);
    }
    let flux = [];
    for (let i = 0; i < 4 && Date.now() - debut < duree / 2; i++) {
      if (i) await pause();
      const r = await appelImou(env, acces.hote, "bindDeviceLive", { ...p, streamId: 1 }, 6000).catch(() => ({ code: "muet", data: {} }));
      notes.push("vidéo " + r.code + " (" + s() + ")");
      if (r.ok) { flux = Array.isArray(r.data.streams) ? r.data.streams : []; direct = String(r.data.liveToken || ""); }
      if ((r.ok || r.code === "LV1001") && !flux.some((f) => /^https:/.test(String(f.hls || "")))) {
        const a = await appelImou(env, acces.hote, "getLiveStreamInfo", p, 5000).catch(() => ({ code: "muet", data: {} }));
        if (Array.isArray(a.data.streams)) { flux = a.data.streams; direct = direct || String((flux[0] || {}).liveToken || ""); }
      }
      if (r.ok || r.code === "LV1001") break;
    }
    if (direct) await ecrireReglage(db, "imou-direct", { t: debut, liveToken: direct }); // filet : la tâche de chaque minute coupe si besoin
    const sures = flux.filter((f) => adresseSure(f.hls));
    const hd = String((sures.find((f) => Number(f.streamId) === 0 && f.streamId != null) || {}).hls || "");
    const hls = String((sures.find((f) => String(f.hls) !== hd) || {}).hls || "") || hd;
    if (hls) {
      await ecrireReglage(db, "imou-vue", { t, hls, hd });
      while (Date.now() - debut < duree) { // l'appli prévient dès qu'elle a son image (photo-finie)
        await pause();
        const v = await lireReglage(db, "imou-vue");
        if (!v || v.t !== t) { prise = true; break; }
      }
    } else notes.push("pas d'adresse sécurisée");
  } catch (e) { notes.push(String((e && e.message) || e).slice(0, 80)); }
  const v = await lireReglage(db, "imou-vue");
  if (v && v.t === t) await db.prepare("DELETE FROM reglages WHERE cle = 'imou-vue'").run();
  const reste = await lireReglage(db, "imou-direct");
  if (!prise && reste && reste.t === debut) notes.push("coupée " + await couperDirect(env, db, reste));
  await noterSonnerie(db, Date.now(), null, "image vidéo", prise ? 1 : 0, (prise ? "image prise" : "pas d'image") + " · " + notes.join(" · ") + " · fini " + s());
}
const adresseSure = (u) => /^https:\/\/[^\s<>"]+$/.test(String(u || "")) && String(u).length < 1500;
// L'appli a son image : on coupe tout de suite.
async function photoFinie(env, db) {
  await db.prepare("DELETE FROM reglages WHERE cle = 'imou-vue'").run();
  const d = await lireReglage(db, "imou-direct");
  if (d) await couperDirect(env, db, d);
  return json({ ok: true });
}
// Coupe tout ce qui a été ouvert. Ce qui n'a pas pu l'être est réessayé par la tâche de chaque minute.
async function couperDirect(env, db, d) {
  try {
    const acces = await jetonImou(env, db);
    const r = await appelImou(env, acces.hote, "unbindLive", { token: acces.jeton, liveToken: d.liveToken }, 5000);
    if (r.ok || r.code === "LV1002") await db.prepare("DELETE FROM reglages WHERE cle = 'imou-direct'").run();
    return r.code;
  } catch (e) { return "muet"; }
}
// ---------- Surveillance : la sonnette peut-elle encore nous prévenir, même si personne n'appuie ? ----------
// Documentation Imou (Device events) : après plusieurs échecs, Imou ARRÊTE d'écrire à notre serveur, sans le dire.
// Toutes les heures (15 min en cas de souci) : le branchement est vérifié, et refait tout seul s'il a sauté.
const SANTE_H = 3600000;
const SANTE_BATTERIE = 15; // en %
// Niveau de batterie donné par la sonnette elle-même à chaque réveil : jamais demandé, pour ne pas la réveiller.
async function noterBatterie(db, d, now) {
  const connue = await lireReglage(db, "imou-sonnette");
  if (!connue || !connue.sure || connue.deviceId !== String(d.deviceId)) return;
  const m = /"elecPercent":"?(\d{1,3})\b/.exec(JSON.stringify(d.properties["power.battery.info"] || ""));
  if (m && Number(m[1]) <= 100) await ecrireReglage(db, "imou-batterie", { t: now, pct: Number(m[1]) });
}
async function surveillerSonnette(env, db, now) {
  if (!imouConfigure(env) || !compteService(env)) return;
  const s = (await lireReglage(db, "imou-sante")) || {};
  if (s.t && now - s.t < (s.code || s.echecs ? SANTE_H / 4 : SANTE_H) - 5000) return;
  s.t = now;
  await ecrireReglage(db, "imou-sante", s); // d'abord : deux tâches planifiées ne contrôlent jamais en même temps
  const [l, connue] = await Promise.all([
    db.prepare("SELECT MAX(t) AS t FROM sonneries WHERE timou IS NOT NULL").first(), lireReglage(db, "imou-sonnette"),
  ]);
  const dernier = (l && l.t) || 0; // dernier message reçu d'Imou
  try {
    let acces = await jetonImou(env, db);
    let r = await appelImou(env, acces.hote, "getMessageCallback", { token: acces.jeton });
    if (/^TK/.test(r.code)) { acces = await jetonImou(env, db, true); r = await appelImou(env, acces.hote, "getMessageCallback", { token: acces.jeton }); }
    if (!r.ok) throw new Error("Imou a refusé (" + r.code + ")");
    const url = String(r.data.callbackUrl || "");
    const branchee = r.data.status === "on" && url.startsWith("https://") && url.endsWith("/api/imou/" + (await cleImou(env)));
    if (branchee) await ecrireReglage(db, "imou-adresse", url);
    const adresse = branchee ? url : await lireReglage(db, "imou-adresse");
    if (!adresse) return; // jamais branchée : rien à surveiller
    s.branchee = branchee;
    // Rebranchée si elle a sauté, ou après 24 h de silence (Imou peut se taire tout en se disant branché).
    // Au plus toutes les 6 h : Imou n'accepte que 10 branchements par jour.
    const silence = now - Math.max(dernier, s.rebranchee || 0) > 24 * SANTE_H;
    if ((!branchee && now - (s.rebranchee || 0) > 6 * SANTE_H) || silence) {
      s.rebranchee = now;
      const res = await brancherImou(env, db, adresse);
      if (res.ok) s.branchee = true;
      await noterSonnerie(db, now, null, "surveillance", 0, (branchee ? "24 h sans message" : "débranchée") + " → " + (res.ok ? "rebranchée" : "échec : " + res.msg));
    }
    if (connue && connue.sure) {
      // Non documenté : si cette question réveillait la sonnette, ce réveil ne serait pas pris pour un visiteur.
      await marquerRegardee(db, now + IMOU_VUE_PHOTO_MS);
      const e = await appelImou(env, acces.hote, "v2/device.status.get", { token: acces.jeton, deviceId: connue.deviceId });
      const etat = e.ok && e.data.online !== undefined ? Number(e.data.online) : null; // 0 hors ligne, 1 en ligne, 3 mise à jour, 4 sommeil
      if (etat === 4) s.sommeilVu = true;
      if (etat === 0) { if (!s.horsLigne || dernier > s.horsLigne) s.horsLigne = now; }
      else if (etat !== null) s.horsLigne = null;
      s.etat = etat;
    }
    s.echecs = 0;
  } catch (e) {
    s.echecs = (s.echecs || 0) + 1;
    console.log("surveillance de la sonnette :", String((e && e.message) || e));
  }
  const bat = await lireReglage(db, "imou-batterie");
  s.code = s.branchee === false ? "debranchee"
    : s.echecs >= 3 ? "imou"
    // Seulement si Imou a déjà dit « sommeil » pour cette sonnette : sinon « 0 » pourrait vouloir dire qu'elle dort.
    : s.horsLigne && s.sommeilVu && now - s.horsLigne >= 40 * 60000 ? "hors-ligne"
    : bat && bat.pct <= SANTE_BATTERIE ? "batterie" : "";
  // Prévenir le praticien : aux heures d'ouverture, une fois par jour au plus pour un même souci ; et quand c'est réparé.
  if (s.code && heureOuvree(now) && (!s.averti || s.averti.code !== s.code || now - s.averti.t > 24 * SANTE_H)) {
    if (await envoyerATous(env, db, "etat", { id: nouvelId(), code: s.code, t: now })) s.averti = { code: s.code, t: now };
  } else if (!s.code && s.averti) {
    if (await envoyerATous(env, db, "etat", { id: nouvelId(), code: "", t: now })) s.averti = null;
  }
  await ecrireReglage(db, "imou-sante", s);
}
function heureOuvree(t) {
  const p = new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Paris", weekday: "short", hour: "2-digit", hourCycle: "h23" }).formatToParts(new Date(t));
  const lire = (type) => (p.find((x) => x.type === type) || {}).value;
  return lire("weekday") !== "Sun" && Number(lire("hour")) >= 8 && Number(lire("hour")) < 19;
}
// Ce que l'appli affiche : lu dans la base seulement (rapide, n'appelle pas Imou).
async function santeSonnette(db) {
  const [s, bat] = await Promise.all([lireReglage(db, "imou-sante"), lireReglage(db, "imou-batterie")]);
  return { code: (s && s.code) || "", t: (s && s.t) || 0, etat: s && s.etat !== undefined ? s.etat : null, batterie: bat ? bat.pct : null };
}

// Branchement : Imou vérifie notre adresse avant de l'accepter, ce qui peut prendre plus de 10 s
// (le temps que l'appli attend). Le serveur répond donc TOUT DE SUITE et branche en arrière-plan ;
// le résultat se lit ensuite avec « etat » (Voir les dernières sonneries).
async function brancherImou(env, db, adresse) {
  let resultat;
  try {
    const acces = await jetonImou(env, db, true);
    const r = await appelImou(env, acces.hote, "setMessageCallback", {
      token: acces.jeton, status: "on", callbackUrl: adresse, callbackFlag: "capabilityEvent,alarm,iot",
    }, 25000);
    resultat = r.ok ? { ok: true, hote: acces.hote } : { ok: false, msg: "Imou a refusé le branchement (" + r.code + (r.msg ? " : " + r.msg : "") + ")" };
  } catch (e) {
    resultat = { ok: false, msg: e && e.name === "TimeoutError" ? "Imou n'a pas répondu à temps" : String((e && e.message) || e) };
  }
  resultat.t = Date.now();
  await db.prepare("INSERT INTO reglages (cle, valeur) VALUES ('imou-branchement', ?) ON CONFLICT(cle) DO UPDATE SET valeur = excluded.valeur")
    .bind(JSON.stringify(resultat)).run();
  console.log("sonnette Imou :", resultat.ok ? "branchée " + resultat.hote : "échec du branchement, " + resultat.msg);
  return resultat;
}

// Depuis l'appli (Réglages avancés) : brancher la sonnette, ou voir ce qu'Imou a envoyé.
async function routeImou(d, url, env, db, ctx, appareil) {
  if (!imouConfigure(env)) return json({ erreur: "IMOU_APP_ID et IMOU_APP_SECRET absents dans Cloudflare" }, 409);
  const adresse = url.origin + "/api/imou/" + (await cleImou(env));
  if (d.action === "sante") return json({ ok: true, version: VERSION, sante: await santeSonnette(db) });
  if (d.action === "activer") {
    // Nouveau contrôle dans la minute : le bandeau de l'appli disparaît vite si c'est réparé.
    const travail = ecrireReglage(db, "imou-adresse", adresse).then(() => brancherImou(env, db, adresse)).then(async (res) => {
      const s = await lireReglage(db, "imou-sante");
      if (s) await ecrireReglage(db, "imou-sante", { ...s, t: 0 });
      return res;
    });
    if (ctx && ctx.waitUntil) ctx.waitUntil(travail);
    else await travail;
    return json({ ok: true, serveurImou: "branchement en cours, vérifie dans 1 minute avec « Voir les dernières sonneries »" });
  }
  if (d.action === "photo") return await photoSonnette(db);
  if (d.action === "photo-finie") return await photoFinie(env, db);
  if (d.action === "video") { await marquerRegardee(db, Date.now() + IMOU_VUE_VIDEO_MS); return json({ ok: true }); }
  if (d.action === "essai") {
    const travail = essaiSonnette(env, db, appareil).catch((e) => console.log("essai complet : plantage", String((e && e.message) || e)));
    const image = CONFIG.imageVideo ? (async () => {
      await new Promise((f) => setTimeout(f, CONFIG.essaiDelaiMs));
      await ouvrirVue(env, db, Date.now(), { essai: true, duree: 17000 });
    })().catch((e) => console.log("image : plantage", String((e && e.name) || e))) : null;
    if (ctx && ctx.waitUntil) { ctx.waitUntil(travail); if (image) ctx.waitUntil(image); }
    else await Promise.all([travail, image]);
    return json({ ok: true, secondes: CONFIG.essaiDelaiMs / 1000 });
  }
  if (d.action === "reveil-oui" || d.action === "reveil-non") {
    await ecrireReglage(db, "imou-reveil-coupe", d.action === "reveil-non");
    return json({ ok: true, reveil: d.action === "reveil-oui" });
  }
  if (d.action === "etat") {
    let branchee = null, serveurImou = null, erreur = null;
    const lb = await db.prepare("SELECT valeur FROM reglages WHERE cle = 'imou-branchement'").first();
    let dernier = null;
    try { dernier = lb ? JSON.parse(lb.valeur) : null; } catch (_) { dernier = null; }
    try {
      const acces = await jetonImou(env, db);
      serveurImou = acces.hote;
      const r = await appelImou(env, acces.hote, "getMessageCallback", { token: acces.jeton }, 6000);
      if (r.ok) branchee = r.data.status === "on" && r.data.callbackUrl === adresse;
      else erreur = "Imou a refusé (" + r.code + ")";
    } catch (e) { erreur = e && e.name === "TimeoutError" ? "Imou n'a pas répondu à temps" : String((e && e.message) || e); }
    // Pas branchée et le dernier branchement a échoué : on montre POURQUOI.
    if (branchee !== true && dernier && !dernier.ok) { branchee = null; erreur = "dernier branchement : " + dernier.msg; }
    const { results } = await db.prepare("SELECT t, timou, type, photo, issue FROM sonneries ORDER BY t DESC LIMIT 60").all();
    return json({ ok: true, version: VERSION, branchee, serveurImou, erreur, reveil: (await lireReglage(db, "imou-reveil-coupe")) !== true, sante: await santeSonnette(db), sonneries: results || [] });
  }
  return json({ erreur: "action inconnue" }, 400);
}

// ------------------------------- TÂCHE PLANIFIÉE -------------------------------------
// Chaque minute : rappel des alertes sans réponse, puis nettoyage.
async function tachePlanifiee(env) {
  const db = await base(env);
  if (!db) return { rappels: 0, effaces: 0 };
  const now = Date.now();
  let rappels = 0;
  // Vidéo d'essai restée ouverte (coupure ratée) : elle est coupée ici, réessayée pendant une heure.
  const ouverte = await lireReglage(db, "imou-direct");
  if (ouverte && now - ouverte.t > 3600000) await db.prepare("DELETE FROM reglages WHERE cle = 'imou-direct'").run();
  else if (ouverte && now - ouverte.t > 45000) await couperDirect(env, db, ouverte);
  if (CONFIG.rappelMinutes > 0 && compteService(env)) {
    const { results } = await db.prepare(
      // « Plus tard » : 30 s de moins, car cette tâche ne passe qu'une fois par minute (rappel entre 2 min 30 et 3 min 30).
      "SELECT id FROM arrivees WHERE rappel = 0 AND test = 0 AND ((etat IN ('attente', 'recu') AND t < ? AND t > ?) OR (etat = 'consultation' AND plustard < ? AND plustard > ?)) LIMIT 20"
    ).bind(now - CONFIG.rappelMinutes * 60000, now - 15 * 60000, now - CONFIG.rappelPlusTardMinutes * 60000 + 30000, now - 15 * 60000).all();
    for (const l of results || []) {
      await db.prepare("UPDATE arrivees SET rappel = 1 WHERE id = ?").bind(l.id).run();
      await envoyerATous(env, db, "rappel", { id: l.id, t: now });
      rappels++;
    }
  }
  // Sonnette réveillée, mais aucun appel ensuite : noté, pour savoir si de simples passages font sonner.
  const reveil = await lireReglage(db, "imou-reveil");
  if (reveil && now - reveil.t > IMOU_CONFIRMATION_MS) {
    await db.prepare("DELETE FROM reglages WHERE cle = 'imou-reveil'").run();
    await noterSonnerie(db, now, null, "réveil sans appel", 0, "sans doute un simple passage (alerte de " + Math.round((now - reveil.t) / 1000) + " s avant)");
  }
  await db.prepare("DELETE FROM reglages WHERE cle = 'imou-photo'").run(); // reste d'un ancien serveur (adresse de photo, numéro de la sonnette)
  const r = await db.prepare("DELETE FROM arrivees WHERE t < ?").bind(now - CONFIG.effacementHeures * 3600000).run();
  await db.prepare("DELETE FROM abus WHERE t < ?").bind(now - 3600000).run();
  await db.prepare("DELETE FROM sonneries WHERE t < ?").bind(now - 7 * 86400000).run();
  try { await surveillerSonnette(env, db, now); } catch (e) { console.log("surveillance : plantage", String((e && e.message) || e)); }
  return { rappels, effaces: (r && r.meta && r.meta.changes) || 0 };
}

// ------------------------------------ AIGUILLAGE -------------------------------------
const ROUTES_APPLI = ["/api/appareil/token", "/api/appareil/supprimer", "/api/app/ouvert", "/api/app/ratee", "/api/app/recu", "/api/app/reponse", "/api/app/consultation", "/api/app/test", "/api/app/imou"];

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const porte = CONFIG.pagePatient ? positionPorte(env) : null;
    try {
      if (!porte && (url.pathname === "/api/arrivee" || url.pathname === "/api/etat")) return json({ etat: "erreur", code: "merci de sonner" }, 410);
      if (url.pathname === "/api/arrivee" && request.method === "POST") return await traiterArrivee(request, env, url, ctx);
      if (url.pathname === "/api/etat" && request.method === "GET") return await etatAlerte(url, env);
      if (url.pathname === "/api/appareil/inscrire" && request.method === "POST") return await inscrire(request, env);
      if (ROUTES_APPLI.includes(url.pathname) && request.method === "POST") return await routeAppli(url.pathname, request, env, ctx);
      if (url.pathname === "/api/version") return json({ version: VERSION });
      if (url.pathname.startsWith("/api/imou/")) return await recevoirImou(request, env, url, ctx);
    } catch (e) {
      console.log("plantage", String((e && e.stack) || e));
      // Le détail de l'erreur reste dans les journaux Cloudflare : le visiteur ne voit qu'un code court.
      return json({ etat: "erreur", code: "serveur" }, 500);
    }
    if (url.pathname === "/" || url.pathname === "/index.html") {
      // Seul NOTRE script peut s'exécuter : il porte un numéro tiré au hasard à chaque visite.
      const numero = b64(hasard(16));
      return new Response((porte ? PAGE.replace("__LAT__", porte.lat).replace("__LNG__", porte.lng) : PAGE_SONNEZ).replace("<script>", '<script nonce="' + numero + '">'), {
        headers: {
          "content-type": "text/html; charset=utf-8",
          "cache-control": "no-store",
          "x-robots-tag": "noindex",
          "referrer-policy": "no-referrer",
          "x-content-type-options": "nosniff",
          "strict-transport-security": "max-age=31536000",
          "permissions-policy": "geolocation=(self), camera=(), microphone=()",
          "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-" + numero + "'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
        },
      });
    }
    return new Response("Introuvable", { status: 404 });
  },
  // Tâche planifiée (Cloudflare → Paramètres → Déclencheurs → Cron : « * * * * * »)
  async scheduled(event, env, ctx) {
    ctx.waitUntil(tachePlanifiee(env).then((r) => { if (r.rappels || r.effaces) console.log("tâche planifiée", r); }));
  },
};

// Exporté uniquement pour les tests
export { distanceMetres, CONFIG, chiffrerPour, tachePlanifiee };

// ------------------------------------ PAGE -------------------------------------------
// Ancienne affiche encore scannée : on invite à sonner. Ni script, ni position, ni nom.
const PAGE_SONNEZ = `<!doctype html>
<html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow"><title>Merci de sonner</title>
<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;text-align:center;background:#f4f7f6;color:#1d2a2a;font-family:-apple-system,"Segoe UI",Roboto,Arial,sans-serif;font-size:21px;line-height:1.4}main{padding:24px}h1{font-size:30px;margin:12px 0}div{font-size:64px}p{margin:8px 0}</style></head>
<body><main><div aria-hidden="true">🔔</div><h1>Merci de sonner à la porte</h1><p>On vient vous ouvrir.</p><p lang="en">Please ring the doorbell.</p></main></body></html>`;

const PAGE = `<!doctype html>
<html lang="fr">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>Signaler votre arrivée</title>
<style>
  :root { --bg:#f4f7f6; --card:#fff; --text:#1d2a2a; --muted:#5b6b6b; --accent:#1f7a6d; --accent-dark:#165c52; --border:#d5e0de; --ok:#1f7a3a; --err:#b3261e; --warn:#8a5a00; }
  * { box-sizing: border-box; }
  html, body { margin: 0; padding: 0; }
  body { background: var(--bg); color: var(--text); font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Arial, sans-serif; font-size: 19px; line-height: 1.4; min-height: 100vh; display: flex; justify-content: center; padding: 20px 16px 40px; }
  main { width: 100%; max-width: 440px; }
  header { text-align: center; margin: 8px 0 22px; }
  .logo { font-size: 44px; }
  h1 { font-size: 26px; margin: 6px 0 4px; }
  .sub { color: var(--muted); margin: 0; }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 16px; padding: 22px 18px; }
  .hidden { display: none !important; }
  .q { font-weight: 600; font-size: 21px; margin: 0 0 16px; text-align: center; }
  .choice { display: flex; align-items: center; gap: 14px; width: 100%; background: #fff; border: 2px solid var(--border); border-radius: 14px; padding: 18px 16px; margin-bottom: 12px; font-size: 21px; font-weight: 600; color: var(--text); text-align: left; cursor: pointer; }
  .choice:active { background: #e8f2f0; border-color: var(--accent); }
  .choice .ico { font-size: 30px; width: 38px; text-align: center; }
  label { display: block; font-weight: 600; margin-bottom: 8px; }
  input[type=text], input[type=tel] { width: 100%; font-size: 22px; padding: 14px; border: 2px solid var(--border); border-radius: 12px; outline: none; }
  input[type=text]:focus, input[type=tel]:focus { border-color: var(--accent); }
  .hint { color: var(--muted); font-size: 16px; margin: 8px 0 0; }
  .geo { background: #fff6e0; border: 1px solid #f0d9a0; color: #5c4300; border-radius: 12px; padding: 12px 14px; font-size: 17px; margin-top: 18px; }
  .btn { display: block; width: 100%; margin-top: 16px; background: var(--accent); color: #fff; border: 0; border-radius: 14px; padding: 18px; font-size: 22px; font-weight: 700; cursor: pointer; }
  .btn:active { background: var(--accent-dark); }
  .btn[disabled] { opacity: .6; }
  .link { display: block; margin: 16px auto 0; background: none; border: 0; color: var(--muted); font-size: 17px; text-decoration: underline; cursor: pointer; }
  .msg { text-align: center; }
  .msg .big { font-size: 64px; margin-bottom: 6px; }
  .msg h2 { margin: 0 0 10px; font-size: 25px; }
  .msg p { margin: 0 0 8px; }
  .ok h2 { color: var(--ok); }
  .bad h2 { color: var(--err); }
  .info h2 { color: var(--warn); }
  footer { text-align: center; color: var(--muted); font-size: 14px; margin-top: 22px; }
  footer p { margin: 0 0 8px; }
  #donnees summary { cursor: pointer; text-decoration: underline; padding: 10px; display: inline-block; }
  #donnees p { text-align: start; background: #fff; border: 1px solid var(--border); border-radius: 12px; padding: 12px 14px; font-size: 15px; line-height: 1.45; }
  #langs { display: flex; flex-wrap: wrap; justify-content: center; gap: 6px; margin: 0 0 6px; }
  #langs button { font-size: 16px; padding: 10px 14px; min-height: 44px; border-radius: 999px; border: 1px solid var(--border); background: #fff; color: var(--text); cursor: pointer; }
  #langs button.on { background: var(--accent); border-color: var(--accent); color: #fff; font-weight: 700; }
  .choice { text-align: start; }
  .recu { color: var(--ok); font-weight: 700; font-size: 18px; margin-top: 12px !important; }
  .sonner { background: #fff1d6; color: #6b4500; border-radius: 12px; padding: 12px 14px; font-weight: 700; font-size: 20px; margin-top: 12px !important; }
  .vu { background: #e7f6ec; color: var(--ok); border-radius: 12px; padding: 12px 14px; font-weight: 700; font-size: 20px; margin-top: 12px !important; }
  .geo { text-align: start; }
  body.vert { background: #1e9e4f; }
  body.vert header, body.vert #langs, body.vert footer { display: none; }
  .porte { background: #1e9e4f; border: 4px solid #fff; color: #fff; padding: 34px 18px; }
  .porte h2 { color: #fff; font-size: 34px; }
  .porte .big { font-size: 96px; animation: battre 1s ease-in-out infinite; }
  .porte .pousse { font-size: 30px; font-weight: 800; margin-top: 14px; }
  .porte .hint { color: #eafff0; font-size: 18px; margin-top: 18px; }
  @keyframes battre { 0%, 100% { transform: scale(1); } 50% { transform: scale(1.15); } }
  html[dir=rtl] body { font-family: Tahoma, "Noto Sans Arabic", "Noto Nastaliq Urdu", Arial, sans-serif; }
  html[lang=ur] .q, html[lang=ur] .choice, html[lang=ur] .btn { line-height: 1.7; }
</style>
</head>
<body>
<main>
  <nav id="langs" aria-label="Langue / Language"></nav>
  <header>
    <div class="logo">👋</div>
    <h1 data-t="title"></h1>
    <p class="sub" data-t="sub"></p>
  </header>

  <section id="step1" class="card">
    <p class="q" data-t="q"></p>
    <button class="choice" data-motif="rdv"><span class="ico">📅</span><span data-t="rdv"></span></button>
    <button class="choice" data-motif="demande"><span class="ico">📝</span><span data-t="demande"></span></button>
    <button class="choice" data-motif="facteur"><span class="ico">📮</span><span data-t="facteur"></span></button>
  </section>

  <section id="step2" class="card hidden">
    <form id="form" novalidate>
      <div id="nameBlock">
        <label for="name" data-t="nameLabel"></label>
        <input id="name" type="text" maxlength="60" autocomplete="name" autocapitalize="words" enterkeyhint="send" dir="auto">
        <p id="nameHint" class="hint"></p>
      </div>
      <div id="telBlock" class="hidden" style="margin-top:16px">
        <label for="tel" data-t="telLabel"></label>
        <input id="tel" type="tel" inputmode="tel" maxlength="22" autocomplete="tel" dir="ltr" placeholder="06 12 34 56 78">
        <p id="telHint" class="hint" data-t="telHint"></p>
      </div>
      <div class="geo" data-th="geoNote"></div>
      <button id="send" class="btn" type="submit" data-t="send"></button>
    </form>
    <button class="link" id="back" type="button" data-t="back"></button>
  </section>

  <section id="sOk" class="card msg ok hidden" aria-live="polite">
    <div class="big">✅</div>
    <h2 data-t="okTitle"></h2>
    <p id="okMsg"></p>
    <p id="okSit" data-t="okSit" style="font-weight:700;font-size:21px"></p>
    <p id="recuMsg" class="recu hidden" data-t="recuMsg"></p>
    <p id="nonRecu" class="sonner hidden" data-th="nonRecu"></p>
    <p id="vuMsg" class="vu hidden" data-t="vuMsg"></p>
    <p id="consultMsg" class="recu hidden" data-t="consultMsg"></p>
    <p id="vuMin" class="vu hidden" dir="ltr"></p>
    <p id="pasVu" class="hint hidden" data-t="pasVu"></p>
  </section>

  <section id="sPorte" class="card msg porte hidden" aria-live="assertive">
    <div class="big">🔓</div>
    <h2 data-t="porteTitle"></h2>
    <p class="pousse" data-t="portePush"></p>
    <p id="porteRate" class="hint hidden" data-t="porteRate"></p>
  </section>

  <section id="sGeo" class="card msg info hidden">
    <div class="big">📍</div>
    <h2 data-t="geoTitle"></h2>
    <p data-t="geoP1"></p>
    <p data-th="geoP2"></p>
    <p data-th="geoP3"></p>
    <button class="link" data-retour type="button" data-t="retry"></button>
    <p id="geoCode" class="hint" dir="ltr"></p>
  </section>

  <section id="sLoin" class="card msg info hidden">
    <div class="big">📍</div>
    <h2 data-t="loinTitle"></h2>
    <p data-t="loinP1"></p>
    <p id="loinApprox" class="geo hidden" data-th="loinApprox"></p>
    <p data-th="loinRing"></p>
    <button class="link" data-retour type="button" data-t="retry"></button>
    <p id="loinDiag" class="hint" dir="ltr"></p>
  </section>

  <section id="sErr" class="card msg bad hidden">
    <div class="big">⚠️</div>
    <h2 data-t="errTitle"></h2>
    <p id="errMsg"></p>
    <button class="link" data-retour type="button" data-t="retry"></button>
    <p id="errCode" class="hint" dir="ltr"></p>
  </section>

  <footer>
    <p data-t="footer"></p>
    <details id="donnees"><summary data-t="privTitle"></summary><p data-t="privText"></p></details>
  </footer>
</main>

<script>
  var ECRANS = ["step1", "step2", "sOk", "sPorte", "sGeo", "sLoin", "sErr"];
  var MOTIFS = { rdv: { avecNom: true }, demande: { avecNom: true }, facteur: { avecNom: false } };
  var motif = null;
  function $(id) { return document.getElementById(id); }

  // ---------------- Langues ----------------
  var I18N = {"fr":{"_nom":"Français","_dir":"ltr","title":"Bonjour et bienvenue","sub":"Cabinet","q":"Vous êtes ici pour…","rdv":"J'ai rendez-vous","demande":"Je veux un rendez-vous","facteur":"Facteur","nameLabel":"Votre nom et prénom","nameErr":"Merci d'indiquer votre nom et prénom.","geoNote":"📍 Votre téléphone va vous demander votre position : appuyez sur <b>Autoriser</b>. Elle sert uniquement à vérifier que vous êtes devant la porte et n'est pas conservée.","send":"Prévenir de mon arrivée","locating":"Localisation…","sending":"Envoi…","back":"← Retour","okTitle":"C'est noté, merci !","ok_rdv":"Votre praticien est prévenu.","ok_demande":"Votre praticien est prévenu.","ok_facteur":"Nous sommes prévenus, nous arrivons.","okSit":"Merci de patienter, il viendra vous chercher.","geoTitle":"Position nécessaire","geoP1":"Sans votre position, nous ne pouvons pas vérifier que vous êtes devant la porte.","geoP2":"Vérifiez que la <b>localisation</b> de votre téléphone est activée.","geoP3":"Merci de <b>sonner</b>, ou de réessayer en appuyant sur « Autoriser ».","retry":"Réessayer","loinTitle":"Vous semblez loin du cabinet","loinP1":"Ce service fonctionne uniquement devant la porte.","loinApprox":"Votre téléphone donne une position <b>approximative</b>. Activez la <b>position précise</b> (et le GPS) puis réessayez.","loinRing":"Si vous êtes bien devant, merci de <b>sonner</b>.","errTitle":"Le message n'est pas parti","errRing":"Merci d'utiliser la <b>sonnette</b>.","tropVite":"Plusieurs arrivées viennent d'être signalées. Merci de patienter une minute ou de sonner.","footer":"Votre nom et votre numéro sont destinés uniquement au cabinet.","telLabel":"Votre numéro de téléphone (facultatif)","telHint":"Pour être rappelé(e) et fixer un rendez-vous.","telErr":"Ce numéro ne semble pas valide. Corrigez-le ou laissez le champ vide.","vuMsg":"✅ Votre message a été vu : on arrive !","pasVu":"Si personne n'est venu d'ici quelques minutes, merci de sonner.","porteTitle":"La porte est ouverte !","portePush":"Poussez la porte maintenant","porteRate":"Si la porte s'est refermée, merci de sonner.","privTitle":"Vos données","privText":"Le cabinet reçoit uniquement votre motif, votre nom et, si vous le donnez, votre numéro, pour vous accueillir. Votre position sert seulement à vérifier que vous êtes devant la porte : elle n'est ni conservée ni transmise. Le message est effacé au bout de 12 heures. Aucune donnée médicale n'est demandée. Pour toute question, ou pour faire effacer vos données, adressez-vous au cabinet. Vous pouvez aussi simplement sonner.","recuMsg":"📱 Message bien reçu sur le téléphone du cabinet.","nonRecu":"Le message n'est pas encore arrivé au cabinet. Merci de <b>sonner</b>.","code":"Code","distEst":"Distance estimée","precision":"précision","consultMsg":"⏳ Merci de patienter : le praticien est en consultation."},"en":{"_nom":"English","_dir":"ltr","title":"Hello and welcome","sub":"Practice","q":"You are here for…","rdv":"I have an appointment","demande":"I would like an appointment","facteur":"Postal worker","nameLabel":"Your full name","nameErr":"Please enter your full name.","geoNote":"📍 Your phone will ask for your location: tap <b>Allow</b>. It is only used to check that you are at the door and is not stored.","send":"Tell them I have arrived","locating":"Locating…","sending":"Sending…","back":"← Back","okTitle":"Thank you, noted!","ok_rdv":"The practice has been notified.","ok_demande":"The practice has been notified.","ok_facteur":"We have been notified, we are coming.","okSit":"Please wait, he will come and get you.","geoTitle":"Location needed","geoP1":"Without your location, we cannot check that you are at the door.","geoP2":"Make sure <b>location</b> is turned on on your phone.","geoP3":"Please <b>ring the bell</b>, or try again and tap “Allow”.","retry":"Try again","loinTitle":"You seem to be far from the practice","loinP1":"This service only works at the door.","loinApprox":"Your phone is giving an <b>approximate</b> location. Turn on <b>precise location</b> (and GPS), then try again.","loinRing":"If you are at the door, please <b>ring the bell</b>.","errTitle":"The message was not sent","errRing":"Please use the <b>doorbell</b>.","tropVite":"Several arrivals were just reported. Please wait a minute or ring the bell.","footer":"Your name and number are intended only for the practice.","telLabel":"Your phone number (optional)","telHint":"So we can call you back to book an appointment.","telErr":"This number does not look valid. Correct it or leave it empty.","vuMsg":"✅ Your message has been seen: we are coming!","pasVu":"If nobody has come in a few minutes, please ring the bell.","porteTitle":"The door is open!","portePush":"Push the door now","porteRate":"If the door has closed again, please ring the bell.","privTitle":"Your data","privText":"The practice only receives your reason for coming, your name and, if you give it, your phone number, in order to welcome you. Your location is only used to check that you are at the door: it is neither stored nor shared. The message is deleted after 12 hours. No medical information is requested. For any question, or to have your data deleted, please contact the practice. You can also simply ring the bell.","recuMsg":"📱 Your message has reached the practice's phone.","nonRecu":"The message has not reached the practice yet. Please <b>ring the bell</b>.","code":"Code","distEst":"Estimated distance","precision":"accuracy","consultMsg":"⏳ Please wait: the practitioner is with a patient."},"ar":{"_nom":"العربية","_dir":"rtl","title":"مرحبًا بكم","sub":"عيادة","q":"أنتم هنا من أجل…","rdv":"لديّ موعد","demande":"أريد حجز موعد","facteur":"ساعي البريد","nameLabel":"الاسم الكامل","nameErr":"يرجى كتابة اسمكم الكامل.","geoNote":"📍 سيطلب هاتفكم تحديد موقعكم: اضغطوا على <b>السماح</b>. يُستخدم الموقع فقط للتحقق من أنكم أمام الباب ولا يتم حفظه.","send":"إبلاغ العيادة بوصولي","locating":"جارٍ تحديد الموقع…","sending":"جارٍ الإرسال…","back":"رجوع","okTitle":"تم، شكرًا لكم!","ok_rdv":"تم إبلاغ العيادة.","ok_demande":"تم إبلاغ العيادة.","ok_facteur":"تم إبلاغنا، نحن قادمون.","okSit":"يرجى الانتظار، سيأتي لاصطحابكم.","geoTitle":"الموقع مطلوب","geoP1":"بدون موقعكم، لا يمكننا التحقق من أنكم أمام الباب.","geoP2":"تأكدوا من تفعيل <b>خدمة الموقع</b> في هاتفكم.","geoP3":"يرجى <b>قرع الجرس</b>، أو المحاولة مجددًا والضغط على «السماح».","retry":"إعادة المحاولة","loinTitle":"يبدو أنكم بعيدون عن العيادة","loinP1":"تعمل هذه الخدمة أمام الباب فقط.","loinApprox":"يعطي هاتفكم موقعًا <b>تقريبيًا</b>. فعّلوا <b>الموقع الدقيق</b> (ونظام GPS) ثم حاولوا مجددًا.","loinRing":"إذا كنتم أمام الباب فعلًا، يرجى <b>قرع الجرس</b>.","errTitle":"لم يتم إرسال الرسالة","errRing":"يرجى استخدام <b>الجرس</b>.","tropVite":"تم الإبلاغ عن عدة وصولات للتو. يرجى الانتظار دقيقة أو قرع الجرس.","footer":"يُرسَل اسمكم ورقمكم إلى العيادة فقط.","telLabel":"رقم هاتفكم (اختياري)","telHint":"لنتصل بكم لاحقًا لتحديد موعد.","telErr":"يبدو أن هذا الرقم غير صحيح. صحّحوه أو اتركوا الخانة فارغة.","vuMsg":"✅ تمت رؤية رسالتكم: نحن قادمون!","pasVu":"إذا لم يأتِ أحد خلال بضع دقائق، يرجى قرع الجرس.","porteTitle":"الباب مفتوح!","portePush":"ادفعوا الباب الآن","porteRate":"إذا أُغلق الباب مجددًا، يرجى قرع الجرس.","privTitle":"بياناتكم","privText":"تتلقى العيادة فقط سبب زيارتكم واسمكم، ورقم هاتفكم إذا قدّمتموه، وذلك لاستقبالكم. يُستخدم موقعكم فقط للتحقق من أنكم أمام الباب، ولا يتم حفظه ولا مشاركته. تُحذف الرسالة بعد 12 ساعة. لا يُطلب منكم أي معلومات طبية. لأي سؤال أو لطلب حذف بياناتكم، يرجى التوجه إلى العيادة. ويمكنكم أيضًا قرع الجرس ببساطة.","recuMsg":"📱 وصلت رسالتكم إلى هاتف العيادة.","nonRecu":"لم تصل الرسالة إلى العيادة بعد. يرجى <b>قرع الجرس</b>.","code":"الرمز","distEst":"المسافة التقديرية","precision":"الدقة","consultMsg":"⏳ يرجى الانتظار: المعالج مع مريض حاليًا."},"hi":{"_nom":"हिन्दी","_dir":"ltr","title":"नमस्ते, आपका स्वागत है","sub":"क्लिनिक","q":"आप यहाँ किसलिए आए हैं…","rdv":"मेरी अपॉइंटमेंट है","demande":"मुझे अपॉइंटमेंट चाहिए","facteur":"डाकिया","nameLabel":"आपका पूरा नाम","nameErr":"कृपया अपना पूरा नाम लिखें।","geoNote":"📍 आपका फ़ोन आपकी लोकेशन माँगेगा: <b>अनुमति दें (Allow)</b> दबाएँ। इसका उपयोग केवल यह जाँचने के लिए होता है कि आप दरवाज़े पर हैं, और इसे सहेजा नहीं जाता।","send":"मेरे आने की सूचना दें","locating":"लोकेशन खोजी जा रही है…","sending":"भेजा जा रहा है…","back":"← वापस","okTitle":"हो गया, धन्यवाद!","ok_rdv":"क्लिनिक को सूचना दे दी गई है।","ok_demande":"क्लिनिक को सूचना दे दी गई है।","ok_facteur":"हमें सूचना मिल गई है, हम आ रहे हैं।","okSit":"कृपया प्रतीक्षा करें, वे आपको लेने आएँगे।","geoTitle":"लोकेशन ज़रूरी है","geoP1":"आपकी लोकेशन के बिना हम यह नहीं जाँच सकते कि आप दरवाज़े पर हैं।","geoP2":"देखें कि आपके फ़ोन में <b>लोकेशन</b> चालू है।","geoP3":"कृपया <b>घंटी बजाएँ</b>, या फिर से कोशिश करें और “अनुमति दें” दबाएँ।","retry":"फिर से कोशिश करें","loinTitle":"लगता है आप क्लिनिक से दूर हैं","loinP1":"यह सेवा केवल दरवाज़े पर काम करती है।","loinApprox":"आपका फ़ोन <b>अनुमानित</b> लोकेशन दे रहा है। <b>सटीक लोकेशन</b> (और GPS) चालू करें, फिर दोबारा कोशिश करें।","loinRing":"अगर आप दरवाज़े पर ही हैं, तो कृपया <b>घंटी बजाएँ</b>।","errTitle":"संदेश नहीं भेजा जा सका","errRing":"कृपया <b>घंटी</b> का उपयोग करें।","tropVite":"अभी-अभी कई लोगों के आने की सूचना दी गई है। कृपया एक मिनट रुकें या घंटी बजाएँ।","footer":"आपका नाम और नंबर केवल क्लिनिक को भेजा जाता है।","telLabel":"आपका फ़ोन नंबर (वैकल्पिक)","telHint":"ताकि हम अपॉइंटमेंट तय करने के लिए आपको वापस कॉल कर सकें।","telErr":"यह नंबर सही नहीं लगता। इसे ठीक करें या खाली छोड़ दें।","vuMsg":"✅ आपका संदेश देख लिया गया है: हम आ रहे हैं!","pasVu":"अगर कुछ मिनटों में कोई नहीं आता, तो कृपया घंटी बजाएँ।","porteTitle":"दरवाज़ा खुल गया है!","portePush":"अब दरवाज़े को धक्का दें","porteRate":"अगर दरवाज़ा फिर से बंद हो गया है, तो कृपया घंटी बजाएँ।","privTitle":"आपका डेटा","privText":"क्लिनिक को आपका स्वागत करने के लिए केवल आपके आने का कारण, आपका नाम और, अगर आप दें तो, आपका फ़ोन नंबर मिलता है। आपकी लोकेशन का उपयोग केवल यह जाँचने के लिए होता है कि आप दरवाज़े पर हैं: इसे न सहेजा जाता है, न साझा किया जाता है। संदेश 12 घंटे बाद मिटा दिया जाता है। कोई चिकित्सा जानकारी नहीं माँगी जाती। किसी भी प्रश्न के लिए, या अपना डेटा मिटवाने के लिए, कृपया क्लिनिक से संपर्क करें। आप बस घंटी भी बजा सकते हैं।","recuMsg":"📱 आपका संदेश क्लिनिक के फ़ोन पर पहुँच गया है।","nonRecu":"संदेश अभी तक क्लिनिक तक नहीं पहुँचा है। कृपया <b>घंटी बजाएँ</b>।","code":"कोड","distEst":"अनुमानित दूरी","precision":"सटीकता","consultMsg":"⏳ कृपया प्रतीक्षा करें: चिकित्सक अभी परामर्श में हैं।"},"ur":{"_nom":"اردو","_dir":"rtl","title":"خوش آمدید","sub":"کلینک","q":"آپ یہاں کس لیے آئے ہیں…","rdv":"میری اپائنٹمنٹ ہے","demande":"مجھے اپائنٹمنٹ چاہیے","facteur":"ڈاکیا","nameLabel":"آپ کا پورا نام","nameErr":"براہ کرم اپنا پورا نام لکھیں۔","geoNote":"📍 آپ کا فون آپ کی لوکیشن مانگے گا: <b>اجازت دیں (Allow)</b> دبائیں۔ یہ صرف یہ جانچنے کے لیے ہے کہ آپ دروازے پر ہیں، اور اسے محفوظ نہیں کیا جاتا۔","send":"میری آمد کی اطلاع دیں","locating":"لوکیشن تلاش کی جا رہی ہے…","sending":"بھیجا جا رہا ہے…","back":"واپس","okTitle":"ہو گیا، شکریہ!","ok_rdv":"کلینک کو اطلاع دے دی گئی ہے۔","ok_demande":"کلینک کو اطلاع دے دی گئی ہے۔","ok_facteur":"ہمیں اطلاع مل گئی ہے، ہم آ رہے ہیں۔","okSit":"براہ کرم انتظار کریں، وہ آپ کو لینے آئیں گے۔","geoTitle":"لوکیشن ضروری ہے","geoP1":"آپ کی لوکیشن کے بغیر ہم یہ نہیں جانچ سکتے کہ آپ دروازے پر ہیں۔","geoP2":"یقینی بنائیں کہ آپ کے فون میں <b>لوکیشن</b> آن ہے۔","geoP3":"براہ کرم <b>گھنٹی بجائیں</b>، یا دوبارہ کوشش کریں اور «اجازت دیں» دبائیں۔","retry":"دوبارہ کوشش کریں","loinTitle":"لگتا ہے آپ کلینک سے دور ہیں","loinP1":"یہ سروس صرف دروازے پر کام کرتی ہے۔","loinApprox":"آپ کا فون <b>تقریبی</b> لوکیشن دے رہا ہے۔ <b>درست لوکیشن</b> (اور GPS) آن کریں، پھر دوبارہ کوشش کریں۔","loinRing":"اگر آپ واقعی دروازے پر ہیں تو براہ کرم <b>گھنٹی بجائیں</b>۔","errTitle":"پیغام نہیں بھیجا جا سکا","errRing":"براہ کرم <b>گھنٹی</b> استعمال کریں۔","tropVite":"ابھی ابھی کئی لوگوں کی آمد کی اطلاع دی گئی ہے۔ براہ کرم ایک منٹ انتظار کریں یا گھنٹی بجائیں۔","footer":"آپ کا نام اور نمبر صرف کلینک کو بھیجا جاتا ہے۔","telLabel":"آپ کا فون نمبر (اختیاری)","telHint":"تاکہ ہم اپائنٹمنٹ طے کرنے کے لیے آپ کو واپس کال کر سکیں۔","telErr":"یہ نمبر درست نہیں لگتا۔ اسے درست کریں یا خالی چھوڑ دیں۔","vuMsg":"✅ آپ کا پیغام دیکھ لیا گیا ہے: ہم آ رہے ہیں!","pasVu":"اگر چند منٹ میں کوئی نہ آئے تو براہ کرم گھنٹی بجائیں۔","porteTitle":"دروازہ کھل گیا ہے!","portePush":"اب دروازے کو دھکا دیں","porteRate":"اگر دروازہ دوبارہ بند ہو گیا ہے تو براہ کرم گھنٹی بجائیں۔","privTitle":"آپ کا ڈیٹا","privText":"آپ کے استقبال کے لیے کلینک کو صرف آپ کے آنے کی وجہ، آپ کا نام اور، اگر آپ دیں تو، آپ کا فون نمبر ملتا ہے۔ آپ کی لوکیشن صرف یہ جانچنے کے لیے استعمال ہوتی ہے کہ آپ دروازے پر ہیں: اسے نہ محفوظ کیا جاتا ہے نہ کسی کو دیا جاتا ہے۔ پیغام 12 گھنٹے بعد مٹا دیا جاتا ہے۔ کوئی طبی معلومات نہیں مانگی جاتیں۔ کسی بھی سوال کے لیے، یا اپنا ڈیٹا مٹوانے کے لیے، براہ کرم کلینک سے رابطہ کریں۔ آپ صرف گھنٹی بھی بجا سکتے ہیں۔","recuMsg":"📱 آپ کا پیغام کلینک کے فون پر پہنچ گیا ہے۔","nonRecu":"پیغام ابھی تک کلینک تک نہیں پہنچا۔ براہ کرم <b>گھنٹی بجائیں</b>۔","code":"کوڈ","distEst":"اندازاً فاصلہ","precision":"درستگی","consultMsg":"⏳ براہ کرم انتظار کریں: معالج اس وقت مریض کے ساتھ ہیں۔"},"ro":{"_nom":"Română","_dir":"ltr","title":"Bună ziua și bine ați venit","sub":"Cabinet","q":"Sunteți aici pentru…","rdv":"Am o programare","demande":"Vreau o programare","facteur":"Poștaș","nameLabel":"Numele și prenumele","nameErr":"Vă rugăm să vă scrieți numele și prenumele.","geoNote":"📍 Telefonul vă va cere locația: apăsați <b>Permite</b>. Este folosită doar pentru a verifica dacă sunteți la ușă și nu este păstrată.","send":"Anunțați sosirea mea","locating":"Se caută locația…","sending":"Se trimite…","back":"← Înapoi","okTitle":"Am notat, mulțumim!","ok_rdv":"Cabinetul a fost anunțat.","ok_demande":"Cabinetul a fost anunțat.","ok_facteur":"Am fost anunțați, venim imediat.","okSit":"Vă rugăm să așteptați, va veni să vă ia.","geoTitle":"Este nevoie de locație","geoP1":"Fără locația dumneavoastră, nu putem verifica dacă sunteți la ușă.","geoP2":"Verificați dacă <b>locația</b> telefonului este activată.","geoP3":"Vă rugăm să <b>sunați la sonerie</b> sau să încercați din nou apăsând „Permite”.","retry":"Încercați din nou","loinTitle":"Se pare că sunteți departe de cabinet","loinP1":"Acest serviciu funcționează doar la ușă.","loinApprox":"Telefonul dă o locație <b>aproximativă</b>. Activați <b>locația exactă</b> (și GPS-ul), apoi încercați din nou.","loinRing":"Dacă sunteți chiar la ușă, vă rugăm să <b>sunați la sonerie</b>.","errTitle":"Mesajul nu a fost trimis","errRing":"Vă rugăm să folosiți <b>soneria</b>.","tropVite":"Tocmai au fost anunțate mai multe sosiri. Vă rugăm să așteptați un minut sau să sunați la sonerie.","footer":"Numele și numărul dumneavoastră sunt trimise doar cabinetului.","telLabel":"Numărul dumneavoastră de telefon (opțional)","telHint":"Pentru a vă suna înapoi și a stabili o programare.","telErr":"Numărul nu pare valid. Corectați-l sau lăsați câmpul gol.","vuMsg":"✅ Mesajul dumneavoastră a fost văzut: venim imediat!","pasVu":"Dacă nu vine nimeni în câteva minute, vă rugăm să sunați la sonerie.","porteTitle":"Ușa este deschisă!","portePush":"Împingeți ușa acum","porteRate":"Dacă ușa s-a închis la loc, vă rugăm să sunați la sonerie.","privTitle":"Datele dumneavoastră","privText":"Cabinetul primește doar motivul vizitei, numele dumneavoastră și, dacă îl dați, numărul de telefon, pentru a vă primi. Locația este folosită doar pentru a verifica dacă sunteți la ușă: nu este nici păstrată, nici transmisă. Mesajul este șters după 12 ore. Nu vi se cere nicio informație medicală. Pentru orice întrebare sau pentru ștergerea datelor, adresați-vă cabinetului. Puteți, de asemenea, să sunați pur și simplu la sonerie.","recuMsg":"📱 Mesajul dumneavoastră a ajuns pe telefonul cabinetului.","nonRecu":"Mesajul nu a ajuns încă la cabinet. Vă rugăm să <b>sunați la sonerie</b>.","code":"Cod","distEst":"Distanța estimată","precision":"precizie","consultMsg":"⏳ Vă rugăm să așteptați: terapeutul este în consultație."},"ta":{"_nom":"தமிழ்","_dir":"ltr","title":"வணக்கம், வரவேற்கிறோம்","sub":"சிகிச்சையகம்","q":"நீங்கள் இங்கு வந்திருப்பது…","rdv":"எனக்கு அப்பாயின்ட்மென்ட் உள்ளது","demande":"எனக்கு அப்பாயின்ட்மென்ட் வேண்டும்","facteur":"தபால்காரர்","nameLabel":"உங்கள் முழுப் பெயர்","nameErr":"தயவுசெய்து உங்கள் முழுப் பெயரை எழுதவும்.","geoNote":"📍 உங்கள் தொலைபேசி உங்கள் இருப்பிடத்தைக் கேட்கும்: <b>அனுமதி (Allow)</b> என்பதை அழுத்தவும். நீங்கள் கதவருகே இருக்கிறீர்களா என்பதைச் சரிபார்க்க மட்டுமே இது பயன்படுகிறது, சேமிக்கப்படுவதில்லை.","send":"நான் வந்துவிட்டேன் என்று தெரிவிக்கவும்","locating":"இருப்பிடம் தேடப்படுகிறது…","sending":"அனுப்பப்படுகிறது…","back":"← பின்செல்","okTitle":"பதிவு செய்யப்பட்டது, நன்றி!","ok_rdv":"சிகிச்சையகத்திற்குத் தெரிவிக்கப்பட்டது.","ok_demande":"சிகிச்சையகத்திற்குத் தெரிவிக்கப்பட்டது.","ok_facteur":"எங்களுக்குத் தகவல் கிடைத்தது, நாங்கள் வருகிறோம்.","okSit":"தயவுசெய்து காத்திருக்கவும், அவர் உங்களை அழைக்க வருவார்.","geoTitle":"இருப்பிடம் தேவை","geoP1":"உங்கள் இருப்பிடம் இல்லாமல், நீங்கள் கதவருகே இருக்கிறீர்களா என்பதை எங்களால் சரிபார்க்க முடியாது.","geoP2":"உங்கள் தொலைபேசியில் <b>இருப்பிடம் (Location)</b> இயக்கத்தில் உள்ளதா எனச் சரிபார்க்கவும்.","geoP3":"தயவுசெய்து <b>மணியை அடிக்கவும்</b>, அல்லது மீண்டும் முயன்று “அனுமதி” என்பதை அழுத்தவும்.","retry":"மீண்டும் முயற்சிக்கவும்","loinTitle":"நீங்கள் சிகிச்சையகத்திலிருந்து தொலைவில் இருப்பதாகத் தெரிகிறது","loinP1":"இந்தச் சேவை கதவருகே மட்டுமே செயல்படும்.","loinApprox":"உங்கள் தொலைபேசி <b>தோராயமான</b> இருப்பிடத்தைத் தருகிறது. <b>துல்லியமான இருப்பிடம்</b> (மற்றும் GPS) இயக்கி, மீண்டும் முயற்சிக்கவும்.","loinRing":"நீங்கள் உண்மையில் கதவருகே இருந்தால், தயவுசெய்து <b>மணியை அடிக்கவும்</b>.","errTitle":"செய்தி அனுப்பப்படவில்லை","errRing":"தயவுசெய்து <b>அழைப்பு மணியைப்</b> பயன்படுத்தவும்.","tropVite":"இப்போதுதான் பலர் வருகையைத் தெரிவித்துள்ளனர். ஒரு நிமிடம் காத்திருக்கவும் அல்லது மணியை அடிக்கவும்.","footer":"உங்கள் பெயரும் எண்ணும் சிகிச்சையகத்துக்கு மட்டுமே அனுப்பப்படுகின்றன.","telLabel":"உங்கள் தொலைபேசி எண் (விருப்பத்தேர்வு)","telHint":"அப்பாயின்ட்மென்ட் நிர்ணயிக்க உங்களைத் திரும்ப அழைப்பதற்காக.","telErr":"இந்த எண் சரியானதாகத் தெரியவில்லை. அதைத் திருத்தவும் அல்லது காலியாக விடவும்.","vuMsg":"✅ உங்கள் செய்தி பார்க்கப்பட்டது: நாங்கள் வருகிறோம்!","pasVu":"சில நிமிடங்களில் யாரும் வரவில்லை என்றால், தயவுசெய்து மணியை அடிக்கவும்.","porteTitle":"கதவு திறக்கப்பட்டது!","portePush":"இப்போது கதவைத் தள்ளவும்","porteRate":"கதவு மீண்டும் மூடிக்கொண்டால், தயவுசெய்து மணியை அடிக்கவும்.","privTitle":"உங்கள் தரவு","privText":"உங்களை வரவேற்பதற்காக, சிகிச்சையகம் நீங்கள் வந்த காரணம், உங்கள் பெயர், நீங்கள் கொடுத்தால் உங்கள் தொலைபேசி எண் ஆகியவற்றை மட்டுமே பெறுகிறது. நீங்கள் கதவருகே இருக்கிறீர்களா என்பதைச் சரிபார்க்க மட்டுமே உங்கள் இருப்பிடம் பயன்படுகிறது: அது சேமிக்கப்படுவதில்லை, பகிரப்படுவதும் இல்லை. செய்தி 12 மணி நேரத்துக்குப் பிறகு அழிக்கப்படும். எந்த மருத்துவத் தகவலும் கேட்கப்படுவதில்லை. ஏதேனும் கேள்விக்கு, அல்லது உங்கள் தரவை அழிக்கக் கோர, சிகிச்சையகத்தைத் தொடர்பு கொள்ளவும். நீங்கள் மணியையும் அடிக்கலாம்.","recuMsg":"📱 உங்கள் செய்தி சிகிச்சையகத்தின் தொலைபேசியைச் சென்றடைந்தது.","nonRecu":"செய்தி இன்னும் சிகிச்சையகத்தைச் சென்றடையவில்லை. தயவுசெய்து <b>மணியை அடிக்கவும்</b>.","code":"குறியீடு","distEst":"மதிப்பிடப்பட்ட தூரம்","precision":"துல்லியம்","consultMsg":"⏳ தயவுசெய்து காத்திருக்கவும்: மருத்துவர் தற்போது ஆலோசனையில் உள்ளார்."}};
  var ORDRE_LANGUES = ["fr", "en", "ar", "hi", "ur", "ta", "ro"];
  var langue = "fr";
  function T(cle) { return (I18N[langue] && I18N[langue][cle]) || I18N.fr[cle] || ""; }
  function appliquerLangue(code) {
    if (!I18N[code]) code = "fr";
    langue = code;
    document.documentElement.lang = code;
    document.documentElement.dir = I18N[code]._dir;
    Array.prototype.forEach.call(document.querySelectorAll("[data-t]"), function (el) { el.textContent = T(el.getAttribute("data-t")); });
    Array.prototype.forEach.call(document.querySelectorAll("[data-th]"), function (el) { el.innerHTML = T(el.getAttribute("data-th")); });
    Array.prototype.forEach.call(document.querySelectorAll("#langs button"), function (b) {
      b.className = b.getAttribute("data-lang") === code ? "on" : "";
    });
    if (motif) $("okMsg").textContent = T("ok_" + motif);
    if (!$("send").disabled) $("send").textContent = T("send");
    document.title = T("title");
    try { localStorage.setItem("langue", code); } catch (e) {}
  }
  function langueInitiale() {
    var choisie = null;
    try { choisie = localStorage.getItem("langue"); } catch (e) {}
    if (choisie && I18N[choisie]) return choisie;
    var prefs = (navigator.languages && navigator.languages.length) ? navigator.languages : [navigator.language || "fr"];
    for (var i = 0; i < prefs.length; i++) {
      var c = String(prefs[i]).slice(0, 2).toLowerCase();
      if (I18N[c]) return c;
    }
    return "fr";
  }
  ORDRE_LANGUES.forEach(function (code) {
    var b = document.createElement("button");
    b.type = "button";
    b.setAttribute("data-lang", code);
    b.setAttribute("lang", code);
    b.textContent = I18N[code]._nom;
    b.addEventListener("click", function () { appliquerLangue(code); });
    $("langs").appendChild(b);
  });
  appliquerLangue(langueInitiale());
  // Afficher / masquer un élément (compatible tous navigateurs)
  function cacher(el, masquer) {
    var c = (" " + el.className + " ").replace(/ hidden /g, " ");
    el.className = (masquer ? c + "hidden" : c).replace(/^\\s+|\\s+$/g, "");
  }
  function show(id) {
    ECRANS.forEach(function (s) { cacher($(s), s !== id); });
    window.scrollTo(0, 0);
  }
  function resetBtn() { $("send").disabled = false; $("send").textContent = T("send"); }

  // Appel au serveur compatible avec tous les navigateurs (même anciens)
  function appel(methode, url, corps, cb) {
    var x = new XMLHttpRequest(), fini = false;
    function fin(res) { if (!fini) { fini = true; cb(res); } }
    x.open(methode, url, true);
    x.timeout = 20000;
    x.onload = function () {
      try { fin(JSON.parse(x.responseText)); }
      catch (e) { fin({ etat: "erreur", code: "réponse HTTP " + x.status + " : " + String(x.responseText).slice(0, 60) }); }
    };
    x.onerror = function () { fin({ etat: "erreur", code: "réseau (pas de connexion Internet ?)" }); };
    x.ontimeout = function () { fin({ etat: "erreur", code: "réseau : délai dépassé" }); };
    if (corps) { x.setRequestHeader("Content-Type", "application/json"); x.send(JSON.stringify(corps)); }
    else x.send();
  }

  Array.prototype.forEach.call(document.querySelectorAll(".choice"), function (b) {
    b.addEventListener("click", function () {
      motif = b.getAttribute("data-motif");
      var m = MOTIFS[motif];
      cacher($("nameBlock"), !m.avecNom);
      cacher($("telBlock"), motif !== "demande");
      $("tel").value = "";
      $("tel").style.borderColor = "";
      $("telHint").textContent = T("telHint");
      $("nameHint").textContent = "";
      $("name").value = "";
      $("name").style.borderColor = "";
      show("step2");
      if (m.avecNom) $("name").focus();
      // On commence à chercher la position tout de suite, pendant que la personne tape son nom
      demarrerPosition();
    });
  });
  $("back").addEventListener("click", function () { show("step1"); });
  Array.prototype.forEach.call(document.querySelectorAll("[data-retour]"), function (b) {
    b.addEventListener("click", function () { resetBtn(); show("step1"); });
  });

  $("form").addEventListener("submit", function (e) {
    e.preventDefault();
    var m = MOTIFS[motif];
    var nom = m.avecNom ? $("name").value.replace(/\\s+/g, " ").trim().slice(0, 60) : "";
    // Numéro facultatif : 8 à 15 chiffres, « + » accepté au début
    var tel = motif === "demande" ? $("tel").value.replace(/[\\s.\\-()]/g, "") : "";
    if (tel && !/^\\+?[0-9]{8,15}$/.test(tel)) {
      $("tel").style.borderColor = "var(--err)";
      $("telHint").textContent = T("telErr");
      $("tel").focus();
      return;
    }
    if (m.avecNom && !nom) {
      $("name").style.borderColor = "var(--err)";
      $("nameHint").textContent = T("nameErr");
      $("name").focus();
      return;
    }

    preparerSon();
    $("send").disabled = true;
    $("send").textContent = geo.suffisante ? T("sending") : T("locating");

    obtenirPosition(function (pos, cause) {
      if (!pos) {
        resetBtn();
        $("geoCode").textContent = T("code") + " : position/" + cause; // code technique, pour le cabinet
        show("sGeo");
        return;
      }
      $("send").textContent = T("sending");
      appel("POST", "/api/arrivee", {
        motif: motif, nom: nom, tel: tel, langue: langue,
        lat: pos.coords.latitude, lng: pos.coords.longitude, acc: pos.coords.accuracy
      }, function (res) {
        resetBtn();
        if (res.etat === "ok") {
          $("okMsg").textContent = T("ok_" + motif);
          cacher($("okSit"), motif === "facteur"); // « il viendra vous chercher » : pas pour le facteur
          show("sOk");
          if (res.suivi && res.id) suivre(res.id);
        } else if (res.etat === "trop_loin") loin(res);
        else if (res.etat === "position_manquante") { $("geoCode").textContent = T("code") + " : position/serveur"; show("sGeo"); }
        else if (res.etat === "trop_vite") erreur(T("tropVite"), "limite anti-abus");
        else erreur(null, res.code || res.etat || "inconnu");
      });
    });
  });

  // ---------------- Localisation fiable et sans attente ----------------
  // - Démarre dès l'ouverture de la page si la localisation est déjà autorisée,
  //   sinon dès le choix du motif (pendant que la personne tape son nom).
  // - Deux demandes en parallèle : une rapide (Wi-Fi / antennes) et une GPS.
  //   L'échec de l'une n'arrête JAMAIS l'autre (en « approximatif », Chrome peut
  //   refuser la demande GPS précise alors que la demande rapide fonctionne).
  // - Une erreur passagère (« pas encore de position ») relance la demande au lieu d'abandonner.
  // - On ne conclut « refusé » que si les DEUX demandes ont été refusées.
  var ZONE = { lat: __LAT__, lng: __LNG__, rayon: ${CONFIG.rayonMetres}, marge: ${CONFIG.margeErreurMaxMetres} };
  var ATTENTE_MAX_MS = 3000;   // on a une position mais pas suffisante : on attend au plus 3 s puis le serveur tranche
  var ABANDON_MS = 20000;      // aucune position du tout après 20 s : on abandonne
  var geo = {
    meilleure: null, suffisante: false, actif: false, debut: 0,
    refusRapide: false, refusGps: false, derniereErreur: "",
    idGps: null, minuteurs: [], attente: null
  };

  function distanceZone(p) {
    var R = 6371000, rad = Math.PI / 180;
    var dLat = (p.coords.latitude - ZONE.lat) * rad, dLon = (p.coords.longitude - ZONE.lng) * rad;
    var a = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(ZONE.lat * rad) * Math.cos(p.coords.latitude * rad) * Math.pow(Math.sin(dLon / 2), 2);
    return 2 * R * Math.asin(Math.sqrt(a));
  }
  function suffit(p) {
    var acc = p.coords.accuracy || 0;
    var tolerance = acc >= 1000 ? ZONE.marge : Math.min(acc, ZONE.marge); // même règle que le serveur
    return distanceZone(p) - tolerance <= ZONE.rayon;
  }
  function refuse() { return geo.refusRapide && geo.refusGps; }
  function signaler() { if (geo.attente) geo.attente(); }

  function arreterPosition() {
    geo.actif = false;
    if (geo.idGps !== null) { try { navigator.geolocation.clearWatch(geo.idGps); } catch (e) {} }
    geo.idGps = null;
    geo.minuteurs.forEach(clearTimeout);
    geo.minuteurs = [];
  }
  function plusTard(fn, ms) { geo.minuteurs.push(setTimeout(function () { if (geo.actif) fn(); }, ms)); }

  function recevoir(p) {
    if (!p || !p.coords || geo.suffisante) return;
    if (suffit(p)) { geo.meilleure = p; geo.suffisante = true; arreterPosition(); }
    else if (!geo.meilleure || p.coords.accuracy < geo.meilleure.coords.accuracy) geo.meilleure = p;
    signaler();
  }
  function nomErreur(e) {
    return !e ? "inconnue" : e.code === 1 ? "refusée" : e.code === 2 ? "indisponible" : e.code === 3 ? "délai dépassé" : "erreur " + e.code;
  }

  // Demande rapide, relancée tant qu'elle n'est pas refusée
  function demandeRapide() {
    try {
      navigator.geolocation.getCurrentPosition(recevoir, function (e) {
        geo.derniereErreur = "rapide : " + nomErreur(e);
        if (e && e.code === 1) { geo.refusRapide = true; signaler(); return; }
        plusTard(demandeRapide, 1500); // erreur passagère : on réessaie
      }, { enableHighAccuracy: false, maximumAge: 300000, timeout: 10000 });
    } catch (e) { geo.refusRapide = true; geo.derniereErreur = "rapide : exception"; signaler(); }
  }
  // Suivi GPS, relancé après une erreur passagère
  function suiviGps() {
    try {
      geo.idGps = navigator.geolocation.watchPosition(recevoir, function (e) {
        geo.derniereErreur = "GPS : " + nomErreur(e);
        if (geo.idGps !== null) { try { navigator.geolocation.clearWatch(geo.idGps); } catch (x) {} geo.idGps = null; }
        if (e && e.code === 1) { geo.refusGps = true; signaler(); return; }
        plusTard(suiviGps, 2000);
      }, { enableHighAccuracy: true, maximumAge: 60000, timeout: 20000 });
    } catch (e) { geo.refusGps = true; geo.derniereErreur = "GPS : exception"; signaler(); }
  }

  function demarrerPosition() {
    if (!navigator.geolocation || geo.suffisante) return;
    if (geo.actif && !refuse()) return; // déjà en cours
    arreterPosition();
    geo.actif = true;
    geo.debut = Date.now();
    geo.refusRapide = false;
    geo.refusGps = false;
    demandeRapide();
    suiviGps();
    plusTard(arreterPosition, 120000); // économise la batterie après 2 minutes
  }

  function obtenirPosition(cb) {
    var fini = false, minuteurs = [];
    function terminer(p) {
      if (fini) return;
      fini = true;
      geo.attente = null;
      minuteurs.forEach(clearTimeout);
      cb(p, p ? "" : (refuse() ? "refusée" : geo.derniereErreur || "aucune réponse du téléphone"));
    }
    function verifier() {
      if (geo.suffisante) return terminer(geo.meilleure);
      if (refuse() && !geo.meilleure) return terminer(null);
      var ecoule = Date.now() - geo.debut;
      if (geo.meilleure && (ecoule >= ATTENTE_MAX_MS || refuse())) return terminer(geo.meilleure);
    }
    if (!navigator.geolocation) return cb(null, "navigateur sans localisation");
    if (!geo.suffisante && (!geo.actif || refuse())) demarrerPosition();
    geo.attente = verifier;
    verifier();
    if (fini) return;
    var ecoule = Date.now() - geo.debut;
    minuteurs.push(setTimeout(verifier, Math.max(0, ATTENTE_MAX_MS - ecoule) + 10));
    minuteurs.push(setTimeout(function () { terminer(geo.meilleure); }, Math.max(5000, ABANDON_MS - ecoule)));
  }

  // Si la localisation est déjà autorisée (visiteur déjà venu), on la lance dès l'ouverture
  try {
    if (navigator.permissions && navigator.permissions.query) {
      navigator.permissions.query({ name: "geolocation" }).then(function (s) {
        if (s && s.state === "granted") demarrerPosition();
      }, function () {});
    }
  } catch (e) {}

  // Suivi de l'alerte : la page demande au serveur toutes les secondes (puis 5 s après 3 min) si
  // le praticien a répondu « J'arrive » dans l'appli ou ouvert la porte.
  // « Message bien reçu » dès que le téléphone du cabinet a reçu l'alerte ; s'il ne l'a pas reçue
  // au bout de 45 secondes, invitation à sonner tout de suite. Sans réponse au bout de 5 minutes,
  // invitation à sonner aussi. Arrêt après 15 minutes.
  var suiviMinuteur = null;
  function suivre(id) {
    var debut = Date.now();
    clearTimeout(suiviMinuteur);
    cacher($("vuMsg"), true);
    cacher($("vuMin"), true);
    cacher($("pasVu"), true);
    cacher($("recuMsg"), true);
    cacher($("nonRecu"), true);
    cacher($("consultMsg"), true);
    function tour() {
      appel("GET", "/api/etat?id=" + id, null, function (r) {
        var etat = r && r.etat;
        if (etat === "ouvert") { porteOuverte(id); return; }
        if (etat === "recu" || etat === "vu" || etat === "consultation") cacher($("nonRecu"), true);
        cacher($("consultMsg"), etat !== "consultation");
        if (etat === "consultation") { cacher($("recuMsg"), true); cacher($("vuMsg"), true); cacher($("vuMin"), true); cacher($("pasVu"), true); }
        if (etat === "recu") cacher($("recuMsg"), false);
        if (etat === "vu") { cacher($("pasVu"), true); cacher($("recuMsg"), true); cacher($("vuMsg"), false); }
        if (etat === "vu" && r.minutes > 0 && r.minutes <= 30) { $("vuMin").textContent = "\u23F1 " + r.minutes + " min"; cacher($("vuMin"), false); }
        var ecoule = Date.now() - debut;
        if (etat === "attente" && ecoule > 45000) cacher($("nonRecu"), false);
        if (etat !== "vu" && etat !== "consultation" && ecoule > 5 * 60000) cacher($("pasVu"), false);
        if (ecoule < 15 * 60000) suiviMinuteur = setTimeout(tour, ecoule < 3 * 60000 ? 1000 : 5000);
      });
    }
    suiviMinuteur = setTimeout(tour, 1000);
  }

  // La porte vient d'être ouverte : tout l'écran passe au vert, le téléphone vibre et bipe.
  // L'écran vert arrive dès que la serrure a ACCEPTÉ l'ordre : pendant 30 s, la page vérifie encore ;
  // si la serrure n'a finalement pas confirmé, « Si la porte s'est refermée, merci de sonner »
  // s'affiche tout de suite (sinon au bout de 20 s, comme avant).
  function porteOuverte(id) {
    show("sPorte");
    document.body.className = "vert";
    try { if (navigator.vibrate) navigator.vibrate([400, 150, 400, 150, 800]); } catch (e) {}
    bip();
    var rate = setTimeout(function () { cacher($("porteRate"), false); }, 20000);
    var debutVert = Date.now();
    function verifier() {
      appel("GET", "/api/etat?id=" + id, null, function (r) {
        // Repassée en attente (pas une simple panne réseau) : la porte ne s'est pas ouverte.
        if (r && (r.etat === "attente" || r.etat === "recu" || r.etat === "vu" || r.etat === "consultation")) { clearTimeout(rate); cacher($("porteRate"), false); return; }
        if (Date.now() - debutVert < 30000) suiviMinuteur = setTimeout(verifier, 1000);
      });
    }
    if (id) suiviMinuteur = setTimeout(verifier, 1000);
  }
  var son = null;
  function preparerSon() {
    try {
      var AC = window.AudioContext || window.webkitAudioContext;
      if (AC && !son) son = new AC();
      if (son && son.resume) son.resume();
    } catch (e) { son = null; }
  }
  function bip() {
    if (!son) return;
    try {
      [0, 0.35, 0.7].forEach(function (decalage) {
        var o = son.createOscillator(), g = son.createGain();
        o.frequency.value = 880;
        g.gain.value = 0.25;
        o.connect(g); g.connect(son.destination);
        o.start(son.currentTime + decalage);
        o.stop(son.currentTime + decalage + 0.2);
      });
    } catch (e) {}
  }

  function erreur(message, code) {
    if (message) $("errMsg").textContent = message;
    else $("errMsg").innerHTML = T("errRing");
    $("errCode").textContent = code ? T("code") + " : " + code : "";
    show("sErr");
  }

  function loin(res) {
    var t = "";
    if (typeof res.distance === "number") {
      t = T("distEst") + " : " + formatM(res.distance) + " (" + T("precision") + " ± " + formatM(res.precision) + ")";
    }
    $("loinDiag").textContent = t;
    cacher($("loinApprox"), !(res.precision > 500));
    show("sLoin");
  }
  function formatM(m) { return m >= 1000 ? (m / 1000).toFixed(1).replace(".", ",") + " km" : Math.round(m) + " m"; }
</script>
</body>
</html>`;
