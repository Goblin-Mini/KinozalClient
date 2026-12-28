export interface Env {
  DB: D1Database;
  ADMIN_TOKEN: string;
  PLUS_SIGNING_PRIVATE_KEY?: string;
  ALLOWED_ORIGIN?: string;
}

const JSON_HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };

const FEATURES = [
  "advanced_search",
  "favorites",
  "viewing_history",
  "backup",
  "screenshots",
  "comments",
  "voice_search",
  "proxy",
  "android_tv_channels",
  "similar",
  "torrent_download",
  "afisha",
  "seedpipe_streaming",
];



function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), { status, headers: JSON_HEADERS });
}

function randomHex(bytes = 16): string {
  const value = new Uint8Array(bytes);
  crypto.getRandomValues(value);
  return [...value].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function randomCode(): string {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = new Uint8Array(20);
  crypto.getRandomValues(bytes);
  const chars = [...bytes].map((b) => alphabet[b % alphabet.length]);
  return [chars.slice(0, 5), chars.slice(5, 10), chars.slice(10, 15), chars.slice(15, 20)]
    .map((part) => part.join("")).join("-");
}

function normalizeCode(code: string): string {
  return code.toUpperCase().replace(/[^A-Z0-9]/g, "");
}

async function sha256(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}




function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}

async function signPlusGrant(device: any, env: Env): Promise<string> {
  const pem = env.PLUS_SIGNING_PRIVATE_KEY || "";
  if (!pem.includes("BEGIN PRIVATE KEY")) throw new Error("plus_signing_key_not_configured");
  const encoded = pem.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const binary = atob(encoded);
  const der = Uint8Array.from(binary, (character) => character.charCodeAt(0));
  const key = await crypto.subtle.importKey(
    "pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"],
  );
  const header = { alg: "RS256", typ: "JWT", kid: "plus-rsa-2026-01" };
  const issuedAt = Math.floor(Date.now() / 1000);
  const payload = {
    iss: "kinozal-tv-license",
    aud: "ru.gm.ktv",
    sub: device.device_id,
    iid: await sha256(device.installation_id),
    plan: device.plan,
    status: device.status,
    features: FEATURES,
    iat: issuedAt,
    exp: issuedAt + 6 * 60 * 60,
    jti: randomHex(16),
  };
  const encoder = new TextEncoder();
  const signingInput = base64Url(encoder.encode(JSON.stringify(header))) + "." +
    base64Url(encoder.encode(JSON.stringify(payload)));
  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5", key, encoder.encode(signingInput),
  );
  return signingInput + "." + base64Url(new Uint8Array(signature));
}

async function codeCryptoKey(env: Env): Promise<CryptoKey> {
  const material = "kinozal-plus-code-encryption:" + env.ADMIN_TOKEN;
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(material));
  return crypto.subtle.importKey("raw", digest, { name: "AES-GCM" }, false, ["encrypt", "decrypt"]);
}
function toHex(bytes: Uint8Array): string {
  return [...bytes].map((value) => value.toString(16).padStart(2, "0")).join("");
}
function fromHex(value: string): Uint8Array {
  if (!/^(?:[a-f0-9]{2})+$/i.test(value)) throw new Error("invalid_encrypted_code");
  return new Uint8Array(value.match(/.{2}/g)!.map((part) => parseInt(part, 16)));
}
async function encryptActivationCode(code: string, env: Env): Promise<{ encryptedCode: string; iv: string }> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = await crypto.subtle.encrypt(
    { name: "AES-GCM", iv },
    await codeCryptoKey(env),
    new TextEncoder().encode(code),
  );
  return { encryptedCode: toHex(new Uint8Array(ciphertext)), iv: toHex(iv) };
}
async function decryptActivationCode(ciphertext: string, iv: string, env: Env): Promise<string> {
  const plaintext = await crypto.subtle.decrypt(
    { name: "AES-GCM", iv: fromHex(iv) },
    await codeCryptoKey(env),
    fromHex(ciphertext),
  );
  return new TextDecoder().decode(plaintext);
}

function equalSecret(a: string, b: string): boolean {
  const left = new TextEncoder().encode(a);
  const right = new TextEncoder().encode(b);
  if (left.length !== right.length) return false;
  let diff = 0;
  for (let i = 0; i < left.length; i++) diff |= left[i] ^ right[i