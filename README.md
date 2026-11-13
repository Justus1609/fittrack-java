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
./mvnw clean package                                   # baut target/fittrack-java.war (inkl. 139 Tests)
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

In der Community-Edition gibt es keine Tomcat-Konfiguration. Dort startet das Maven-Profil `dev` die WAR
direkt in einem eigenen Tomcat 9 auf Port 8090, ohne Kopieren nach `webapps/`:

```bash
./mvnw -Pdev package cargo:run      # http://localhost:8090/fittrack-java/ , beenden mit Strg+C
```

Das Profil nutzt die Tomcat-Installation aus der Property `tomcat.home` in der `pom.xml`
(Standard `~/Server/apache-tomcat-9.0.123`) und verändert sie nicht.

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
| `TELEGRAM_BOT_TOKEN` | – | Telegram-Bot einrichten (Token von @BotFather), siehe [Essensplan per Telegram](#essensplan-per-telegram) |
| `MOCK_AI_DELAY_MS` | `600` | Künstliche Wartezeit des Vorlagen-Generators |
| `LOG_LEVEL` | `INFO` | `SEVERE`, `WARNING`, `INFO`, `FINE`. FitTrack schreibt zusätzlich nach `logs/fittrack.JJJJ-MM-TT.log` |

Ungültige Werte (Tippfehler im Modellnamen, Limit 0) fallen auf den Standard zurück. FitTrack meldet sie beim
Start im Log (`[config] …`) und im Admin-Bereich unter *System*.

Keys werden nie geloggt und nie an den Browser geschickt. Ohne `ANTHROPIC_API_KEY` erstellt der
Vorlagen-Generator die Pläne, der Coach antwortet im Demo-Modus. Ohne `USDA_API_KEY` sucht FitTrack nur in der
deutschen Lebensmitteldatenbank.

---

## Frontend bauen

**`frontend/` in diesem Projekt ist die maßgebliche Quelle des Frontends.** Es ist aus dem Frontend des
Node-Originals entstanden, enthält inzwischen aber alle Erweiterungen (Barcode-Scanner, Kontosicherheit,
Kalender-Abo und weitere) und die Anpassung an den Context-Path. Änderungen gehören nur noch hierher; das
Frontend im Node-Projekt wird nicht mehr nachgezogen.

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

## Profilbild, Avatar und Serien

Jeder Nutzer gestaltet sein Profilbild selbst (*Profil → Profilbild anpassen*). Es erscheint in der Seitenleiste,
neben der Begrüßung auf dem Dashboard und im Profil.

- **Avatar:** Hautfarbe, Frisur, Haarfarbe, Augenpartie und Hintergrundfarbe sind frei wählbar.
- **Foto:** Bild auswählen und den Ausschnitt festlegen. Der Browser schneidet es quadratisch zu und verkleinert es
  auf 320 × 320 Pixel; das Original mit seinen Metadaten (z. B. dem Aufnahmeort) verlässt das Gerät nicht.
  Der Server nimmt nur echte JPEG- und PNG-Dateien an und speichert sie verschlüsselt. Nur der Nutzer selbst sieht es.
- **Initialen:** die Anfangsbuchstaben des Namens auf einer Farbe nach Wahl (Standard für neue Konten).

Objekte für den Avatar schalten Nutzer mit zwei Serien frei:

| Serie | Was zählt | Objekte (nötige Länge) |
|---|---|---|
| Ernährungstagebuch | Tage in Folge mit mindestens einem Eintrag | Runde Brille (3), Cap (7), Mütze (14), Kochmütze (30), Pilotenbrille (60), Goldkette (100) |
| Training | Wochen in Folge (Montag bis Sonntag) mit mindestens 2 Trainingstagen | Stirnband (1), Handtuch (2), Schnelle Sonnenbrille (4), Medaille (8), Kopfhörer (12), Krone (26) |

Der laufende Tag bzw. die laufende Woche darf noch offen sein, ohne dass die Serie reißt. Ein freigeschaltetes
Objekt bleibt erhalten, auch wenn die Serie später endet; nur „Alle Daten zurücksetzen“ im Profil nimmt es wieder.
**Admins haben sofort alle Objekte.** Regeln und Schwellen stehen in `domain/AvatarCatalog.java`, die Zeichnungen
in `frontend/js/ui/avatar.js`; `AvatarCatalogTest` hält beide zusammen. Die Demo-Konten haben bereits Avatare
(der Demo-Nutzer mit Cap und Sonnenbrille aus seinen Serien, der Admin mit Krone).

---

## Essensplan per Telegram

FitTrack schickt jedem Nutzer zu seinen Essenszeiten die passende Mahlzeit aus dem aktuellen Essensplan:
Gericht, Zutaten mit Mengen, Kalorien und Nährwerte, formatiert für Telegram.

**Einmal einrichten (Betreiber):**

1. In Telegram **@BotFather** anschreiben, `/newbot` senden und Name sowie Benutzername des Bots festlegen.
2. Den Token, den BotFather nennt, in `~/.fittrack/fittrack.properties` eintragen: `TELEGRAM_BOT_TOKEN=123456789:ABC…`
3. Tomcat neu starten. Im Log steht dann `Telegram: Bot hinterlegt`.

**Nutzen (jeder Nutzer für sich):** *Profil → Telegram → Mit Telegram verbinden*, den Link bzw. QR-Code in Telegram
öffnen und auf **Start** tippen. Danach die Essenszeiten festlegen, „Essensplan per Telegram schicken“ einschalten
und speichern. „Testnachricht schicken“ zeigt sofort, wie eine Mahlzeit aussieht. `/stop` im Chat pausiert die Nachrichten.

Gut zu wissen:

- Nachrichten kommen nur, solange FitTrack läuft. War es zur Essenszeit aus, wird bis zu 30 Minuten nachgeholt.
- Uhrzeiten gelten in der Zeitzone des Servers. Jede Mahlzeit geht pro Tag höchstens einmal hinaus.
- Gibt es für heute keinen Essensplan, kommt ein Hinweis, höchstens einmal pro Woche.
- Der Verbindungslink gilt 15 Minuten und einmal; gespeichert wird nur sein HMAC, die Chat-ID liegt verschlüsselt vor.
- Der Bot-Token verlässt den Server nur in Richtung Telegram und steht in keinem Log. Die Nachrichten selbst laufen
  über die Server von Telegram und sind dort nicht Ende-zu-Ende-verschlüsselt; deshalb schaltet jeder Nutzer die Funktion selbst ein.
- FitTrack holt neue Nachrichten an den Bot ab (`getUpdates`), statt sie sich zustellen zu lassen (Webhook):
  Ein Webhook bräuchte eine öffentlich erreichbare HTTPS-Adresse.

---

## Sicherung und Datenübernahme

Datenbank und Master-Key gehören immer zusammen gesichert. Das Werkzeug kopiert beides und darf laufen,
während Tomcat läuft (ein einfaches `cp` der `.db`-Datei würde die jüngsten Änderungen aus der WAL-Datei verlieren):

```bash
tools/backup.sh                     # nach ~/.fittrack/backups/JJJJMMTT-HHMMSS/
tools/backup.sh /pfad/zum/ziel      # in einen eigenen, leeren Ordner
```

Die Daten der Node-Version lassen sich samt ihrem Master-Key übernehmen (Tomcat vorher stoppen):

```bash
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.ImportNodeData \
       "-Dexec.args=\"/pfad/zum/Node-Projekt\""
```

Das Node-Projekt bleibt unverändert, vorhandene Java-Daten werden vorher gesichert. Sind schon Konten in der
Java-Datenbank, bricht das Werkzeug ab; `--force` hinter dem Pfad ersetzt sie.
Zurückspielen einer Sicherung und alle Einzelheiten: [docs/betrieb.md](docs/betrieb.md).

---

## Dokumentation

| Datei | Inhalt |
|---|---|
| [docs/openapi.yaml](docs/openapi.yaml) | API-Referenz mit allen 95 Endpunkten (OpenAPI 3.0), anzusehen z. B. in editor.swagger.io |
| [docs/architektur-entscheidungen.md](docs/architektur-entscheidungen.md) | Warum Servlets ohne Framework, SQLite mit Schreibsperre, `ObjectNode`, SDK, Streaming mit Lebenszeichen |
| [docs/filterkette.md](docs/filterkette.md) | Der Weg einer Anfrage durch die neun Filter, mit Diagrammen |
| [docs/betrieb.md](docs/betrieb.md) | HTTPS und Reverse Proxy (`RemoteIpValve`), Sicherung, Datenübernahme, Protokoll, Umstieg auf Tomcat 10/11 |

---

## Aufbau

Schichten wie im Original: **Servlets** (Eingaben prüfen) → **Services** (Fachlogik) → **Repositories**
(JDBC mit PreparedStatements, Ver-/Entschlüsselung).

```
fittrack-java/
├── pom.xml, mvnw, .mvn/              Maven-Projekt (WAR, Java 17, servlet-api „provided“)
├── frontend/                         HTML/CSS/JS – maßgebliche Quelle des Frontends, baut nach src/main/webapp
├── docs/                             API-Referenz (OpenAPI), Architektur-Entscheidungen, Filterkette, Betrieb
├── tools/                            e2e.sh (Prüfung am laufenden Tomcat), backup.sh, Node-Skripte für die Referenzdaten
├── .github/workflows/ci.yml          baut und testet bei jedem Push (Java 17 und 21)
└── src/
    ├── main/java/de/fittrack/
    │   ├── config/                   AppConfig (~/.fittrack + Umgebungsvariablen), Modellpreise
    │   ├── web/listener/             AppLifecycleListener: Start, Sitzungen aufräumen, sauberes Herunterfahren
    │   ├── web/filter/               LocalOnly, SecurityHeaders (CSP), ApiBase, Session, Csrf, Auth, RateLimit, Admin
    │   ├── web/servlet/              Health, Auth, Profile, Avatar, Telegram, Body, Training, Nutrition, Ai, Admin, ApiNotFound
    │   ├── web/support/              ApiServlet (Router, PATCH, Fehler → JSON), NdjsonStream, Cookies
    │   ├── domain/                   Konstanten und Datumsfunktionen (aus shared/), AvatarCatalog (Merkmale und Objekte)
    │   ├── lib/                      Crypto, Json (Zahlenformat wie JavaScript), Validate, HttpError, Ics, Js
    │   ├── db/                       Database: Verbindungspool, Transaktionen, Schema, Migration
    │   ├── repository/               Nutzer, Sitzungen, Messwerte, Pläne, Trainings, Ernährung, KI-Nutzung, Einstellungen, Profilbild
    │   ├── service/                  Berechnungen, Analysen, Dashboard, Ernährung, Training, Essenspläne, Health-Import, KI-Zugang,
    │   │                             Profilbild und Serien (AvatarService, Streaks)
    │   ├── service/ai/               Claude (SDK), Schemas, Validatoren, Vorlagen-Generatoren, Coach (Tools, Demo-Chat)
    │   ├── service/food/             Lebensmittel: deutsche Datenbank, USDA, Übersetzung der Suchbegriffe
    │   ├── service/telegram/         Essensplan per Telegram: Bot-API, Verbinden, Zeitplan, Nachrichtentexte
    │   └── cli/                      SeedDemo, MakeAdmin, Backup, ImportNodeData
    ├── main/resources/               schema.sql, constants.json, food/ (Lebensmittel, Rezepte, Wörterbuch)
    ├── main/webapp/                  gebautes Frontend + WEB-INF/web.xml (Filter-Reihenfolge, Fehlerseite)
    └── test/                         JUnit 5 (139 Tests) mit Embedded Tomcat und nachgebauten APIs
```

Die Filter-Reihenfolge steht in `web.xml`, weil sie bei `@WebFilter` laut Spezifikation nicht festgelegt ist.

---

## Tests

`./mvnw test` führt 139 Tests aus. Jede Testklasse läuft in einer eigenen JVM mit eigenem Master-Key und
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
| `DataToolsTest` | Sicherung und Übernahme der Node-Daten (falscher Schlüssel, vorhandene Konten, Einstellungen bleiben) |
| `FeaturesApiTest`, `SecurityApiTest`, `LoginLimitTest`, `RobustnessTest`, `NdjsonStreamTest`, `TotpTest` | Erweiterungen, Zwei-Faktor-Anmeldung, Limits pro Konto, Transaktionen, Streaming und Abbruch |
| `TelegramApiTest` | Essensplan per Telegram gegen eine nachgebaute Bot-API: Verbinden per Einmal-Link, Versand zur Essenszeit (genau einmal, Nachholfrist), `/stop`, blockierter Bot, Maskierung der Texte |
| `AvatarApiTest`, `StreaksTest`, `AvatarCatalogTest` | Profilbild: Avatar speichern, Foto-Prüfung (nur echte Bilder), Objekte per Serie und für Admins, Serien aus Kalendertagen, Abgleich mit dem Frontend |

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
Master-Key also auch hier lesbar. Das Werkzeug `ImportNodeData` übernimmt beides
(siehe [Sicherung und Datenübernahme](#sicherung-und-datenübernahme)).

## Bekannte Grenzen

- „Passwort vergessen“ geht nur mit einem Wiederherstellungscode, es gibt keinen E-Mail-Versand.
- Wie im Original: USDA liefert nur englische Namen, KI-Essenspläne nutzen nur die deutsche Lebensmitteldatenbank.
- Lokales Projekt ohne HTTPS. Für einen Betrieb hinter einem Reverse Proxy sind `SECURE_COOKIES=true`,
  `LOCAL_ONLY=false` und Tomcats `RemoteIpValve` nötig, sonst teilen sich alle Nutzer ein Login-Limit
  (Anleitung in [docs/betrieb.md](docs/betrieb.md)).
- Die WAR ist für Tomcat 9 (`javax.servlet`) gebaut. Für Tomcat 10/11 siehe
  [docs/betrieb.md](docs/betrieb.md#umstieg-auf-tomcat-10-oder-11-jakarta).
- Rate-Limits zählen im Arbeitsspeicher und beginnen nach einem Neustart von vorn (wie im Original).
- Alle Werte sind Schätzungen und keine medizinische Beratung.
