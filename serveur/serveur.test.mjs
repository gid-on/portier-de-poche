// Tests automatiques du serveur Cloudflare. Lancer : node serveur/serveur.test.mjs
// Firebase et Google sont simulés : rien ne sort de l'ordinateur.
import { DatabaseSync } from "node:sqlite";
import { webcrypto as wc } from "node:crypto";
const RealDate = Date;
let decalage = 0, base0 = new RealDate("2026-11-30T09:00:00Z").getTime();
class FakeDate extends RealDate {
  constructor(...a) { if (a.length) super(...a); else super(base0 + decalage); }
  static now() { return base0 + decalage; }
}
globalThis.Date = FakeDate;
// Le serveur (cloudflare-worker.js) est copié en .mjs dans un dossier temporaire pour être chargé par Node.
import { copyFileSync, mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, dirname } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
const ici = dirname(fileURLToPath(import.meta.url));
const copie = join(mkdtempSync(join(tmpdir(), "worker-")), "worker.mjs");
copyFileSync(join(ici, "cloudflare-worker.js"), copie);
const MODULE = await import(pathToFileURL(copie).href);
const PAGE_ETEINTE = MODULE.CONFIG.pagePatient === false; // réglage en service, vérifié plus bas
MODULE.CONFIG.pagePatient = true; // la page de l'affiche reste testée : elle doit remarcher si on la rallume
MODULE.CONFIG.imageVideo = false;
MODULE.CONFIG.renvoiMs = 0; // allumé seulement dans son propre test
const W = MODULE.default;
const S = wc.subtle;
const enc = new TextEncoder(), dec = new TextDecoder();
const b64 = (u) => Buffer.from(u).toString("base64");
const deB64 = (s) => new Uint8Array(Buffer.from(s, "base64"));
const b64url = (s) => new Uint8Array(Buffer.from(s.replace(/-/g, "+").replace(/_/g, "/"), "base64"));

// ---- faux D1 ----
function fakeD1() {
  const db = new DatabaseSync(":memory:");
  return { async batch(l) { const o = []; for (const st of l) o.push(await st.run()); return o; }, prepare(sql) {
    let args = [];
    const st = { bind(...a) { args = a; return st; },
      async run() { const r = db.prepare(sql).run(...args); return { meta: { changes: r.changes } }; },
      async first() { return db.prepare(sql).get(...args) ?? null; },
      async all() { return { results: db.prepare(sql).all(...args) }; } };
    return st;
  }, _db: db };
}

// ---- faux compte de service Firebase (clé RSA générée pour le test) ----
const rsa = await S.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
const pem = "-----BEGIN PRIVATE KEY-----\n" + b64(new Uint8Array(await S.exportKey("pkcs8", rsa.privateKey))).replace(/(.{64})/g, "$1\n") + "\n-----END PRIVATE KEY-----\n";
const COMPTE = JSON.stringify({ type: "service_account", project_id: "porte-test", client_email: "fcm@porte-test.iam.gserviceaccount.com", private_key: pem });

