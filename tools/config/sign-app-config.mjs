import { createPrivateKey, sign } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";

const [configFile, keyFile, kid, outputFile] = process.argv.slice(2);
if (!configFile || !keyFile || !kid || !outputFile || process.argv.length !== 6) {
  console.error("Dùng node tools/config/sign-app-config.mjs CONFIG_JSON PRIVATE_PEM KID OUTPUT_JWS");
  process.exit(2);
}

const key = createPrivateKey(readFileSync(keyFile));
if (key.asymmetricKeyType !== "ec" || key.asymmetricKeyDetails?.namedCurve !== "prime256v1") {
  throw new Error("Tệp khoá ký cấu hình cần chứa khoá EC P-256");
}
const header = Buffer.from(JSON.stringify({ alg: "ES256", typ: "bzn-config+jws", kid })).toString("base64url");
const body = Buffer.from(JSON.stringify(JSON.parse(readFileSync(configFile, "utf8")))).toString("base64url");
const input = `${header}.${body}`;
const signature = sign("sha256", Buffer.from(input), { key, dsaEncoding: "ieee-p1363" }).toString("base64url");
writeFileSync(outputFile, `${input}.${signature}\n`, { flag: "wx" });
