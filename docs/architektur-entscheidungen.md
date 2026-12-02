# Architektur-Entscheidungen

Kurze Begründungen für die Entscheidungen, nach denen bei einer Vorstellung am häufigsten gefragt wird.
Jeder Abschnitt nennt den Anlass, die Entscheidung, die Folgen und die Alternative, die bewusst nicht
gewählt wurde. Die Nummern in Klammern verweisen auf `Verbesserungsvorschlaege.txt`.

| Nr. | Entscheidung |
|---|---|
| [1](#1-servlets-und-filter-ohne-framework) | Servlets und Filter ohne Framework |
| [2](#2-filter-reihenfolge-in-webxml) | Filter-Reihenfolge in `web.xml` |
| [3](#3-eigenes-sitzungs-cookie-statt-httpsession) | Eigenes Sitzungs-Cookie statt `HttpSession` |
| [4](#4-sqlite-mit-verbindungspool-und-globaler-schreibsperre) | SQLite mit Verbindungspool und globaler Schreibsperre |
| [5](#5-objectnode-statt-eigener-klassen) | `ObjectNode` statt eigener Klassen |
| [6](#6-anthropic-sdk-statt-eigenem-http-client) | Anthropic-SDK statt eigenem HTTP-Client |
| [7](#7-synchrones-streaming-mit-leerzeilen-als-lebenszeichen) | Synchrones Streaming mit Leerzeilen als Lebenszeichen |
| [8](#8-konfiguration-und-daten-außerhalb-der-war) | Konfiguration und Daten außerhalb der WAR |
| [9](#9-statische-singletons) | Statische Singletons |
| [10](#10-verschlüsselung-in-der-anwendung) | Verschlüsselung in der Anwendung |

---

## 1. Servlets und Filter ohne Framework

**Anlass.** Vorgabe ist ein Java-Backend auf Tomcat. Das Original ist eine Express-Anwendung mit Routen und
Middleware.

**Entscheidung.** Reines Servlet-API 4.0: je Bereich ein Servlet (`@WebServlet`), die Middleware als Filter
(`@WebFilter`), Start und Ende in einem `@WebListener`. Die kleine Basisklasse `ApiServlet` bildet das
Routing von Express nach (`get("/training/plans/:id", …)`) und ergänzt `PATCH`, das `HttpServlet` nicht kennt.

**Folgen.** Kein Web-Framework in der WAR, und der Aufbau entspricht dem Original fast Zeile für Zeile. Dafür ist Routing, Fehlerbehandlung und JSON-Ausgabe selbst geschrieben
(rund 700 Zeilen in `web/support/`).

**Nicht gewählt.** Spring Boot oder JAX-RS: mehr Komfort, aber eine eigene Laufzeit in der WAR und ein
Aufbau, der vom Original abweicht. Für ein Projekt, das Servlets zeigen soll, verdeckt ein Framework genau
den Teil, um den es geht.

## 2. Filter-Reihenfolge in `web.xml`

**Anlass.** Die neun Filter müssen in fester Reihenfolge laufen (siehe [filterkette.md](filterkette.md)).
Bei `@WebFilter` legt die Servlet-Spezifikation die Reihenfolge nicht fest.

**Entscheidung.** Filter und Servlets sind per Annotation registriert, die Reihenfolge steht als
`<filter-mapping>` in `web.xml`. Dort stehen außerdem nur Dinge, die Annotationen nicht können:
Fehlerseiten, das `DefaultServlet` mit vorkomprimierten Dateien, Cookie-Einstellungen.

**Folgen.** Die Reihenfolge ist an einer Stelle lesbar und wird von den Tests geprüft, weil der eingebettete
Tomcat dieselbe `web.xml` lädt.

## 3. Eigenes Sitzungs-Cookie statt `HttpSession`

**Anlass.** Tomcats `HttpSession` liegt im Arbeitsspeicher, endet beim Neu-Deployen und kennt in Servlet 4.0
kein `SameSite`.

**Entscheidung.** Sitzungen stehen in der Tabelle `sessions`. Das Cookie `fittrack_sid` enthält ein
Zufallstoken, in der Datenbank steht nur dessen Hash. Der `Set-Cookie`-Header wird selbst geschrieben
(`HttpOnly`, `SameSite=Strict`, Pfad gleich Context-Path, `Secure` mit `SECURE_COOKIES=true`).

**Folgen.** Anmeldungen überstehen Neustart und Neu-Deployen. Die Geräteübersicht und „andere Geräte
abmelden“ sind einfache Datenbankabfragen. Jede API-Anfrage kostet dafür eine Abfrage mehr.

## 4. SQLite mit Verbindungspool und globaler Schreibsperre

**Anlass.** Das Original nutzt eine einzige synchrone Verbindung; Node bearbeitet Anfragen nacheinander.
Tomcat bedient Anfragen parallel in vielen Threads. SQLite erlaubt beliebig viele Leser, aber nur einen
Schreiber.

**Entscheidung.**

- Sechs Verbindungen in einem Pool, WAL-Modus (Leser blockieren den Schreiber nicht).
- Transaktionen beginnen mit `BEGIN IMMEDIATE` und holen die Schreibsperre sofort. Das vermeidet den
  Fall, dass zwei Transaktionen erst lesen und dann beide schreiben wollen.
- Eine faire Sperre in der JVM (`Database.WRITE_LOCK`) lässt immer nur eine Transaktion laufen. Wartende
  kommen der Reihe nach dran, statt in SQLite mit `SQLITE_BUSY` zu scheitern.
- Alle Abläufe mit mehreren Schritten (Einheit abhaken und Training anlegen, Messwert einfügen oder
  ersetzen) laufen in `Database.transaction` (18).

**Folgen.** Ein Doppelklick auf „Erledigt“ erzeugt kein zweites Training mehr. Schreibzugriffe laufen
nacheinander; bei einem Nutzer auf dem eigenen Rechner ist das nicht messbar. Die Sperre gilt nur innerhalb
einer JVM: Die Kommandozeilen-Werkzeuge laufen in einem eigenen Prozess und verlassen sich auf
`busy_timeout` (10 Sekunden).

**Nicht gewählt.** PostgreSQL oder MySQL: richtig für viele gleichzeitige Nutzer, aber ein zusätzlicher
Dienst, der installiert sein muss. SQLite ist eine Datei neben dem Master-Key, und die Datenbank des
Originals lässt sich unverändert übernehmen.

## 5. `ObjectNode` statt eigener Klassen

**Anlass.** Im Original sind Pläne, Einheiten und Tagebucheinträge einfache JavaScript-Objekte. Die
Java-Version soll bei gleicher Eingabe byte-genau dieselbe Ausgabe liefern; das prüft der
`GoldenMasterTest` mit 600 Trainingsplänen und 45 Essensplänen aus dem Original.

**Entscheidung.** Diese Daten bleiben JSON-Bäume (`ObjectNode` von Jackson). Die Klasse `Json` sorgt für
dasselbe Zahlenformat wie JavaScript (`7` statt `7.0`, `NaN` wird `null`). Feste Typen gibt es dort, wo sie
ohne Risiko für die Ausgabe möglich waren: `User`, `UserContext` und die Eingaben der Generatoren sind
Records.

**Folgen.** Die Portierung ließ sich Funktion für Funktion gegen das Original prüfen. Der Preis: Ein
Tippfehler in einem Feldnamen fällt erst zur Laufzeit auf, und die IDE kann Felder nicht vervollständigen.

**Nicht gewählt.** Records für alle Entitäten mit Jackson-Serialisierung (25). Das ist der größte offene
Umbau. Er ist machbar, weil der Golden-Master-Test jede Abweichung in der Ausgabe sofort zeigt.

## 6. Anthropic-SDK statt eigenem HTTP-Client

**Anlass.** Pläne und Coach nutzen die Claude API mit Streaming, strukturierten Ausgaben (JSON nach
Schema) und Werkzeugaufrufen.

**Entscheidung.** Das offizielle Java-SDK (`com.anthropic:anthropic-java`). Der Client entsteht erst beim
ersten Aufruf, ohne API-Key startet die Anwendung trotzdem und nutzt den Vorlagen-Generator.

**Folgen.** Streaming, Wiederholungen bei Netzfehlern, Fehlertypen und neue API-Funktionen kommen vom SDK.
Die Tests laufen gegen einen nachgebauten Server (`FakeAnthropicServer`), es geht keine Anfrage nach außen.
Der Preis ist die Größe: Die WAR hat rund 64 MB, davon etwa 41 MB für das SDK und seine Abhängigkeiten.

**Nicht gewählt.** Ein eigener Client mit `java.net.http` (16a): spart rund 45 MB, bedeutet aber, das
Streaming-Format (SSE), Wiederholungen und jede API-Änderung selbst zu pflegen.

## 7. Synchrones Streaming mit Leerzeilen als Lebenszeichen

**Anlass.** Eine Plan-Generierung dauert bis zu einigen Minuten. Die Antwort kommt als NDJSON-Stream (eine
JSON-Zeile pro Ereignis), damit der Browser Fortschritt zeigen kann und kein Timeout greift. Node erfährt
über ein Ereignis sofort, wenn der Browser abbricht. Ein Servlet merkt das erst, wenn es schreibt.

**Entscheidung.** Während einer Pause schickt `NdjsonStream` alle fünf Sekunden eine Leerzeile; das Frontend
ignoriert sie. Schlägt das Schreiben fehl, gilt die Anfrage als abgebrochen, und der Aufruf der Claude API
wird beendet, damit keine Tokens mehr anfallen. Ein Taktgeber-Thread bedient alle Streams und schreibt nie
selbst; jeder Stream hat ein eigenes Lock mit Zeitlimit, damit ein hängender Client die anderen nicht
aufhält (24).

**Folgen.** Ein Abbruch wird nach höchstens fünf Sekunden erkannt. Jeder laufende Stream belegt einen
Tomcat-Thread; bei 200 Threads und wenigen Nutzern reicht das.

**Nicht gewählt.** Asynchrone Servlets mit eigenem Executor (23): nötig bei vielen gleichzeitigen
Generierungen, lokal ohne spürbaren Nutzen und deutlich schwerer nachzuvollziehen.

## 8. Konfiguration und Daten außerhalb der WAR

**Anlass.** Das Original liest eine `.env` im Projektordner und legt die Datenbank daneben. In Tomcat wird
der ausgepackte Ordner der Anwendung bei jedem Neu-Deployen gelöscht.

**Entscheidung.** Alles Veränderliche liegt in `~/.fittrack/` (änderbar mit `FITTRACK_HOME`):
`fittrack.properties` mit dem Master-Key (Rechte 600) und `fittrack.db`. Umgebungsvariablen gleichen Namens
haben Vorrang. Beim Start werden die Einstellungen geprüft; ungültige Werte fallen auf den Standard zurück
und erscheinen als Warnung im Log und im Admin-Bereich (7).

**Folgen.** Eine neue WAR ersetzt nur Code. Schlüssel und Daten landen nie im Repository und nie in der
WAR. Wer die Anwendung auf einen anderen Rechner bringt, muss den Ordner eigens mitnehmen
(siehe [betrieb.md](betrieb.md#sicherung)).

## 9. Statische Singletons

**Anlass.** Datenbank, Kryptografie und Konfiguration werden an sehr vielen Stellen gebraucht. Im Original
sind es Module, die einmal geladen werden.

**Entscheidung.** `Database`, `Crypto` und `AppConfig` sind statisch und werden vom
`AppLifecycleListener` beim Start eingerichtet und beim Ende geschlossen.

**Folgen.** Der Code bleibt nah am Original und kommt ohne Durchreichen von Objekten aus. Dafür braucht
jede Testklasse eine eigene JVM mit eigener Datenbank und eigenem Schlüssel (`reuseForks=false`), was den
Build auf rund 45 Sekunden verlängert.

**Nicht gewählt.** Instanzen im `ServletContext` (29): schnellere Tests, aber ein Umbau fast aller Klassen.

## 10. Verschlüsselung in der Anwendung

**Anlass.** Gesundheitsdaten sind besonders schützenswert. Wer nur die Datenbankdatei bekommt (etwa aus
einer Sicherung), soll nichts lesen können.

**Entscheidung.** Wie im Original: Sensible Felder werden vor dem Speichern mit AES-256-GCM verschlüsselt.
Der Schlüssel wird per HKDF aus dem Master-Key abgeleitet, jeder Wert ist an Tabelle und Nutzer-ID gebunden.
Ein Wert lässt sich deshalb nicht in die Zeile eines anderen Nutzers kopieren. E-Mail-Adressen stehen
verschlüsselt in der Datenbank; gesucht wird über einen HMAC der Adresse. Passwörter werden mit scrypt
gehasht, höchstens zwei Berechnungen gleichzeitig (je 128 MB), weitere warten bis zu 20 Sekunden und
bekommen sonst 503 (32).

**Folgen.** Das Format ist mit dem Original identisch; `CryptoTest` entschlüsselt Werte und prüft
Passwort-Hashes, die Node erzeugt hat. Deshalb funktioniert die Datenübernahme. SQL kann in verschlüsselten
Feldern nicht suchen oder sortieren; Auswertungen entschlüsseln im Arbeitsspeicher. Geht der Master-Key
verloren, sind die Daten verloren.

**Nicht gewählt.** Eine verschlüsselte Datenbankdatei (SQLCipher): schützt die Datei als Ganzes, bindet
aber keine Werte an Nutzer und braucht eine eigene native Bibliothek.
