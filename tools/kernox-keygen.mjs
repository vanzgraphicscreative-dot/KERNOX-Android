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
    console.log(publicKeyBase64(loadPublicKey()))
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
    const plan = PLANS[planCode]
    console.log(`# KERNOX ${plan.name} (${describeDuration(plan)}) - generated ${new Date().toISOString()}`)
    for (let i = 0; i < count; i++) {
        console.log(makeKey(privateKey, planCode))
    }
}

function cmdVerify(args) {
    const text = args.join(' ')
    if (!text) fail('usage: node tools/kernox-keygen.mjs verify <key>')
    const result = verifyKey(loadPublicKey(), text)
    if (!result.ok) fail(`invalid key (${result.reason})`)
    const plan = PLANS[result.planCode]
    console.log(`valid: ${plan.name} (${describeDuration(plan)}), id ${result.id}, issued ${new Date(result.issuedAt * 1000).toISOString()}`)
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