// ---- faux Google (jeton d'accès) + faux Firebase ----
let jwtRecus = [], envoisFcm = [], fcmMode = {}; // fcmMode[token] = "panne" | "desinstalle"
globalThis.fetch = async (url, opt = {}) => {
  url = String(url);
  if (url === "https://oauth2.googleapis.com/token") {
    const p = new URLSearchParams(opt.body);
    const [h, c, s] = p.get("assertion").split(".");
    const valide = await S.verify("RSASSA-PKCS1-v1_5", rsa.publicKey, b64url(s), enc.encode(h + "." + c));
    jwtRecus.push({ valide, grant: p.get("grant_type"), corps: JSON.parse(dec.decode(b64url(c))) });
    return valide ? new Response(JSON.stringify({ access_token: "acces-" + jwtRecus.length, expires_in: 3599 })) : new Response("{}", { status: 400 });
  }
  if (url === "https://fcm.googleapis.com/v1/projects/porte-test/messages:send") {
    const m = JSON.parse(opt.body).message;
    envoisFcm.push({ auth: opt.headers.authorization, m });
    if (fcmMode[m.token] === "panne") return new Response("erreur", { status: 503 });
    if (fcmMode[m.token] === "introuvable") return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    if (fcmMode[m.token] === "desinstalle") return new Response(JSON.stringify({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }), { status: 404 });
    return new Response(JSON.stringify({ name: "projects/porte-test/messages/1" }));
  }
  const mImou = /^https:\/\/(openapi-[a-z]+\.easy4ip\.com)\/openapi\/([A-Za-z0-9./]+)$/.exec(url);
  if (mImou) {
    const corps = JSON.parse(opt.body);
    const sys = corps.system;
    const motDePasse = Buffer.from(await S.digest("SHA-256", enc.encode(IMOU.secret))).toString("hex");
    const k = await S.importKey("raw", enc.encode(motDePasse), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
    const attendue = b64(new Uint8Array(await S.sign("HMAC", k, enc.encode("time:" + sys.time + ",nonce:" + sys.nonce + ",appSecret:" + IMOU.secret))));
    IMOU.appels.push({ hote: mImou[1], methode: mImou[2], params: corps.params, signeOk: sys.sign === attendue && sys.appId === IMOU.appId && sys.ver === "1.0" && typeof sys.time === "number" && !!corps.id });
    if (mImou[1] !== IMOU.hote) return new Response(JSON.stringify({ result: { code: "OP1009", msg: "account not in this data center" } }));
    if (sys.sign !== attendue) return new Response(JSON.stringify({ result: { code: "SN1004", msg: "sign error" } }));
    if (mImou[2] === "accessToken") return new Response(JSON.stringify({ result: { code: "0", data: { accessToken: "At_test", expireTime: 259176 } } }));
    if (corps.params.token !== "At_test") return new Response(JSON.stringify({ result: { code: "TK1002", msg: "token" } }));
    if (mImou[2] === "setMessageCallback") { IMOU.abonnement = { ...corps.params }; return new Response(JSON.stringify({ result: { code: "0", msg: "ok" } })); }
    if (IMOU.direct && mImou[2] === "bindDeviceLive") return new Response(JSON.stringify({ result: IMOU.direct.refus ? { code: "13202", msg: "no 123 permission" } : { code: "0", data: { liveToken: "jeton-direct", streams: [{ hls: "http://hls.example.imou.com:8888/SERIE/a.m3u8", coverUrl: "" }] } } }));
    if (IMOU.direct && mImou[2] === "getLiveStreamInfo") return new Response(JSON.stringify({ result: { code: "0", data: { streams: [{ streamId: 0, hls: "https://hls.example.imou.com:8890/SERIE/hd.m3u8" }, { streamId: 1, hls: "https://hls.example.imou.com:8890/SERIE/a.m3u8" }] } } }));
    if (IMOU.direct && mImou[2] === "unbindLive") return new Response(JSON.stringify({ result: { code: IMOU.direct.coince ? "LV1020" : "0" } }));
    if (mImou[2] === "v2/device.status.get") return new Response(JSON.stringify({ result: { code: "0", data: { deviceId: corps.params.deviceId, online: IMOU.online } } }));
    if (mImou[2] === "getMessageCallback" && IMOU.panne) return new Response("", { status: 500 });
    if (mImou[2] === "getMessageCallback") return new Response(JSON.stringify({ result: { code: "0", data: IMOU.abonnement || { status: "off" } } }));
  }
  throw new Error("fetch inattendu " + url);
};
const IMOU = { appId: "lc-test-appid", secret: "secret-imou-de-test", hote: "openapi-fk.easy4ip.com", appels: [], abonnement: null, online: 4, panne: false };

// ---- faux téléphone (même calcul que CryptoAlertes.kt) ----
async function telephone() {
  const k = await S.generateKey({ name: "X25519" }, true, ["deriveBits"]);
  const pub = new Uint8Array(await S.exportKey("raw", k.publicKey));
  return { k, pub, cle: b64(pub) };
}
async function dechiffrer(tel, data) {
  const ephPub = deB64(data.e);
  const eph = await S.importKey("raw", ephPub, { name: "X25519" }, false, []);
  const secret = await S.deriveBits({ name: "X25519", public: eph }, tel.k.privateKey, 256);
  const ikm = await S.importKey("raw", secret, "HKDF", false, ["deriveKey"]);
  const sel = new Uint8Array([...ephPub, ...tel.pub]);
  const cle = await S.deriveKey({ name: "HKDF", hash: "SHA-256", salt: sel, info: enc.encode("porte-cabinet/alerte/v1") }, ikm, { name: "AES-GCM", length: 256 }, false, ["decrypt"]);
  const clair = await S.decrypt({ name: "AES-GCM", iv: deB64(data.n), additionalData: enc.encode("v1|" + data.type) }, cle, deB64(data.c));
  return JSON.parse(dec.decode(clair));
}

const env = { FCM_COMPTE_SERVICE: COMPTE, CODE_INSCRIPTION: "code-secret-de-test", POSITION_CABINET: "48.85837, 2.294481", DB: fakeD1() }; // position inventée : la tour Eiffel
let attentes = [];
const ctx = { waitUntil: (p) => attentes.push(p) };
const ok = []; let echecs = 0;
function verif(nom, cond, info) { if (cond) ok.push(nom); else { echecs++; console.log("❌", nom, info ?? ""); } }
const req = (path, init, e = env) => W.fetch(new Request("https://x.dev" + path, init), e, ctx);
const post = (path, corps, entetes = {}, e = env) => req(path, { method: "POST", headers: entetes, body: JSON.stringify(corps) }, e);
const arrivee = (corps, ip = "1.1.1.1", e = env, entetes = {}) => post("/api/arrivee", { motif: "rdv", nom: "Marie Dupont", lat: 48.85837, lng: 2.294481, acc: 20, langue: "ar", ...corps }, { "cf-connecting-ip": ip, ...entetes }, e).then(r => r.json());
const etat = (id) => req("/api/etat?id=" + id).then(r => r.json());
const appli = (chemin, jeton, corps = {}) => post(chemin, corps, { authorization: "Bearer " + jeton });
const relier = (tel, code = "code-secret-de-test", token = "jeton-firebase-" + tel.cle.slice(0, 10).replace(/[^A-Za-z0-9]/g, "x")) =>
  post("/api/appareil/inscrire", { code, token, cle: tel.cle, nom: "Téléphone de test" });
const colonnes = (t) => env.DB._db.prepare("SELECT name FROM pragma_table_info('" + t + "')").all().map(c => c.name);

// 1. Sans téléphone relié : l'alerte ne peut pas partir (le patient est invité à sonner)
let r = await arrivee({});
verif("sans téléphone : erreur envoi", r.etat === "erreur" && r.code === "envoi", r);

// 2. Relier un téléphone
const telephone1 = await telephone();
let x = await relier(telephone1, "mauvais-code-123");
verif("inscription : mauvais code refusé (403)", x.status === 403);
x = await relier(telephone1);
const jeton1 = (await x.json()).jeton;
verif("inscription : jeton reçu", x.status === 200 && /^[A-Za-z0-9_-]{40,}$/.test(jeton1), jeton1);
const ligne = env.DB._db.prepare("SELECT * FROM appareils").get();
verif("inscription : le serveur ne garde que l'empreinte du jeton", ligne.jeton !== jeton1 && /^[0-9a-f]{64}$/.test(ligne.jeton));
verif("inscription : clé invalide refusée", (await post("/api/appareil/inscrire", { code: "code-secret-de-test", token: "jeton-firebase-abcdefghij", cle: b64(new Uint8Array(16)) })).status === 400);

// 3. Arrivée : message chiffré, lisible seulement par le téléphone
envoisFcm = [];
decalage += 61000;
r = await arrivee({});
verif("arrivée ok + suivi", r.etat === "ok" && r.suivi && /^[0-9a-f]{32}$/.test(r.id), r);
const id1 = r.id;
verif("connexion Google : JWT signé RS256 valide", jwtRecus.length === 1 && jwtRecus[0].valide && jwtRecus[0].corps.scope === "https://www.googleapis.com/auth/firebase.messaging" && jwtRecus[0].grant === "urn:ietf:params:oauth:grant-type:jwt-bearer");
const m1 = envoisFcm[0].m;
verif("FCM : priorité haute, bon téléphone", envoisFcm.length === 1 && m1.android.priority === "HIGH" && m1.token === ligne.token && envoisFcm[0].auth === "Bearer acces-1");
verif("FCM : uniquement des champs chiffrés", JSON.stringify(Object.keys(m1.data).sort()) === JSON.stringify(["c", "e", "n", "type", "v"]) && !JSON.stringify(m1).includes("Marie"));
const c1 = await dechiffrer(telephone1, m1.data);
verif("déchiffré par le téléphone", c1.id === id1 && c1.motif === "rdv" && c1.nom === "Marie Dupont" && c1.langue === "ar" && c1.t === Date.now(), c1);
const autre = await telephone();
verif("illisible pour un autre téléphone", await dechiffrer(autre, m1.data).then(() => false, () => true));
verif("illisible si le type est changé (alerte → test)", await dechiffrer(telephone1, { ...m1.data, type: "test" }).then(() => false, () => true));
verif("état : attente", (await etat(id1)).etat === "attente");
verif("base : aucune colonne nom / téléphone", !colonnes("arrivees").some(c => /nom|name|tel|phone/i.test(c)));

// 4. Doublon : même personne dans la minute → pas de 2e alerte, même suivi
envoisFcm = [];
r = await arrivee({});
verif("doublon : pas de nouvel envoi, même suivi", r.doublon && r.id === id1 && envoisFcm.length === 0, r);
verif("jeton Google réutilisé", jwtRecus.length === 1);
// 4 bis. Même connexion, AUTRE personne : c'est une nouvelle arrivée (couple, Wi-Fi partagé)
r = await arrivee({ nom: "Jean Dupont" });
verif("même connexion, autre nom : nouvelle alerte", r.etat === "ok" && !r.doublon && r.id !== id1 && envoisFcm.length === 1, r);
const idJean = r.id;
r = await arrivee({ nom: "Luc Dupont" });
verif("même connexion : 3e personne acceptée", r.etat === "ok" && !r.doublon);
await appli("/api/app/ouvert", jeton1, { ids: [r.id] });
r = await arrivee({ nom: "Inventé Nom" });
verif("même connexion : 4e nom en 5 min refusé", r.etat === "trop_vite", r);
// Après la porte ouverte, la même personne qui renvoie = nouvelle arrivée (porte refermée)
await appli("/api/app/ouvert", jeton1, { ids: [idJean] });
decalage += 5 * 60000 + 1000;
envoisFcm = [];
r = await arrivee({ nom: "Jean Dupont" });
verif("après 5 min : la connexion peut de nouveau prévenir", r.etat === "ok" && !r.doublon, r);
await appli("/api/app/ouvert", jeton1, { ids: [r.id] });
r = await arrivee({ nom: "Jean Dupont" });
verif("porte déjà ouverte : renvoi = nouvelle alerte", r.etat === "ok" && !r.doublon, r);
await appli("/api/app/ouvert", jeton1, { ids: [r.id] });
envoisFcm = [];

// 5. Origine : une autre page ne peut pas déclencher d'alerte
r = await arrivee({}, "3.3.3.3", env, { origin: "https://piege.example" });
verif("autre site refusé", r.etat === "erreur" && r.code === "origine");
r = await arrivee({ nom: "Paul" }, "3.3.3.3", env, { origin: "https://x.dev" });
verif("même site accepté", r.etat === "ok");
// Position
r = await arrivee({ lat: 48.95, lng: 2.29, acc: 10 }, "4.4.4.4");
verif("trop loin", r.etat === "trop_loin");
r = await arrivee({ lat: undefined }, "4.4.4.4");
verif("position manquante", r.etat === "position_manquante");

const pg0 = await (await req("/")).text();
// 5 bis. Reçu : le téléphone confirme la réception → la page affiche « Message bien reçu »
verif("reçu : avant, en attente", (await etat(id1)).etat === "attente");
x = await appli("/api/app/recu", jeton1, { id: id1 });
verif("reçu : état recu", x.status === 200 && (await etat(id1)).etat === "recu");
verif("reçu : identifiant invalide refusé", (await appli("/api/app/recu", jeton1, { id: "x" })).status === 400);
verif("reçu : sans jeton refusé", (await post("/api/app/recu", { id: id1 })).status === 401);
verif("page : textes reçu / sonner dans les 7 langues", (() => { const m = /var I18N = (\{.*?\});\n/.exec(pg0); const d = JSON.parse(m[1]);
  return Object.keys(d).length === 7 && Object.values(d).every(l => l.recuMsg && l.nonRecu); })());

// 6. J'arrive (5 min) → la page du patient l'affiche
x = await appli("/api/app/reponse", jeton1, { id: id1, minutes: 5 });
let e1 = await etat(id1);
verif("J'arrive : vu + minutes", x.status === 200 && e1.etat === "vu" && e1.minutes === 5, e1);
verif("J'arrive : minutes invalides refusées", (await appli("/api/app/reponse", jeton1, { id: id1, minutes: 99 })).status === 400);
verif("J'arrive : faux jeton refusé", (await appli("/api/app/reponse", "faux-jeton-faux-jeton-faux", { id: id1, minutes: 2 })).status === 401);
verif("J'arrive : sans jeton refusé", (await post("/api/app/reponse", { id: id1, minutes: 2 })).status === 401);

// 7. Porte ouverte → écran vert
x = await appli("/api/app/ouvert", jeton1, { ids: [id1] });
verif("ouvert", x.status === 200 && (await etat(id1)).etat === "ouvert");
verif("ouvert : liste invalide refusée", (await appli("/api/app/ouvert", jeton1, { ids: ["../x"] })).status === 400);
verif("ouvert : faux jeton refusé", (await appli("/api/app/ouvert", "faux-jeton-faux-jeton-faux", { ids: [id1] })).status === 401);

// 7 bis. Écran vert envoyé dès « commande acceptée », puis la serrure ne confirme pas : correction
x = await appli("/api/app/ratee", jeton1, { ids: [id1] });
verif("porte pas ouverte : la personne repasse en attente", x.status === 200 && (await etat(id1)).etat === "recu");
x = await appli("/api/app/ratee", jeton1, { ids: [id1] });
verif("correction en double : sans effet", x.status === 200 && (await etat(id1)).etat === "recu");
verif("correction : liste invalide refusée", (await appli("/api/app/ratee", jeton1, { ids: ["../x"] })).status === 400);
verif("correction : faux jeton refusé", (await appli("/api/app/ratee", "faux-jeton-faux-jeton-faux", { ids: [id1] })).status === 401);
verif("correction : sans jeton refusée", (await post("/api/app/ratee", { ids: [id1] })).status === 401);
await appli("/api/app/reponse", jeton1, { id: id1, minutes: 2 });
x = await appli("/api/app/ratee", jeton1, { ids: [id1] });
verif("correction : ne touche pas un « J'arrive »", (await etat(id1)).etat === "vu", await etat(id1));
// 7 ter. « Plus tard » : « Merci de patienter, le praticien est en consultation »
x = await appli("/api/app/consultation", jeton1, { id: id1 });
verif("plus tard : la page affiche « en consultation »", x.status === 200 && (await etat(id1)).etat === "consultation", await etat(id1));
await appli("/api/app/reponse", jeton1, { id: id1, minutes: 3 });
verif("« J'arrive » après « plus tard » : possible", (await etat(id1)).etat === "vu");
await appli("/api/app/consultation", jeton1, { id: id1 });
verif("consultation : identifiant invalide refusé", (await appli("/api/app/consultation", jeton1, { id: "../x" })).status === 400);
verif("consultation : faux jeton refusé", (await appli("/api/app/consultation", "faux-jeton-faux-jeton-faux", { id: id1 })).status === 401);
await appli("/api/app/ouvert", jeton1, { ids: [id1] });
verif("ouvert après coup : écran vert", (await etat(id1)).etat === "ouvert");
await appli("/api/app/consultation", jeton1, { id: id1 });
verif("consultation après ouverture : sans effet", (await etat(id1)).etat === "ouvert");

// 8. Rappel au bout de 2 minutes si personne n'a répondu
decalage += 61000;
r = await arrivee({ motif: "facteur" }, "5.5.5.5");
const id2 = r.id;
await appli("/api/app/recu", jeton1, { id: id2 }); // reçu mais pas de réponse : rappel quand même
await appli("/api/app/consultation", jeton1, { id: id2 }); // « plus tard » : rappel 3 min après
envoisFcm = [];
let t = await MODULE.tachePlanifiee(env);
verif("pas de rappel avant 2 min", t.rappels === 0 && envoisFcm.length === 0);
decalage += 2 * 60000 + 1000;
t = await MODULE.tachePlanifiee(env);
const idsRappel = () => Promise.all(envoisFcm.filter(a => a.m.data.type === "rappel").map(a => dechiffrer(telephone1, a.m.data).then(c => c.id)));
verif("plus tard : pas de rappel au bout de 2 min", !(await idsRappel()).includes(id2));
envoisFcm = [];
decalage += 60000;
t = await MODULE.tachePlanifiee(env);
const rappeles = await Promise.all(envoisFcm.filter(a => a.m.data.type === "rappel").map(a => dechiffrer(telephone1, a.m.data).then(c => c.id)));
verif("rappel : alertes sans réponse seulement (pas celle ouverte)", rappeles.includes(id2) && !rappeles.includes(id1) && t.rappels === rappeles.length, rappeles);
t = await MODULE.tachePlanifiee(env);
verif("pas de 2e rappel", t.rappels === 0);
await appli("/api/app/consultation", jeton1, { id: id2 }); // « Plus tard » sur le rappel lui-même
decalage += 2 * 60000; t = await MODULE.tachePlanifiee(env);
const r2 = t.rappels; decalage += 61000; t = await MODULE.tachePlanifiee(env);
verif("plus tard sur un rappel : resonne encore 3 min après", r2 === 0 && t.rappels === 1, [r2, t.rappels]);
// Renvoi si le téléphone n'a pas confirmé
{
  MODULE.CONFIG.renvoiMs = 5; decalage += 6 * 60000;
  const alertes = () => Promise.all(envoisFcm.filter((e) => e.m.data.type === "alerte").map((e) => dechiffrer(telephone1, e.m.data)));
  envoisFcm = []; attentes = [];
  const a1 = await arrivee({ motif: "facteur" }, "5.5.5.6"); await Promise.all(attentes);
  const e1 = await alertes();
  verif("renvoi : pas reçue → la même alerte repart une fois", e1.length === 2 && e1.every((c) => c.id === a1.id), e1);
  envoisFcm = []; attentes = [];
  const a2 = await arrivee({ motif: "facteur" }, "5.5.5.7"); await appli("/api/app/recu", jeton1, { id: a2.id }); await Promise.all(attentes);
  verif("renvoi : reçue → rien de plus", (await alertes()).length === 1);
  await appli("/api/app/ouvert", jeton1, { ids: [a1.id, a2.id] });
  MODULE.CONFIG.renvoiMs = 0;
}

// 9. Alerte de test : seulement au téléphone qui la demande, marquée test
const telephone2 = await telephone();
const jeton2 = (await (await relier(telephone2)).json()).jeton;
envoisFcm = [];
x = await appli("/api/app/test", jeton2);
verif("test : un seul envoi, au bon téléphone", x.status === 200 && envoisFcm.length === 1 && envoisFcm[0].m.data.type === "test");
const ct = await dechiffrer(telephone2, envoisFcm[0].m.data);
verif("test : contenu", ct.motif === "rdv" && /^[0-9a-f]{32}$/.test(ct.id));
decalage += 3 * 60000;
envoisFcm = [];
await MODULE.tachePlanifiee(env);
verif("test : jamais de rappel", !envoisFcm.some(a => a.m.data.type === "rappel"));

// 10. Deux téléphones reçoivent chacun leur propre message chiffré
decalage += 61000;
envoisFcm = [];
r = await arrivee({ motif: "demande", nom: "Ali", tel: "06 12 34 56 78" }, "6.6.6.6");
verif("2 téléphones : 2 envois", r.etat === "ok" && envoisFcm.length === 2);
const pourTelephone2 = envoisFcm.find(a => a.m.token.includes(telephone2.cle.slice(0, 10).replace(/[^A-Za-z0-9]/g, "x")));
verif("2 téléphones : chacun lit le sien", (await dechiffrer(telephone2, pourTelephone2.m.data)).tel === "0612345678");

// 11. Téléphone désinstallé : retiré automatiquement ; panne Firebase : l'autre reçoit quand même
fcmMode[env.DB._db.prepare("SELECT token FROM appareils WHERE cle = ?").get(telephone2.cle).token] = "desinstalle";
decalage += 61000;
r = await arrivee({}, "7.7.7.7");
verif("désinstallé : retiré, alerte quand même reçue par le praticien", r.etat === "ok" && env.DB._db.prepare("SELECT COUNT(*) AS n FROM appareils").get().n === 1);
fcmMode[ligne.token] = "panne";
decalage += 61000;
r = await arrivee({}, "8.8.8.8");
verif("panne Firebase : erreur (le patient sonne)", r.etat === "erreur" && r.code === "envoi");
fcmMode[ligne.token] = "introuvable";
decalage += 61000;
await arrivee({}, "8.8.8.9");
verif("404 sans UNREGISTERED : le téléphone n'est PAS oublié", env.DB._db.prepare("SELECT COUNT(*) AS n FROM appareils").get().n === 1);
fcmMode = {};

// 13. Anti-abus global : 8 alertes par 5 minutes, gardé dans la base
decalage += 10 * 60000;
let derniere;
for (let i = 0; i < 9; i++) derniere = await arrivee({}, "10.0.0." + i);
verif("9e alerte en 5 min refusée", derniere.etat === "trop_vite", derniere);
verif("anti-abus : pas d'adresse IP en clair", !JSON.stringify(env.DB._db.prepare("SELECT cle FROM abus").all()).includes("10.0.0"));
verif("anti-abus : empreinte avec sel secret (pas le sel public d'avant)", !/ip-cabinet:/.test(readFileSync(join(ici, "cloudflare-worker.js"), "utf8")));

// 13 bis. Envoyées toutes en même temps, les requêtes ne passent pas la limite ensemble
decalage += 10 * 60000;
let rafale = await Promise.all(Array.from({ length: 12 }, (_, i) => arrivee({ nom: "Rafale " + i }, "10.1.0.1")));
verif("rafale d'une même connexion : 3 alertes au plus", rafale.filter((a) => a.etat === "ok").length === 3, rafale.map((a) => a.etat));
decalage += 10 * 60000;
rafale = await Promise.all(Array.from({ length: 20 }, (_, i) => arrivee({}, "10.2.0." + i)));
verif("rafale de 20 connexions : 8 alertes au plus", rafale.filter((a) => a.etat === "ok").length === 8, rafale.map((a) => a.etat));
decalage += 10 * 60000;
for (const motif of ["constructor", "__proto__", "toString", ["facteur"], 5])
  verif("motif inventé refusé : " + motif, (await arrivee({ motif }, "10.3.0.1")).etat === "erreur");
verif("envoi énorme refusé", (await arrivee({ nom: "x".repeat(200000) }, "10.3.0.2")).etat === "erreur");
{
  const p = await req("/"), csp = p.headers.get("content-security-policy"), num = /'nonce-([^']+)'/.exec(csp);
  const html = await p.text();
  verif("page : seul notre script est autorisé", !!num && html.includes('<script nonce="' + num[1] + '">') && !/script-src[^;]*unsafe/.test(csp) && (html.match(/<script/g) || []).length === 1, csp);
  verif("page : numéro différent à chaque visite", (await req("/")).headers.get("content-security-policy") !== csp);
}

