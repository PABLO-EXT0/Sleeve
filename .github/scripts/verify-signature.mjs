// Checks that <file>.sig verifies against release/updater.pub and names the file
// and version, so a wrong signing secret never reaches the feed.
// Usage: VERSION=1.2.3 node .github/scripts/verify-signature.mjs <public key> <file>...
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

const [keyFile, ...files] = process.argv.slice(2);
if (!keyFile || files.length === 0) throw new Error("Usage: verify-signature.mjs <public key> <file>...");

// Both the key and the signature are a base64-wrapped minisign text file.
const lines = (file) => Buffer.from(fs.readFileSync(file, "utf8").trim(), "base64").toString("utf8").split("\n");

const pub = Buffer.from(lines(keyFile)[1], "base64");
if (pub.length !== 42) throw new Error("The public key is not a minisign key");
const keyId = pub.subarray(2, 10);
const key = crypto.createPublicKey({
  key: { kty: "OKP", crv: "Ed25519", x: pub.subarray(10).toString("base64url") },
  format: "jwk",
});

for (const file of files) {
  const [, signatureLine, commentLine, globalLine] = lines(`${file}.sig`);
  const signature = Buffer.from(signatureLine, "base64");
  if (signature.subarray(0, 2).toString() !== "ED") throw new Error(`${file}: unknown signature type`);
  if (!signature.subarray(2, 10).equals(keyId)) throw new Error(`${file}: signed with a different key`);
  const digest = crypto.createHash("blake2b512").update(fs.readFileSync(file)).digest();
  const bytes = signature.subarray(10);
  const comment = commentLine.replace(/^trusted comment: /, "");
  if (
    !crypto.verify(null, digest, key, bytes) ||
    !crypto.verify(null, Buffer.concat([bytes, Buffer.from(comment, "utf8")]), key, Buffer.from(globalLine, "base64"))
  ) {
    throw new Error(`${file}: signature does not verify`);
  }
  const fields = comment.split("\t");
  if (!fields.includes(`file:${path.basename(file)}`) || !fields.includes(`version:${process.env.VERSION}`)) {
    throw new Error(`${file}: not signed as this file and version ${process.env.VERSION}`);
  }
  console.log(`OK ${file}`);
}
