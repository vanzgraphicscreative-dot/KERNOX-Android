#!/usr/bin/env node
/**
 * KERNOX product-key generator.
 *
 * Keys are offline, signed tokens verified inside the app with an ECDSA P-256 public key.
 * The private key never leaves this folder and must never be committed or shared.
 *
 * Usage:
 *   node tools/kernox-keygen.mjs init
 *   node tools/kernox-keygen.mjs pubkey
 *   node tools/kernox-keygen.mjs key --plan week
 *   node tools/kernox-keygen.mjs key --plan year --count 5
 *   node tools/kernox-keygen.mjs key --plan lifetime
 *   node tools/kernox-keygen.mjs verify KX1.xxxxx.yyyyy
 *
 * Plans: trial/day/1d = 1 day, week/7d = 7 days, year/365d = 365 days,
 * lifetime/life/forever = never expires (keep lifetime keys private).
 */
import {
    createPrivateKey,
    createPublicKey,
    generateKeyPairSync,
    randomBytes,
    sign,
    verify,
} from 'node:crypto'
import { chmodSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const KEY_DIR = join(HERE, 'kernox-keys')
const PRIVATE_KEY_PATH = join(KEY_DIR, 'private-key.pem')
const PUBLIC_KEY_PATH = join(KEY_DIR, 'public-key.txt')
const LICENSE_KT_PATH = join(HERE, '..', 'app', 'src', 'main', 'java', 'com', 'aimbuddy', 'license', 'License.kt')

const PREFIX = 'KX1'
const VERSION = 1
const PLANS = {
    T: { name: '1-Day Trial', days: 1 },
    W: { name: '1 Week', days: 7 },
    Y: { name: '1 Year', days: 365 },
    L: { name: 'Lifetime', days: 0 }, // 0 days = never expires
}
const PLAN_ALIASES = {
    trial: 'T', t: 'T', day: 'T', '1d': 'T', '1day': 'T',
    week: 'W', w: 'W', '7d': 'W',
    year: 'Y', y: 'Y', '1y': 'Y', '365d': 'Y',
    lifetime: 'L', life: 'L', l: 'L', forever: 'L', never: 'L',
}

function describeDuration(plan) {
    return plan.days === 0 ? 'never expires' : `${plan.days} day${plan.days === 1 ? '' : 's'}`
}

function fail(message) {
    console.error(`error: ${message}`)
    process.exit(1)
}

function loadPrivateKey() {
    if (!existsSync(PRIVATE_KEY_PATH)) {
        fail('no signing key yet. Run: node tools/kernox-keygen.mjs init')
    }
    return createPrivateKey(readFileSync(PRIVATE_KEY_PATH, 'utf8'))
}

function loadPublicKey() {
    const privateKey = loadPrivateKey()
    return createPublicKey(privateKey)
}

function publicKeyBase64(publicKey) {
    return publicKey.export({ type: 'spki', format: 'der' }).toString('base64')
}

function embeddedPublicKeyBase64() {
    try {
        const source = readFileSync(LICENSE_KT_PATH, 'utf8')
        const match = source.match(/PUBLIC_KEY_BASE64\s*=\s*"([^"]+)"/)
        return match ? match[1] : null
    } catch {
        return null
    }
}

/**
 * Refuses to make keys that the built app would reject. The app verifies keys with the public key
 * written into License.kt, so the private key in tools/kernox-keys must belong to that same pair.
 */
function requireMatchingKeyPair(privateKey) {
    const publicKey = createPublicKey(privateKey)
    const ownBase64 = publicKeyBase64(publicKey)
    const embedded = embeddedPublicKeyBase64()
    if (!embedded) {
        fail(`cannot read the app's public key from ${LICENSE_KT_PATH}. Run this script from a full checkout of the KERNOX repository.`)
    }
    if (embedded !== ownBase64) {
        fail(
            'the signing key in tools/kernox-keys does NOT match the public key built into the app (License.kt).\n' +
            'Keys made with this private key would be rejected as "not genuine".\n' +
            'Fix: restore the original tools/kernox-keys/private-key.pem that belongs to this app build.\n' +
            'If you really made a new key pair with "init --force", paste the new public key from\n' +
            'tools/kernox-keys/public-key.txt into License.kt and rebuild/reinstall the APK first.',
        )
    }
    return publicKey
}

