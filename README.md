# FitTrack (Java) – Backend für Apache Tomcat 9

Java-Portierung des Projekts „FitTrack“ (Projekt Webtechnologien). Das Backend (vorher Node.js + Express)
läuft jetzt als Webanwendung in **Apache Tomcat 9** (Servlet 4.0, `javax.servlet`). Das Frontend
(HTML, CSS, JavaScript) bleibt JavaScript, wird mit Webpack gebaut und als statischer Inhalt in der WAR ausgeliefert.

Funktionen, Berechnungen, Texte und JSON-Antworten entsprechen dem Original. Das ist per Test abgesichert:
600 Trainingspläne, 45 Essenspläne und alle Berechnungen sind byte-gleich zu den Ergebnissen des Node-Codes.

**Technik:** Java 17 · Servlets/Filter/Listener · SQLite (sqlite-jdbc) · Jackson · BouncyCastle (scrypt) ·
javax.crypto (AES-256-GCM, HKDF, HMAC) · Anthropic Java SDK · java.net.http (USDA) · JUnit 5 · Webpack

---

## Schnellstart

Voraussetzungen: **JDK 17 oder neuer**, **Tomcat 9** (getestet mit 9.0.123 auf JDK 25).
Maven muss nicht installiert sein, der Maven Wrapper (`./mvnw`) lädt Maven 3.9.16 beim ersten Aufruf.

```bash
cd fittrack-java
./mvnw clean package                                   # baut target/fittrack-java.war (inkl. 73 Tests)
cp target/fittrack-java.war ~/Server/apache-tomcat-9.0.123/webapps/
~/Server/apache-tomcat-9.0.123/bin/startup.sh
open http://localhost:8080/fittrack-java/
```

- Ohne Tests bauen: `./mvnw clean package -DskipTests`
- Statusabfrage: `curl http://localhost:8080/fittrack-java/api/health`
- Neu deployen: neue WAR nach `webapps/` kopieren. Tomcat tauscht sie im laufenden Betrieb aus, die Daten bleiben erhalten.
- Beenden: `~/Server/apache-tomcat-9.0.123/bin/shutdown.sh`

Beim ersten Start legt FitTrack `~/.fittrack/` an (Rechte 700) und darin `fittrack.properties` mit einem
zufälligen **Master-Key** (Rechte 600) sowie die Datenbank `fittrack.db`. Beides liegt außerhalb der WAR und
übersteht jedes Neu-Deployen. **Geht der Master-Key verloren, sind die verschlüsselten Daten nicht mehr lesbar.**

### In IntelliJ

*File → Open →* `pom.xml` *→ Open as Project*. Als Projekt-SDK ein JDK ab 17 wählen. Die Maven-Ziele
(`package`, `test`) laufen direkt aus dem Maven-Fenster. Zum Starten aus IntelliJ eine Tomcat-Konfiguration
(*Run → Edit Configurations → Tomcat Server → Local*, Ultimate-Edition) mit dem Artefakt `fittrack-java:war`
und dem Application Context `/fittrack-java` anlegen. Alternativ die WAR wie oben kopieren.

---

## Konfiguration

Einstellungen stehen in `~/.fittrack/fittrack.properties` (Zeilen `SCHLÜSSEL=Wert`, `#` für Kommentare).
**Umgebungsvariablen gleichen Namens haben Vorrang.** Änderungen gelten nach einem Neustart von Tomcat
(oder Neu-Deployen). Ein anderes Verzeichnis lässt sich mit der Umgebungsvariablen `FITTRACK_HOME`
(bzw. der System-Property `fittrack.home`) wählen.