// 13 ter. Page de l'affiche éteinte (réglage en service) : rien ne passe par elle, la sonnette n'en dépend pas
verif("page éteinte par défaut", PAGE_ETEINTE);
{
  MODULE.CONFIG.pagePatient = false;
  decalage += 10 * 60000; envoisFcm = [];
  const a = await post("/api/arrivee", { motif: "facteur", lat: 48.85837, lng: 2.294481, acc: 5 }, { "cf-connecting-ip": "10.4.0.1" });
  verif("page éteinte : aucune arrivée acceptée", a.status === 410 && envoisFcm.length === 0, a.status);
  verif("page éteinte : suivi fermé", (await req("/api/etat?id=" + id1)).status === 410);
  const html = await (await req("/")).text();
  verif("page éteinte : invite à sonner, sans script ni position", html.includes("Merci de sonner") && !/<script|latitude|48\.8/.test(html));
  verif("page éteinte : le test depuis l'appli marche", (await appli("/api/app/test", jeton1)).status === 200 && envoisFcm.length === 1);
  MODULE.CONFIG.pagePatient = true;
  // Page rallumée : la position vient de Cloudflare ; absente ou illisible, la page reste éteinte
  const allumee = await (await req("/")).text();
  verif("position : lue dans Cloudflare et donnée à la page", allumee.includes("lat: 48.85837, lng: 2.294481") && !allumee.includes("__L"));
  for (const p of [undefined, "", "Paris", "48.85", "95.1, 2.2", "48.8, 200", "48.8, 2.2; alert(1)"]) {
    const e = { ...env, POSITION_CABINET: p };
    const page = await (await req("/", undefined, e)).text();
    const b = await post("/api/arrivee", { motif: "facteur", lat: 48.85837, lng: 2.294481, acc: 5 }, { "cf-connecting-ip": "10.4.0.2" }, e);
    verif("position « " + p + " » : page éteinte", page.includes("Merci de sonner") && b.status === 410, b.status);
  }
  const source = readFileSync(join(ici, "cloudflare-worker.js"), "utf8");
  verif("aucune position écrite dans le code du serveur", !/\b\d{1,2}\.\d{5,}\b/.test(source));
}