function cmdInit(args) {
    const force = args.includes('--force')
    if (existsSync(PRIVATE_KEY_PATH) && !force) {
        fail(`${PRIVATE_KEY_PATH} already exists. Use --force only if you really want to replace it (old keys stop working in the app).`)
    }
    mkdirSync(KEY_DIR, { recursive: true })
    const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
    writeFileSync(PRIVATE_KEY_PATH, privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600 })
    try { chmodSync(PRIVATE_KEY_PATH, 0o600) } catch { /* Windows */ }
    const pubB64 = publicKeyBase64(publicKey)
    writeFileSync(
        PUBLIC_KEY_PATH,
        `# KERNOX public key (safe to share). Embed this in app/src/main/java/com/aimbuddy/license/License.kt\n` +
        `${pubB64}\n\n${publicKey.export({ type: 'spki', format: 'pem' })}`,
    )
    console.log(`Private key: ${PRIVATE_KEY_PATH} (git-ignored, keep it secret)`)
    console.log(`Public key:  ${PUBLIC_KEY_PATH}`)
    console.log('')
    console.log('Embed this in app/src/main/java/com/aimbuddy/license/License.kt:')
    console.log(pubB64)
}

function cmdPubkey() {
    const privateKey = loadPrivateKey()
    const publicKey = createPublicKey(privateKey)
    const ownBase64 = publicKeyBase64(publicKey)
    const embedded = embeddedPublicKeyBase64()
    console.log(ownBase64)
    if (embedded && embedded !== ownBase64) {
        console.error('WARNING: this public key does NOT match PUBLIC_KEY_BASE64 in License.kt.')
        console.error('Keys signed with tools/kernox-keys/private-key.pem will be rejected by the app.')
    }
}

function encodePayload(planCode, issuedAt) {
    const payload = Buffer.alloc(9)
    payload[0] = VERSION
    payload[1] = planCode.charCodeAt(0)
    payload.writeUInt32BE(issuedAt >>> 0, 2)
    randomBytes(3).copy(payload, 6)
    return payload.toString('base64url')
}

function signedBytes(payloadB64) {
    return Buffer.from(`${PREFIX}.${payloadB64}`, 'ascii')
}

function makeKey(privateKey, planCode, issuedAt = Math.floor(Date.now() / 1000)) {
    const payloadB64 = encodePayload(planCode, issuedAt)
    const signature = sign('sha256', signedBytes(payloadB64), { key: privateKey, dsaEncoding: 'der' })
    return `${PREFIX}.${payloadB64}.${signature.toString('base64url')}`
}

function parseKey(text) {
    const key = String(text || '').trim().replace(/\s+/g, '')
    const parts = key.split('.')
    if (parts.length !== 3 || parts[0].toUpperCase() !== PREFIX) return null
    let payload
    let signature
    try {
        payload = Buffer.from(parts[1], 'base64url')
        signature = Buffer.from(parts[2], 'base64url')
    } catch {
        return null
    }
    if (payload.length !== 9 || payload[0] !== VERSION) return null
    const planCode = String.fromCharCode(payload[1])
    if (!PLANS[planCode]) return null
    const issuedAt = payload.readUInt32BE(2)
    const id = payload.subarray(6, 9).toString('hex')
    return { key: `${PREFIX}.${parts[1]}.${parts[2]}`, payloadB64: parts[1], signature, planCode, issuedAt, id }
}