| Schlüssel | Standard | Bedeutung |
|---|---|---|
| `MASTER_KEY` | wird erzeugt | 32 Byte, Base64. Daraus werden die Schlüssel für Verschlüsselung und E-Mail-Suchindex abgeleitet |
| `DB_FILE` | `~/.fittrack/fittrack.db` | SQLite-Datenbank |
| `LOCAL_ONLY` | `true` | Nur Anfragen von diesem Rechner annehmen (Tomcat lauscht sonst im ganzen Netz) |
| `SECURE_COOKIES` | `false` | Hinter HTTPS auf `true` setzen |
| `ANTHROPIC_API_KEY` | – | Claude API aktivieren (Key aus platform.claude.com) |
| `AI_MODEL` | `claude-sonnet-5` | Modell |
| `AI_EFFORT` | `medium` | `low`, `medium`, `high`, `xhigh`, `max` |
| `AI_MONTHLY_TOKEN_LIMIT` | `300000` | Tokens pro Nutzer und Monat (Admin kann pro Nutzer abweichen) |
| `AI_GLOBAL_MONTHLY_TOKEN_LIMIT` | `3000000` | Tokens aller Nutzer pro Monat |
| `AI_DAILY_LIMIT` | `20` | Plan-Generierungen pro Nutzer und Tag |
| `USDA_API_KEY` | – | USDA FoodData Central aktivieren (kostenlos: fdc.nal.usda.gov/api-key-signup) |
| `MOCK_AI_DELAY_MS` | `600` | Künstliche Wartezeit des Vorlagen-Generators |

Keys werden nie geloggt und nie an den Browser geschickt. Ohne `ANTHROPIC_API_KEY` erstellt der
Vorlagen-Generator die Pläne, der Coach antwortet im Demo-Modus. Ohne `USDA_API_KEY` sucht FitTrack nur in der
deutschen Lebensmitteldatenbank.

---

## Frontend bauen

Das gebaute Frontend liegt bereits in `src/main/webapp`, `./mvnw package` braucht deshalb kein Node.js.
Nach Änderungen am Frontend (Node.js 22 oder neuer):

```bash
cd frontend
npm install
npm run build        # schreibt nach ../src/main/webapp (WEB-INF bleibt erhalten)
cd .. && ./mvnw package
```

Entwicklung mit Auto-Reload: Tomcat starten, dann `npm run dev` in `frontend/` →
http://127.0.0.1:8081/fittrack-java/ (API-Anfragen gehen an den Tomcat auf Port 8080).

Alle Adressen im Frontend sind relativ (`api/...`, `css/style.css`), Webpack nutzt `publicPath: 'auto'`.
Deshalb funktioniert die App unter jedem Context-Path, nicht nur unter `/fittrack-java/`.

---

## Demo-Daten und Admin

Beide Werkzeuge nutzen dieselbe Konfiguration und Datenbank wie Tomcat (`~/.fittrack/`) und dürfen
laufen, während Tomcat läuft.

```bash
# Demo-Zugänge mit 90 Tagen Beispieldaten anlegen bzw. zurücksetzen (eigene Konten bleiben unberührt)
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.SeedDemo

# Ein bestehendes Konto zum Admin machen (inkl. KI-Zugriff)
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.MakeAdmin -Dexec.args="deine@email.de"
```

| Konto | E-Mail / Passwort | Rolle |
|---|---|---|
| Demo-Nutzer | demo@fittrack.local / Demo1234! | KI freigegeben, 90 Tage Beispieldaten |
| Admin | admin@fittrack.local / Admin1234! | Admin-Bereich (KI-Freigaben, Tokenlimits) |
| Lena, Tom | lena@fittrack.local, tom@fittrack.local | warten auf KI-Freigabe |

Die Demo-Passwörter stehen nur hier. Das Programm gibt sie nicht aus.

---

## Aufbau

Schichten wie im Original: **Servlets** (Eingaben prüfen) → **Services** (Fachlogik) → **Repositories**
(JDBC mit PreparedStatements, Ver-/Entschlüsselung).

