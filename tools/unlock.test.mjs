// Checks the calculations of unlock.html without a browser: node tools/unlock.test.mjs
// With --vector it prints an example for OwnerTest.kt.
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'

const page = readFileSync(new URL('unlock.html', import.meta.url), 'utf8')
const core = page.slice(page.indexOf('// CORE'), page.indexOf('// END'))
const { makeKeys, openKey, answerTo, to64, un64, join, agree, mac, text, S, EC } =
  new Function(core + 'return { makeKeys, openKey, answerTo, to64, un64, join, agree, mac, text, S, EC }')()

const keys = await makeKeys('a long password')
const open = await openKey(keys.priv.replace(/(.{40})/g, '$1\n'), 'a long password')
await assert.rejects(openKey(keys.priv, 'another password'), /password is wrong/)
await assert.rejects(openKey(keys.pub, 'a long password'), /isn’t a Sleeve private key/)

const made = await S.generateKey(EC, true, ['deriveBits']), asking = await S.generateKey(EC, true, ['deriveBits'])
const raw = async k => new Uint8Array(await S.exportKey('raw', k.publicKey))
const id = new Uint8Array(await S.digest('SHA-256', un64(keys.pub))).slice(0, 4)
const [m, a] = [await raw(made), await raw(asking)]
const request = 'SLEEVE1-' + to64(join(id, m, a))
const code = await answerTo(`Please help\n\n${request.slice(0, 90)}\n${request.slice(90)}\nThanks`, open)
assert.match(code, /^([0-9A-Z]{4}-){12}[0-9A-Z]{4}$/)
await assert.rejects(answerTo(request.slice(0, -5), open), /no complete request/)
await assert.rejects(answerTo(request, await openKey((await makeKeys('a long password')).priv, 'a long password')), /another key/)

if (process.argv.includes('--vector')) {
  const secret = (await mac(await agree(made.privateKey, un64(keys.pub)), join(text('Sleeve locked album, owner, 1'), m))).slice(0, 16)
  const hex = b => Buffer.from(b).toString('hex')
  console.log(JSON.stringify({ public: keys.pub, made: hex(m), asking: hex(await S.exportKey('pkcs8', asking.privateKey)), asked: hex(a), secret: hex(secret), request, code }, null, 1))
}
console.log('ok')