function verifyKey(publicKey, text) {
    const parsed = parseKey(text)
    if (!parsed) return { ok: false, reason: 'malformed' }
    const ok = verify('sha256', signedBytes(parsed.payloadB64), { key: publicKey, dsaEncoding: 'der' }, parsed.signature)
    if (!ok) return { ok: false, reason: 'bad signature' }
    return { ok: true, ...parsed }
}

function flag(args, names, fallback) {
    for (let i = 0; i < args.length; i++) {
        if (names.includes(args[i]) && i + 1 < args.length) return args[i + 1]
    }
    return fallback
}

function cmdKey(args) {
    const rawPlan = String(flag(args, ['--plan', '-p'], 'week')).toLowerCase()
    const planCode = PLAN_ALIASES[rawPlan]
    if (!planCode) fail(`unknown plan "${rawPlan}". Use trial, week, year or lifetime.`)
    const count = Math.max(1, Math.floor(Number(flag(args, ['--count', '-n'], '1'))))
    if (!Number.isFinite(count)) fail('--count must be a number')
    const privateKey = loadPrivateKey()
    const publicKey = requireMatchingKeyPair(privateKey)
    const plan = PLANS[planCode]
    const keys = []
    for (let i = 0; i < count; i++) {
        const key = makeKey(privateKey, planCode)
        const check = verifyKey(publicKey, key)
        if (!check.ok) fail(`generated key failed self-check (${check.reason})`)
        keys.push(key)
    }
    console.log(`# KERNOX ${plan.name} (${describeDuration(plan)}) - generated ${new Date().toISOString()}`)
    for (const key of keys) console.log(key)
}

function cmdVerify(args) {
    const text = args.join(' ')
    if (!text) fail('usage: node tools/kernox-keygen.mjs verify <key>')
    const embeddedBase64 = embeddedPublicKeyBase64()
    const privateKey = existsSync(PRIVATE_KEY_PATH) ? loadPrivateKey() : null
    const ownBase64 = privateKey ? publicKeyBase64(createPublicKey(privateKey)) : null
    const matches = !!embeddedBase64 && embeddedBase64 === ownBase64

    // Verify the way the app does: against the public key embedded in License.kt.
    let publicKey
    if (embeddedBase64) {
        publicKey = createPublicKey({
            key: Buffer.from(embeddedBase64, 'base64'),
            format: 'der',
            type: 'spki',
        })
    } else if (privateKey) {
        publicKey = createPublicKey(privateKey)
    } else {
        fail(`cannot read the app's public key from ${LICENSE_KT_PATH} or ${PRIVATE_KEY_PATH}`)
    }

    const result = verifyKey(publicKey, text)
    if (!result.ok) {
        if (embeddedBase64 && ownBase64 && !matches) {
            fail(
                `invalid for this app (${result.reason}).\n` +
                'Also: tools/kernox-keys/private-key.pem does NOT match the public key in License.kt,\n' +
                'so keys from this key pair will not activate the app. Restore the original private key.',
            )
        }
        fail(`invalid key (${result.reason})`)
    }
    if (embeddedBase64 && ownBase64 && !matches) {
        fail(
            'key is signed correctly, but NOT for this app: the key pair in tools/kernox-keys does NOT\n' +
            'match the public key in License.kt. Restore the original tools/kernox-keys/private-key.pem.',
        )
    }
    const plan = PLANS[result.planCode]
    console.log(`valid for this app: ${plan.name} (${describeDuration(plan)}), id ${result.id}, issued ${new Date(result.issuedAt * 1000).toISOString()}`)
}

const [command, ...rest] = process.argv.slice(2)
switch (command) {
    case 'init': cmdInit(rest); break
    case 'pubkey': cmdPubkey(); break
    case 'key': cmdKey(rest); break
    case 'verify': cmdVerify(rest); break
    default:
        console.log(readFileSync(fileURLToPath(import.meta.url), 'utf8').split('*/')[0].replace(/^#!.*\n\/\*\*?/, '').replace(/^ \* ?/gm, ''))
        process.exit(command ? 1 : 0)
}