```
fittrack-java/
├── pom.xml, mvnw, .mvn/              Maven-Projekt (WAR, Java 17, servlet-api „provided“)
├── frontend/                         HTML/CSS/JS (Kopie des Original-Frontends, angepasst an den Context-Path)
├── tools/                            Node-Skripte, die die Referenzdaten aus dem Original erzeugen
└── src/
    ├── main/java/de/fittrack/
    │   ├── config/                   AppConfig (~/.fittrack + Umgebungsvariablen), Modellpreise
    │   ├── web/listener/             AppLifecycleListener: Start, Sitzungen aufräumen, sauberes Herunterfahren
    │   ├── web/filter/               LocalOnly, SecurityHeaders (CSP), ApiBase, Session, Csrf, Auth, RateLimit, Admin
    │   ├── web/servlet/              Health, Auth, Profile, Body, Training, Nutrition, Ai, Admin, ApiNotFound
    │   ├── web/support/              ApiServlet (Router, PATCH, Fehler → JSON), NdjsonStream, Cookies
    │   ├── domain/                   Konstanten und Datumsfunktionen (aus shared/)
    │   ├── lib/                      Crypto, Json (Zahlenformat wie JavaScript), Validate, HttpError, Ics, Js
    │   ├── db/                       Database: Verbindungspool, Transaktionen, Schema, Migration
    │   ├── repository/               Nutzer, Sitzungen, Messwerte, Pläne, Trainings, Ernährung, KI-Nutzung, Einstellungen
    │   ├── service/                  Berechnungen, Analysen, Dashboard, Ernährung, Training, Essenspläne, Health-Import, KI-Zugang
    │   ├── service/ai/               Claude (SDK), Schemas, Validatoren, Vorlagen-Generatoren, Coach (Tools, Demo-Chat)
    │   ├── service/food/             Lebensmittel: deutsche Datenbank, USDA, Übersetzung der Suchbegriffe
    │   └── cli/                      SeedDemo, MakeAdmin
    ├── main/resources/               schema.sql, constants.json, food/ (Lebensmittel, Rezepte, Wörterbuch)
    ├── main/webapp/                  gebautes Frontend + WEB-INF/web.xml (Filter-Reihenfolge, Fehlerseite)
    └── test/                         JUnit 5 (73 Tests) mit Embedded Tomcat und nachgebauten APIs
```

Die Filter-Reihenfolge steht in `web.xml`, weil sie bei `@WebFilter` laut Spezifikation nicht festgelegt ist.

---

## Tests

`./mvnw test` führt 73 Tests aus. Jede Testklasse läuft in einer eigenen JVM mit eigenem Master-Key und
eigener Datenbank. Umgebungsvariablen wie ein echter API-Key werden ignoriert, es geht keine Anfrage nach außen.

| Testklasse | Inhalt (Port von …) |
|---|---|
| `GoldenMasterTest` | Byte-Vergleich mit dem Node-Original: 600 Trainingspläne + Prüfung, 45 Essenspläne, Kalorienziele, Energielevel, Fitnessalter, .ics, Lebensmittelsuche |
| `CalculationsTest` | `calculations.test.js` |
| `GeneratorsTest` | `generators.test.js` (Vorlagen-Generatoren, Plan-Validatoren) |
| `IcsTest` | `ics.test.js` |
| `CryptoTest` | `crypto.test.js` + Entschlüsseln von Werten und Prüfen von Passwort-Hashes aus dem Original |
| `ApiTest`, `AuthApiTest`, `AiApiTest`, `RateLimitTest` | `api.test.js`: Mandantentrennung, CSRF, Cookie, keine Klartextdaten, Konto löschen, KI-Freigabe, Admin, Demo-Coach, Filter |
| `ClaudeApiTest` | `claude.test.js` gegen eine nachgebaute Claude API (SSE-Streaming) |
| `UsdaApiTest` | `usda.test.js` gegen einen nachgebauten USDA-Server |
| `CliTest` | Demo-Daten und Admin-Werkzeug |

Die Referenzdaten (`src/test/resources/node-golden.json`, `node-crypto-vectors.json`) wurden mit den Skripten in
`tools/` aus dem Original erzeugt, z. B. `node tools/node-golden.mjs "file:///pfad/zum/Original" > src/test/resources/node-golden.json`.

