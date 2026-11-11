// Erzeugt Testvektoren mit dem Original-Code. MASTER_KEY ist ein fester TEST-Schlüssel (kein echter).
const c = await import(process.argv[2]);
const value = { weight: 78.4, note: 'Ümläute & Sonderzeichen ✓', n: 5, list: [1, 2.5, null] };
const out = {
  masterKey: process.env.MASTER_KEY,
  context: 'body_metrics:1',
  value,
  encrypted: c.encrypt(value, 'body_metrics:1'),
  emailIndex: c.blindIndex('a@b.de'),
  password: 'sicheresPasswort1',
  passwordHash: await c.hashPassword('sicheresPasswort1'),
  sha256: c.sha256('token-123'),
};
process.stdout.write(JSON.stringify(out, null, 2));