// 14. Inscription : 5 essais par 15 minutes, puis blocage
const espion = await telephone();
let statuts = [];
for (let i = 0; i < 6; i++) statuts.push((await relier(espion, "essai-" + i + "-aaaaaaaa")).status);
verif("inscription : bloquée après 5 essais", JSON.stringify(statuts) === JSON.stringify([403, 403, 403, 403, 403, 429]), statuts);
verif("inscription : même le bon code attend la fin du blocage", (await relier(espion)).status === 429);
const ailleurs = await telephone();
x = await post("/api/appareil/inscrire", { code: "code-secret-de-test", token: "jeton-firebase-ailleurs-xxxxxxxx", cle: ailleurs.cle, nom: "Autre" }, { "cf-connecting-ip": "9.9.9.9" });
verif("inscription : une autre connexion n'est pas bloquée par l'espion", x.status === 200, x.status);
await appli("/api/appareil/supprimer", (await x.json()).jeton);
decalage += 16 * 60000;
verif("inscription : à nouveau possible après 15 min", (await relier(espion)).status === 200);
{
  decalage += 16 * 60000;
  const st = (await Promise.all(Array.from({ length: 15 }, (_, i) => relier(espion, "rafale-" + i + "-aaaaaa")))).map((a) => a.status);
  verif("inscription : 15 codes faux en même temps → 5 comparés, pas plus", st.filter((s) => s === 403).length === 5, st);
  decalage += 16 * 60000;
}
verif("code trop court dans Cloudflare : refus", (await post("/api/appareil/inscrire", { code: "x" }, {}, { ...env, CODE_INSCRIPTION: "court" })).status === 500);

// 15. Délier
// Signe de vie : l'appli renvoie son adresse Firebase, le serveur note l'heure (colonne vu)
x = await appli("/api/appareil/token", jeton1, { token: "nouvelle-adresse-firebase" });
const vuTelephone1 = env.DB._db.prepare("SELECT token, vu FROM appareils WHERE cle = ?").get(telephone1.cle);
verif("signe de vie : adresse et heure enregistrées", x.status === 200 && vuTelephone1.token === "nouvelle-adresse-firebase" && vuTelephone1.vu === Date.now(), vuTelephone1);
x = await appli("/api/appareil/supprimer", jeton1);
verif("délié : jeton n'est plus valable", x.status === 200 && (await appli("/api/app/ouvert", jeton1, { ids: [id1] })).status === 401);

// 16. Nettoyage après 12 h
decalage += 13 * 3600000;
t = await MODULE.tachePlanifiee(env);
verif("nettoyage 12 h", t.effaces > 0 && env.DB._db.prepare("SELECT COUNT(*) AS n FROM arrivees").get().n === 0);

// 17. Page, configuration, erreurs
const pg = await (await req("/")).text();
verif("page: écran vert + 7 langues + minutes", pg.includes('id="sPorte"') && (pg.match(/"porteTitle":/g) || []).length === 7 && pg.includes("/api/etat?id=") && pg.includes('id="vuMin"'));
verif("page: « en consultation » en 7 langues", pg.includes('id="consultMsg"') && (pg.match(/"consultMsg":/g) || []).length === 7 && pg.includes('etat === "consultation"'));
verif("page: mention « Vos données » en 7 langues", pg.includes('id="donnees"') && (pg.match(/"privTitle":/g) || []).length === 7 && (pg.match(/"privText":/g) || []).length === 7);
verif("page: plus aucune trace de Telegram ni ntfy", !/telegram|ntfy/i.test(pg));
{
  // Le script de la page se lit sans erreur de syntaxe (sinon la page du patient ne ferait plus rien).
  const { Script } = await import("node:vm");
  const scripts = [...pg.matchAll(/<script(?![^>]*\bsrc=)[^>]*>([\s\S]*?)<\/script>/g)].map(m => m[1]);
  let syntaxeOk = scripts.length > 0;
  for (const code of scripts) { try { new Script(code); } catch (e) { syntaxeOk = false; console.log(e.message); } }
  verif("page: script sans erreur de syntaxe", syntaxeOk);
  verif("page: après l'écran vert, vérification de la porte (correction possible)", pg.includes("porteOuverte(id)") && pg.includes('r.etat === "recu"'));
  verif("page: suivi toutes les secondes les 3 premières minutes", pg.includes("ecoule < 3 * 60000 ? 1000 : 5000") && pg.includes("setTimeout(tour, 1000)") && pg.includes("setTimeout(verifier, 1000)"));
}
verif("serveur: plus aucun envoi vers ntfy", !/ntfy\.sh/.test(readFileSync(join(ici, "cloudflare-worker.js"), "utf8")));
const rCfg = await arrivee({}, "11.11.11.11", { ...env, FCM_COMPTE_SERVICE: undefined });
verif("erreur: code court sans détail", rCfg.etat === "erreur" && rCfg.code === "configuration" && !("detail" in rCfg));
verif("anciennes adresses Telegram : introuvables", (await req("/telegram/installer")).status === 404 && (await post("/telegram/webhook", {})).status === 404);
verif("état d'un identifiant bidon : attente", (await etat("abc")).etat === "attente");