---

## Unterschiede zum Original

| Bereich | Original (Node.js) | Java-Version |
|---|---|---|
| Laufzeit | Express, Router, Middleware | Tomcat 9: `@WebServlet`, `@WebFilter`, `@WebListener` |
| Adresse | `http://localhost:3000/` (Root) | `http://localhost:8080/fittrack-java/`. Frontend-URLs relativ, Cookie-Pfad `/fittrack-java` |
| Konfiguration | `.env` im Projekt | `~/.fittrack/fittrack.properties` außerhalb der WAR, Umgebungsvariablen haben Vorrang |
| Datenbank | `server/data/fittrack.db` | `~/.fittrack/fittrack.db` (übersteht Neu-Deployen) |
| Erreichbarkeit | lauscht nur auf 127.0.0.1 | Tomcat lauscht im ganzen Netz, deshalb `LocalOnlyFilter` (abschaltbar mit `LOCAL_ONLY=false`) |
| SQLite | eine synchrone Verbindung | Verbindungspool, WAL, `BEGIN IMMEDIATE`, Transaktion pro Thread (Tomcat bedient Anfragen parallel) |
| Streaming (NDJSON) | Abbruch sofort über `res.on('close')` | Abbruch wird beim nächsten Schreiben erkannt, deshalb alle 5 s eine Leerzeile (das Frontend ignoriert sie) |
| scrypt | `node:crypto` | BouncyCastle, höchstens 2 Berechnungen gleichzeitig (128 MB je Hash). Format identisch |
| Claude | TypeScript-SDK | offizielles Java-SDK (`com.anthropic:anthropic-java` 3.6.0). Die WAR wird dadurch ca. 64 MB groß |
| Statusabfrage | – | neu: `GET /api/health` (ohne Anmeldung, prüft die Datenbank) |
| Unbekannte Seiten | „Cannot GET …“ | eigene `404.html` (ohne Server-Version) |
| Admin-/Seed-Skript | `npm run admin`, `npm run seed` | Java-Programme über den Maven Wrapper (siehe oben) |
| Seed | gibt den Demo-Nutzer vor dem Plan frei | gibt erst danach frei: Seeden ruft nie die kostenpflichtige KI auf. Passwörter werden nicht ausgegeben |
| Dev-Server | Port 8080 → Backend 3000 | Port 8081 → Tomcat 8080 |
| Tests | `node:test`, Fake-Client, `fetch`-Ersatz | JUnit 5, Embedded Tomcat, nachgebaute HTTP-Server. Der „API-Fehler“-Test nutzt eine HTTP-400-Antwort |
| Nicht portiert | `npm run sample:health` | Node-Skript für eine Beispiel-Exportdatei. Die fertige ZIP liegt im Original unter `beispieldaten/` |

**Datenübernahme:** Das Verschlüsselungsformat ist identisch (HKDF-Ableitung, Bindung an Tabelle und Nutzer,
`v1.<iv>.<tag>.<daten>`, scrypt-Format, HMAC-Suchindex). Eine Datenbank des Originals ist mit ihrem alten
Master-Key also auch hier lesbar: Kopie der Datei per `DB_FILE` angeben und `MASTER_KEY` aus der alten `.env`
übernehmen. Das passiert nicht automatisch.

## Bekannte Grenzen

- Wie im Original: kein „Passwort vergessen“, USDA liefert nur englische Namen, KI-Essenspläne nutzen nur die
  deutsche Lebensmitteldatenbank.
- Lokales Projekt ohne HTTPS. Für einen echten Betrieb Tomcat hinter HTTPS betreiben, `SECURE_COOKIES=true`
  und bei einem Reverse Proxy `LOCAL_ONLY=false` setzen.
- Rate-Limits zählen im Arbeitsspeicher und beginnen nach einem Neustart von vorn (wie im Original).
- Alle Werte sind Schätzungen und keine medizinische Beratung.