const { createPrivateKey, createPublicKey } = await import("node:crypto");

x = await appli("/api/appareil/token", "jeton-inconnu-xxxxxxxxxxxxxxxx", { token: "nouvelle-adresse-firebase" });
verif("signe de vie : jeton inconnu refusé (401, l'appli se sait déliée)", x.status === 401);
// Base créée avant la colonne vu : elle est ajoutée sans rien perdre
const ancienne = fakeD1();
ancienne._db.exec("CREATE TABLE appareils (id TEXT PRIMARY KEY, token TEXT NOT NULL, cle TEXT NOT NULL, jeton TEXT NOT NULL UNIQUE, nom TEXT, t INTEGER NOT NULL)");
ancienne._db.exec("INSERT INTO appareils VALUES ('a', 't', 'c', 'j', 'n', 1)");
await req("/api/etat?id=" + "0".repeat(32), {}, { ...env, DB: ancienne });
const colsAnc = ancienne._db.prepare("SELECT name FROM pragma_table_info('appareils')").all().map(c => c.name);
verif("ancienne base : colonne vu ajoutée, téléphone gardé", colsAnc.includes("vu") && ancienne._db.prepare("SELECT COUNT(*) AS n FROM appareils").get().n === 1, colsAnc);

// 19. Contrat commun avec l'appli (serveur/messages.json, lu aussi par ContratMessagesTest)
const contrat = JSON.parse(readFileSync(join(ici, "messages.json"), "utf8"));
const telContrat = await telephone();
const jetonContrat = "jeton-contrat-" + "c".repeat(20);
verif("contrat : téléphone relié", (await relier(telContrat, "code-secret-de-test", jetonContrat)).status === 200);
let ipContrat = 0;
for (const a of contrat.arrivees) {
  decalage += 6 * 60000; envoisFcm = []; ipContrat++;
  const r = await arrivee({ ...a.formulaire, langue: a.formulaire.langue, tel: a.formulaire.tel }, "9.9.9." + ipContrat);
  const envoi = envoisFcm.find((e) => e.m.token === jetonContrat);
  const recu = envoi && await dechiffrer(telContrat, envoi.m.data);
  const attendu = { ...a.message, id: r.id, t: Date.now() };
  verif("contrat : " + a.cas, r.etat === "ok" && envoi.m.data.type === "alerte" &&
    JSON.stringify(recu) === JSON.stringify({ id: attendu.id, motif: attendu.motif, nom: attendu.nom, tel: attendu.tel, langue: attendu.langue, t: attendu.t }),
    { r, recu, attendu: a.message });
}
for (const a of contrat.arriveesRefuseesParLeServeur) {
  decalage += 6 * 60000; envoisFcm = []; ipContrat++;
  const r = await arrivee({ ...a.formulaire, langue: a.formulaire.langue, tel: a.formulaire.tel }, "9.9.9." + ipContrat);
  verif("contrat (refus serveur) : " + a.cas, r.etat === "erreur" && r.code === a.code && envoisFcm.length === 0, r);
}
// Chiffrement : le vecteur du contrat (fabriqué par chiffrerPour) se relit avec la clé fixe ;
// et un message neuf du serveur pour la même clé se relit pareil.
{
  const v = contrat.chiffrement;
  const priv = Buffer.from(v.priveeTelephone, "hex");
  const pkc = createPrivateKey({ key: Buffer.concat([Buffer.from("302e020100300506032b656e04220420", "hex"), priv]), format: "der", type: "pkcs8" });
  const pubC = createPublicKey(pkc).export({ format: "der", type: "spki" }).subarray(-32);
  verif("contrat : clé publique fixe", b64(pubC) === v.publiqueTelephone);
  const telC = { k: { privateKey: await S.importKey("pkcs8", pkc.export({ format: "der", type: "pkcs8" }), { name: "X25519" }, false, ["deriveBits"]) }, pub: new Uint8Array(pubC) };
  const lu = await dechiffrer(telC, { e: v.e, n: v.n, c: v.c, type: v.type });
  verif("contrat : vecteur chiffré relu", JSON.stringify(lu) === v.clair, lu);
  const neuf = await MODULE.chiffrerPour(v.publiqueTelephone, v.type, JSON.parse(v.clair));
  verif("contrat : le serveur chiffre toujours de la même façon", JSON.stringify(await dechiffrer(telC, neuf)) === v.clair);
  // Nouveau vecteur pour serveur/messages.json (si le chiffrement change un jour) : --vecteur
  if (process.argv.includes("--vecteur")) console.log("VECTEUR", JSON.stringify(neuf));
}

// 20. Sonnette Imou (cloud Imou → serveur → appli)
{
  const envI = { ...env, IMOU_APP_ID: IMOU.appId, IMOU_APP_SECRET: IMOU.secret };
  const tel = await telephone();
  const jetonI = "jeton-imou-" + "i".repeat(20);
  const rel = await relier(tel, "code-secret-de-test", jetonI);
  const jTelI = (await rel.json()).jeton;
  const appliI = (corps) => post("/api/app/imou", corps, { authorization: "Bearer " + jTelI }, envI);
  decalage += 10 * 60000;
  // Sans les secrets Imou : rien n'existe
  verif("imou : sans secrets, adresse inconnue", (await post("/api/imou/" + "0".repeat(32), {})).status === 404);
  verif("imou : sans secrets, branchement refusé clairement", (await post("/api/app/imou", { action: "activer" }, { authorization: "Bearer " + jTelI })).status === 409);
  // Branchement depuis l'appli
  verif("imou : branchement sans jeton refusé", (await post("/api/app/imou", { action: "activer" }, {}, envI)).status === 401);
  IMOU.hote = "openapi-sg.easy4ip.com"; // compte sur un autre serveur Imou : le serveur doit le trouver
  attentes = [];
  let rb = await appliI({ action: "activer" });
  let jb = await rb.json();
  verif("imou : branchement : réponse immédiate (Imou peut être lent)", rb.status === 200 && jb.ok && attentes.length === 1, jb);
  const resB = await attentes[0];
  verif("imou : branchement fait en arrière-plan, bon serveur Imou trouvé", resB.ok && resB.hote === "openapi-sg.easy4ip.com", resB);
  verif("imou : toutes les demandes signées comme Imou l'exige", IMOU.appels.length > 0 && IMOU.appels.every((a) => a.signeOk), IMOU.appels);
  const ab = IMOU.abonnement || {};
  const m = /^https:\/\/x\.dev\/api\/imou\/([0-9a-f]{32})$/.exec(ab.callbackUrl || "");
  verif("imou : adresse secrète donnée à Imou, sonneries demandées", ab.status === "on" && !!m && ab.callbackFlag.split(",").includes("capabilityEvent"), ab);
  verif("imou : l'adresse ne contient pas le secret", !String(ab.callbackUrl).includes(IMOU.secret));
  const adresseI = "/api/imou/" + (m ? m[1] : "x");
  const imou = (corps) => post(adresseI, corps, {}, envI);
  verif("imou : mauvaise adresse refusée", (await post("/api/imou/" + "1".repeat(32), {}, {}, envI)).status === 404);
  verif("imou : vérification d'Imou (GET) acceptée", (await req(adresseI, {}, envI)).status === 200);
  // Les cas du contrat
  for (const c of contrat.sonnettes) {
    decalage += 60000; envoisFcm = [];
    const rr = await imou(c.imou);
    const envoi = envoisFcm.find((e) => e.m.token === jetonI);
    const recu = envoi && await dechiffrer(tel, envoi.m.data);
    verif("contrat sonnette : " + c.cas, rr.status === 200 && envoi && envoi.m.data.type === "alerte" && /^[0-9a-f]{32}$/.test(recu.id) && recu.t === Date.now() &&
      JSON.stringify({ motif: recu.motif, nom: recu.nom, tel: recu.tel, langue: recu.langue }) === JSON.stringify(c.message), recu);
  }
  for (const c of contrat.imouIgnores) {
    decalage += 60000; envoisFcm = [];
    const rr = await imou(c.imou);
    verif("contrat imou ignoré : " + c.cas, rr.status === 200 && envoisFcm.length === 0);
  }
  // Un même appui reçu deux fois (deux canaux Imou) : une seule alerte ; un nouvel appui 25 s après : nouvelle alerte
  decalage += 60000; envoisFcm = [];
  await imou(contrat.sonnettes[0].imou); await imou(contrat.sonnettes[0].imou);
  verif("imou : appui reçu deux fois → une seule alerte", envoisFcm.filter((e) => e.m.token === jetonI).length === 1);
  decalage += 25000; envoisFcm = [];
  await imou(contrat.sonnettes[0].imou);
  verif("imou : nouvel appui 25 s après → nouvelle alerte", envoisFcm.filter((e) => e.m.token === jetonI).length === 1);
  // Message illisible : 200 quand même (sinon Imou coupe l'adresse), rien n'est envoyé
  decalage += 60000; envoisFcm = [];
  const rIll = await req(adresseI, { method: "POST", body: "pas du json" }, envI);
  verif("imou : message illisible ignoré sans erreur", rIll.status === 200 && envoisFcm.length === 0);
  // État vu depuis l'appli : branchée + journal (heure, type, photo oui/non, issue), sans identifiant d'appareil
  const je = await (await appliI({ action: "etat" })).json();
  verif("imou : état branchée + journal", je.branchee === true && je.sonneries.length >= 5 && je.sonneries.some((l) => l.type === "call.session.called" && l.issue === "envoyée")
    && je.sonneries.some((l) => l.issue === "doublon") && je.sonneries.some((l) => l.type === "human" && l.issue.startsWith("ignoré")), je);
  verif("imou : le journal ne garde pas l'identifiant de la sonnette", !JSON.stringify(env.DB._db.prepare("SELECT * FROM sonneries").all()).includes("TESTIPC"));
  // Aperçu des messages inconnus : utile pour l'essai, sans numéro d'appareil ni adresse de photo
  await imou({ msgType: "device.property.report", deviceId: "SECRETDEVICE1", properties: { "power.battery.level": 80 }, time: 1673406989, thumbUrl: "https://example.imou.com/p.jpg" });
  const apercu = env.DB._db.prepare("SELECT issue FROM sonneries WHERE type = 'device.property.report'").get();
  verif("imou : aperçu du message inconnu, sans identifiant ni adresse", !!apercu && apercu.issue.includes("power.battery.level") && !apercu.issue.includes("SECRETDEVICE1") && !apercu.issue.includes("example.imou.com"), apercu);
  verif("imou : branchement demande aussi les messages « iot »", IMOU.abonnement.callbackFlag.split(",").includes("iot"));
  verif("imou : délai mesurable (heure Imou gardée)", je.sonneries.some((l) => l.timou === 1673406989000));
  verif("imou : action inconnue refusée", (await appliI({ action: "ouvrir" })).status === 400);
  // Doorbell 3 : le réveil de la sonnette fait sonner tout de suite ; la fin d'appel confirme 30 s après
  {
    const moi = () => envoisFcm.filter((e) => e.m.token === jetonI);
    const reveil = (deviceId = "SONNETTE1") => imou({ msgType: "device.property.report", deviceId, channelId: "0", properties: { "power.battery.info": [{ elecPercent: 91 }] }, time: Math.floor(Date.now() / 1000) });
    const fin = (deviceId = "SONNETTE1") => imou({ ...contrat.sonnettes.find((c) => c.imou.msgType === "call.session.refused").imou, deviceId });
    const sql = (q) => env.DB._db.prepare(q).get();
    const attendre = (ms) => { decalage += ms; envoisFcm = []; };
    const ligne = () => sql("SELECT * FROM sonneries ORDER BY rowid DESC");
    env.DB._db.prepare("DELETE FROM reglages WHERE cle = 'imou-sonnette'").run();
    attendre(6 * 60000);
    verif("imou photo : refusée si personne n'a sonné", (await appliI({ action: "photo" })).status === 409);
    await reveil();
    const c1 = moi()[0] && await dechiffrer(tel, moi()[0].m.data);
    verif("imou réveil : alerte immédiate", moi().length === 1 && c1.motif === "sonnette" && ligne().issue === "réveil · envoyée", ligne());
    // Photo : jamais demandée en direct (elle réveillait la sonnette pour rien, et retardait le visiteur suivant)
    IMOU.appels = [];
    verif("imou photo : pas de vidéo ouverte → pas de photo", (await appliI({ action: "photo", numero: 1 })).status === 502);
    verif("imou photo : la sonnette n'est jamais dérangée", IMOU.appels.length === 0);
    // La fin d'appel ne refait pas sonner, mais confirme : rappel permis 
    attendre(30000); await fin();
    verif("imou réveil : fin d'appel → pas de 2e alerte", envoisFcm.length === 0);
    attendre(95000); await MODULE.tachePlanifiee(envI);
    verif("imou réveil : appel confirmé → rappel après 2 min", moi().some((e) => e.m.data.type === "rappel"));
    verif("imou réveil : appel confirmé → pas noté « sans appel »", !sql("SELECT 1 AS x FROM sonneries WHERE type = 'réveil sans appel'"));
    // Autre appareil Imou du compte : ignoré maintenant que la sonnette est connue
    attendre(6 * 60000); await reveil("CAMERA2");
    verif("imou réveil : autre caméra du compte ignorée", envoisFcm.length === 0 && ligne().issue.includes("autre appareil"), ligne());
    // Simple passage : alerte, mais pas de rappel, et noté
    await reveil(); attendre(125000); await MODULE.tachePlanifiee(envI);
    verif("imou réveil : sans appel → pas de rappel, noté au journal", envoisFcm.length === 0 && ligne().type === "réveil sans appel", ligne());
    verif("imou photo : refusée longtemps après la sonnerie", (await appliI({ action: "photo" })).status === 409);
    // Vidéo ouverte depuis l'appli : son réveil ne sonne pas, mais un vrai appel sonne quand même
    attendre(6 * 60000); await appliI({ action: "video" }); await reveil();
    verif("imou réveil : vidéo ouverte par l'appli → pas d'alerte", envoisFcm.length === 0, ligne());
    attendre(30000); await fin();
    verif("imou : fin d'appel seule → alerte (filet)", moi().length === 1);
    // Réglage coupé depuis l'appli
    attendre(6 * 60000); await appliI({ action: "reveil-non" }); await reveil();
    verif("imou réveil : réglage coupé → pas d'alerte", envoisFcm.length === 0 && (await (await appliI({ action: "etat" })).json()).reveil === false);
    await appliI({ action: "reveil-oui" });
    verif("imou réveil : réglage remis", (await (await appliI({ action: "etat" })).json()).reveil === true);
    // Page de l'affiche éteinte : la sonnette, elle, sonne normalement
    MODULE.CONFIG.pagePatient = false; attendre(6 * 60000); await reveil();
    verif("page éteinte : la sonnette sonne", moi().length === 1, ligne());
    MODULE.CONFIG.pagePatient = true;
    // Beaucoup de passages : les réveils sont limités, les patients de l'affiche passent encore
    attendre(6 * 60000); let total = 0;
    for (let i = 0; i < 6; i++) { decalage += 61000; envoisFcm = []; await reveil(); total += moi().length; }
    verif("imou réveil : jamais plus de 4 en 5 min", total <= 5 && total >= 4, total);
    // De fausses arrivées en masse par la page de l'affiche ne rendent pas la sonnette muette
    attendre(6 * 60000);
    for (let i = 0; i < 9; i++) await arrivee({}, "10.9.0." + i, envI);
    verif("imou : page saturée", (await arrivee({}, "10.9.1.1", envI)).etat === "trop_vite");
    envoisFcm = []; await reveil();
    verif("imou : page saturée → la sonnette sonne quand même", moi().length === 1, ligne());
    // Réveil refusé par la limite : la fin d'appel fait quand même sonner (défaut corrigé lors des essais)
    attendre(6 * 60000);
    for (let i = 0; i < 4; i++) { decalage += 61000; await reveil(); }
    envoisFcm = []; decalage += 61000; await reveil();
    verif("imou : limite atteinte → réveil refusé", envoisFcm.length === 0 && ligne().issue.includes("trop d'alertes"), ligne());
    attendre(30000); await fin();
    verif("imou : réveil refusé par la limite → la fin d'appel sonne", moi().length === 1, ligne());
    // Firebase en panne au réveil : la fin d'appel réessaie
    attendre(6 * 60000);
    const autres = sql("SELECT COUNT(*) AS n FROM appareils").n; const pannes = env.DB._db.prepare("SELECT token FROM appareils").all().map((a) => a.token);
    const avant = { ...fcmMode }; for (const t of pannes) fcmMode[t] = "panne";
    await reveil();
    verif("imou : Firebase en panne → 2 essais par téléphone", envoisFcm.length === 2 * autres && ligne().issue.includes("aucun téléphone"), envoisFcm.length);
    fcmMode = avant; attendre(30000); await fin();
    verif("imou : Firebase réparé → la fin d'appel sonne", moi().length === 1, ligne());
    attendre(6 * 60000); await reveil(); attendre(30000); await fin();
    // Visiteur suivant, 65 s après le premier, photo demandée entre-temps : il sonne tout de suite
    decalage += 10000; await appliI({ action: "photo", numero: 10 }); attendre(25000); await reveil();
    verif("imou : visiteur suivant → sonne dès le réveil", moi().length === 1, ligne());
    const finAvec = (champs) => imou({ msgType: "call.session.refused", deviceId: "SONNETTE1", channelId: "0", outputData: { modeType: "1" }, time: Math.floor(Date.now() / 1000), ...champs });
    // Constaté lors des essais : un second visiteur 56 s après le premier doit sonner tout de suite
    const dort = () => imou({ msgType: "device.property.report", deviceId: "SONNETTE1", properties: { "power.sleep.status": 1 }, time: Math.floor(Date.now() / 1000) });
    // Constaté lors des essais : deux personnes à 10 s d'écart, la seconde ne sonnait jamais (sonnette encore éveillée)
    attendre(6 * 60000); await reveil();
    attendre(30000); await fin();
    verif("imou : 2 visiteurs : la fin du 1er appel ne refait pas sonner", envoisFcm.length === 0, ligne());
    attendre(10000); await fin();
    verif("imou : 2 visiteurs à 10 s : le second sonne", moi().length === 1 && sql("SELECT 1 AS x FROM sonneries WHERE issue = 'envoyée (appui sans réveil)'"), ligne());
    envoisFcm = []; await fin();
    verif("imou : 2 visiteurs : message répété → pas de 3e alerte", envoisFcm.length === 0, ligne());
    attendre(6000); await fin();
    verif("imou : 3e visiteur 6 s après le second : sonne aussi", moi().length === 1, ligne());
    // Base de données en panne au moment d'enregistrer l'arrivée : la fin d'appel rattrape
    attendre(6 * 60000);
    { const vraie = env.DB.prepare; env.DB.prepare = function (q) { if (/^INSERT INTO arrivees/.test(q)) throw new Error("base en panne"); return vraie.call(this, q); };
      await reveil(); env.DB.prepare = vraie; }
    verif("imou : base en panne au réveil → noté, rien envoyé", envoisFcm.length === 0 && ligne().issue === "réveil · erreur", ligne());
    attendre(30000); await fin();
    verif("imou : base en panne au réveil → la fin d'appel sonne", moi().length === 1, ligne());
    attendre(6 * 60000); await reveil(); attendre(36000); await fin();
    verif("imou : une seule fin d'appel, pour le second visiteur → il sonne", moi().length === 1, ligne());
    attendre(6 * 60000); await reveil(); attendre(32000); await fin();
    verif("imou : fin d'appel un peu en retard, un seul visiteur → pas de 2e alerte", envoisFcm.length === 0, ligne());
    attendre(6 * 60000); await reveil(); attendre(8000);
    await imou({ msgType: "device.property.report", deviceId: "SONNETTE1", properties: { "power.sleep.status": 1 }, time: Math.floor(Date.now() / 1000) });
    attendre(4000); await reveil();
    verif("imou : rendormie puis nouvel appui 12 s après le premier → sonne tout de suite", moi().length === 1);
    const issueReveil = () => sql("SELECT issue FROM sonneries WHERE issue LIKE 'réveil%' ORDER BY rowid DESC LIMIT 1").issue;
    attendre(6 * 60000); await reveil(); attendre(15000); await dort(); attendre(41000); await reveil();
    verif("imou : second appui après endormissement → sonne tout de suite", issueReveil() === "réveil · envoyée", issueReveil());
    attendre(30000); await finAvec({});
    verif("imou : sa fin d'appel ne refait pas sonner", ligne().issue !== undefined && sql("SELECT issue FROM sonneries WHERE type = 'call.session.refused' ORDER BY rowid DESC LIMIT 1").issue === "doublon (fin d'appel)");
    attendre(6 * 60000); await reveil(); attendre(40000); await reveil();
    verif("imou : second réveil sans endormissement → une seule alerte", issueReveil() === "réveil · doublon", issueReveil());
    attendre(6 * 60000); await reveil(); attendre(62000); await imou({ msgType: "device.property.report", deviceId: "SONNETTE1", properties: { "power.battery.info": [] }, time: Math.floor(Date.now() / 1000) - 600 });
    verif("imou : réveil annoncé 10 min en retard ignoré", envoisFcm.length === 0 && ligne().issue.includes("trop vieux"), ligne());
    // Essai complet depuis l'appli : seulement ce téléphone, jamais compté, vrai appui toujours possible
    attendre(6 * 60000); MODULE.CONFIG.essaiDelaiMs = 1;  attentes = [];
    const es = await appliI({ action: "essai" }); await Promise.all(attentes);
    const cE = envoisFcm[0] && await dechiffrer(tel, envoisFcm[0].m.data);
    verif("imou essai complet : ce téléphone seulement, message de test", es.status === 200 && envoisFcm.length === 1 && envoisFcm[0].m.token === jetonI && envoisFcm[0].m.data.type === "test" && cE.motif === "sonnette", cE);
    attendre(3 * 60000); await MODULE.tachePlanifiee(envI);
    verif("imou essai complet : pas de rappel", envoisFcm.length === 0);
    attendre(30000); // le contrôle horaire de la sonnette vient de passer : il ignore les réveils pendant 20 s
    attentes = []; await appliI({ action: "essai" }); await Promise.all(attentes); envoisFcm = []; await reveil();
    verif("imou essai complet : un vrai appui sonne quand même", moi().length === 1, ligne());
    // Photo tirée de la vidéo : ouverte à la sonnerie, donnée à l'appli, coupée aussitôt
    const image = () => sql("SELECT issue, photo FROM sonneries WHERE type = 'image vidéo' ORDER BY rowid DESC LIMIT 1");
    const patiente = async (f) => { for (let i = 0; i < 400 && !f(); i++) await new Promise((r) => setTimeout(r, 1)); };
    const vue = () => sql("SELECT valeur FROM reglages WHERE cle = 'imou-vue'");
    const direct = () => sql("SELECT 1 AS x FROM reglages WHERE cle = 'imou-direct'");
    MODULE.CONFIG.imageVideo = true; MODULE.CONFIG.imagePauseMs = 2;
    attendre(6 * 60000); attentes = []; IMOU.appels = []; IMOU.direct = {}; envoisFcm = [];
    await reveil(); await patiente(() => vue() && vue().valeur.includes("https:"));
    verif("image : la sonnerie part quand même", moi().length === 1);
    verif("image : pas de réveil demandé pour un vrai appui", !IMOU.appels.some((a) => a.methode === "wakeUpDevice"));
    const iv = await (await appliI({ action: "photo", numero: 1, video: true })).json();
    verif("image : adresses HD données aussi", iv.hd === "https://hls.example.imou.com:8890/SERIE/hd.m3u8" && !("rapide" in iv), iv);
    verif("image : adresse https donnée à l'appli", iv.video === "https://hls.example.imou.com:8890/SERIE/a.m3u8", iv);
    verif("image : encore demandée par une appli plus ancienne → même réponse", (await (await appliI({ action: "photo", numero: 1 })).json()).video === iv.video);
    await appliI({ action: "photo-finie" }); await Promise.all(attentes);
    verif("image : coupée une seule fois, dès que l'appli a fini", IMOU.appels.filter((a) => a.methode === "unbindLive").length === 1 && !direct() && !vue() && image().photo === 1, image());
    verif("image : rien de privé au journal", !/SERIE|SONNETTE1|jeton|https?:/.test(image().issue), image());
    attendre(6 * 60000); attentes = []; IMOU.direct = { refus: true }; envoisFcm = []; await reveil(); await Promise.all(attentes);
    verif("image : refus d'Imou → ça sonne, et le code est noté", moi().length === 1 && image().photo === 0 && image().issue.includes("vidéo 13202") && !vue(), image());
    attendre(6 * 60000); attentes = []; IMOU.direct = { coince: true }; IMOU.appels = []; await appliI({ action: "essai" });
    await patiente(() => vue() && vue().valeur.includes("https:")); attendre(20000); await Promise.all(attentes);
    verif("image : essai → sonnette réveillée, appli muette → fin au bout du délai", IMOU.appels.some((a) => a.methode === "wakeUpDevice") && image().photo === 0 && !vue(), image());
    verif("image : coupure ratée gardée en mémoire", !!direct(), image());
    IMOU.direct.coince = false; attendre(60000); await MODULE.tachePlanifiee(envI);
    verif("image : coupée par la tâche de chaque minute", !direct());
    IMOU.direct = null; MODULE.CONFIG.imageVideo = false; envoisFcm = [];
    verif("version du serveur lisible", (await (await req("/api/version", {}, envI)).json()).version === 45 && (await (await appliI({ action: "etat" })).json()).version === 45);
    // Endormissement : jamais d'alerte
    attendre(6 * 60000);
    await imou({ msgType: "device.property.report", deviceId: "SONNETTE1", properties: { "power.sleep.status": 1, "system.diagnostics.maxOnline": 20 } });
    verif("imou réveil : endormissement ignoré", envoisFcm.length === 0);
    verif("imou réveil : journal sans identifiant", !JSON.stringify(env.DB._db.prepare("SELECT * FROM sonneries").all()).includes("SONNETTE1"));
    attendre(6 * 60000);
  }
  // Branchement refusé par Imou : « etat » dit pourquoi
  const vraiSecret = IMOU.secret;
  IMOU.secret = "autre-secret"; IMOU.abonnement = null; attentes = [];
  await appliI({ action: "activer" }); await Promise.all(attentes);
  const je2 = await (await appliI({ action: "etat" })).json();
  verif("imou : échec du branchement expliqué", je2.branchee === null && /dernier branchement : /.test(je2.erreur || ""), je2);
  IMOU.secret = vraiSecret; attentes = [];
  await appliI({ action: "activer" }); await Promise.all(attentes);
  verif("imou : rebranchement après correction", (await (await appliI({ action: "etat" })).json()).branchee === true);
  // Une sonnerie rejoint la liste comme une arrivée : rappel après 2 min sans réponse
  decalage += 60000; envoisFcm = [];
  await imou(contrat.sonnettes[1].imou);
  const idS = (await dechiffrer(tel, envoisFcm.find((e) => e.m.token === jetonI).m.data)).id;
  decalage += 2 * 60000 + 1000; envoisFcm = [];
  await MODULE.tachePlanifiee(envI);
  const rappelsI = await Promise.all(envoisFcm.filter((e) => e.m.token === jetonI && e.m.data.type === "rappel").map((e) => dechiffrer(tel, e.m.data)));
  verif("imou : rappel après 2 min sans réponse", rappelsI.some((c) => c.id === idS), rappelsI);
  // Surveillance de la sonnette
  {
    const H = 3600000, moi = (type) => envoisFcm.filter((e) => e.m.token === jetonI && e.m.data.type === type);
    const tour = async (ms) => { decalage += ms; envoisFcm = []; IMOU.appels = []; await MODULE.tachePlanifiee(envI); };
    const sante = async () => (await (await appliI({ action: "sante" })).json()).sante;
    const branchements = () => IMOU.appels.filter((a) => a.methode === "setMessageCallback").length;
    const vers = (heure) => { const h = Number(new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Paris", hour: "2-digit", hourCycle: "h23" }).format(new Date(Date.now()))); decalage += ((heure - h + 24) % 24) * H; };
    const jourOuvre = () => { while (new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Paris", weekday: "short" }).format(new Date(Date.now())) !== "Tue") decalage += 24 * H; };
    const reveil = (pct) => imou({ msgType: "device.property.report", deviceId: "SONNETTE1", properties: { "power.battery.info": [{ elecPercent: pct }] }, time: Math.floor(Date.now() / 1000) });
    const appel = () => imou({ ...contrat.sonnettes[0].imou, deviceId: "SONNETTE1" });
    decalage += 4 * H; jourOuvre(); vers(10); await appel(); decalage += 120000; await reveil(80);
    await tour(2 * H);
    let st = await sante();
    verif("surveillance : tout va bien (sonnette en sommeil)", st.code === "" && st.etat === 4 && st.batterie === 80 && branchements() === 0 && moi("etat").length === 0, st);
    await tour(60000);
    verif("surveillance : une fois par heure seulement", IMOU.appels.length === 0);
    IMOU.abonnement = { status: "off" };
    await tour(H);
    st = await sante();
    verif("surveillance : débranchée → rebranchée toute seule", branchements() === 1 && IMOU.abonnement.status === "on" && IMOU.abonnement.callbackUrl === "https://x.dev" + adresseI && st.code === "" && moi("etat").length === 0, st);
    // Rebranchement impossible : le praticien est prévenu une seule fois, puis quand c'est réparé
    const vraiId = IMOU.abonnement; IMOU.abonnement = { status: "off" };
    await tour(H); st = await sante();
    const av = moi("etat")[0] && await dechiffrer(tel, moi("etat")[0].m.data);
    verif("surveillance : pas plus d'un rebranchement par 6 h, le praticien prévenu", branchements() === 0 && st.code === "debranchee" && av && av.code === "debranchee" && /^[0-9a-f]{32}$/.test(av.id), st);
    await tour(15 * 60000);
    verif("surveillance : prévenu une seule fois", moi("etat").length === 0 && IMOU.appels.length > 0);
    attentes = []; await appliI({ action: "activer" }); await Promise.all(attentes); await tour(60000);
    verif("surveillance : rebranchée depuis l'appli → réparé dans la minute", (await sante()).code === "" && moi("etat").length === 1, await sante());
    // Hors ligne
    IMOU.online = 0; await tour(H);
    verif("surveillance : hors ligne depuis un instant → pas encore d'alarme", (await sante()).code === "");
    await tour(H);
    verif("surveillance : hors ligne qui dure → signalé", (await sante()).code === "hors-ligne" && moi("etat").length === 1);
    IMOU.online = 1; await tour(15 * 60000);
    verif("surveillance : revenue en ligne", (await sante()).code === "");
    // Imou en panne : pas d'alarme au premier raté
    IMOU.panne = true; await tour(H); verif("surveillance : un raté d'Imou → rien", (await sante()).code === "");
    await tour(15 * 60000); await tour(15 * 60000); verif("surveillance : 3 ratés → signalé", (await sante()).code === "imou");
    IMOU.panne = false; await tour(15 * 60000); verif("surveillance : Imou revenu", (await sante()).code === "");
    // Batterie faible, la nuit : bandeau oui, notification non
    decalage += 120000; await reveil(12); vers(23); await tour(H);
    verif("surveillance : batterie faible, pas de notification la nuit", (await sante()).code === "batterie" && moi("etat").length === 0, await sante());
    jourOuvre(); vers(9); await tour(H);
    verif("surveillance : batterie faible, prévenu aux heures d'ouverture", moi("etat").length === 1);
    decalage += 120000; await reveil(90); await tour(H);
    verif("surveillance : batterie rechargée", (await sante()).code === "");
    // Silence de 24 h : rebranchement préventif
    await tour(25 * H); verif("surveillance : 24 h de silence → rebranchée par précaution", branchements() === 1);
    // « 0 » pour une sonnette qu'on n'a jamais vue en sommeil : pas d'accusation
    env.DB._db.prepare("DELETE FROM reglages WHERE cle = 'imou-sante'").run();
    IMOU.online = 0; await tour(H); await tour(2 * H);
    verif("surveillance : « hors ligne » douteux → pas d'alarme", (await sante()).code === "");
    IMOU.online = 4;
  }
  // Ménage : journal effacé après 7 jours
  decalage += 8 * 86400000;
  await MODULE.tachePlanifiee(envI);
  verif("imou : journal effacé après 7 jours", env.DB._db.prepare("SELECT COUNT(*) AS n FROM sonneries WHERE type <> 'surveillance'").get().n === 0);
}

console.log(ok.length + " réussis, " + echecs + " échoués");
process.exit(echecs ? 1 : 0);
