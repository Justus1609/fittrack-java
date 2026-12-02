# Betrieb: HTTPS und Proxy, Sicherung, Datenübernahme, Protokoll, Tomcat 10+

FitTrack ist für den lokalen Betrieb auf dem eigenen Rechner gebaut. Dieses Dokument beschreibt, was darüber
hinaus zu beachten ist.

- [Betrieb mit HTTPS hinter einem Reverse Proxy](#betrieb-mit-https-hinter-einem-reverse-proxy)
- [Sicherung](#sicherung)
- [Daten der Node-Version übernehmen](#daten-der-node-version-übernehmen)
- [Protokoll](#protokoll)
- [Umstieg auf Tomcat 10 oder 11 (Jakarta)](#umstieg-auf-tomcat-10-oder-11-jakarta)

---

## Betrieb mit HTTPS hinter einem Reverse Proxy

Tomcat spricht hier weiter HTTP auf Port 8080, davor steht ein Proxy (nginx, Apache, Caddy), der HTTPS
übernimmt. Ohne weitere Einstellung sieht Tomcat dann als Absender jeder Anfrage nur die Adresse des Proxys.
Das hat zwei Folgen:

- `LocalOnlyFilter` hält alle Besucher für „diesen Rechner“ (wenn der Proxy auf derselben Maschine läuft).
- Das Login-Limit (20 Versuche in 15 Minuten pro IP-Adresse) und das Limit für Kalender-Abos gelten für
  alle Nutzer gemeinsam. Ein einzelner Angreifer kann damit alle aussperren.

### 1. Tomcat die echte Absender-Adresse geben (RemoteIpValve)

In `$CATALINA_HOME/conf/server.xml` innerhalb von `<Host>` eintragen:

```xml
<Valve className="org.apache.catalina.valves.RemoteIpValve"
       remoteIpHeader="x-forwarded-for"
       protocolHeader="x-forwarded-proto"
       internalProxies="127\.0\.0\.1|::1|0:0:0:0:0:0:0:1" />
```

`internalProxies` nennt die Adressen, denen Tomcat den Header glaubt. Dort darf nur der eigene Proxy stehen.
Sonst könnte jeder Besucher mit einem selbst gesetzten `X-Forwarded-For` eine beliebige Adresse vortäuschen
und damit das Login-Limit umgehen. Danach liefert `request.getRemoteAddr()` die Adresse des Besuchers, und
beide Filter arbeiten wieder pro Besucher.

### 2. Tomcat nur für den Proxy erreichbar machen

Damit niemand am Proxy vorbei direkt auf Port 8080 zugreift, den Connector in `server.xml` an die
Loopback-Adresse binden:

```xml
<Connector port="8080" protocol="HTTP/1.1" address="127.0.0.1" … />
```

### 3. Einstellungen in `~/.fittrack/fittrack.properties`

```properties
# Besucher kommen jetzt von außen. Den Schutz vor direktem Zugriff übernimmt Schritt 2.
LOCAL_ONLY=false
# Das Sitzungs-Cookie nur über HTTPS senden
SECURE_COOKIES=true
```

### 4. Den Proxy einstellen

Der Proxy muss den ursprünglichen `Host`-Header durchreichen. Der `CsrfFilter` vergleicht ihn mit dem
`Origin`-Header des Browsers; stimmt er nicht, werden alle ändernden Anfragen mit 403 abgelehnt.
Für die Streaming-Antworten (Plan-Generierung, KI-Coach) muss außerdem die Pufferung aus sein, sonst kommt
der Fortschritt erst am Ende an.

Beispiel nginx:

```nginx
server {
    listen 443 ssl;
    server_name fittrack.example.org;
    # ssl_certificate … / ssl_certificate_key …

    location /fittrack-java/ {
        proxy_pass http://127.0.0.1:8080/fittrack-java/;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_http_version 1.1;
        proxy_buffering off;       # NDJSON-Streams sofort weiterreichen
        proxy_read_timeout 300s;   # lange KI-Antworten nicht abschneiden
    }
}
```

Bei Apache entspricht dem `ProxyPreserveHost On` zusammen mit `ProxyPass` und `ProxyPassReverse`.

### 5. Prüfen

- `curl https://fittrack.example.org/fittrack-java/api/health` liefert `{"status":"ok", …}`.
- Im Admin-Bereich unter *System* stehen `localOnly: false` und `secureCookies: true`.
- Nach dem Anmelden zeigt die Geräteübersicht im Profil die eigene Sitzung; das Cookie trägt `Secure`.

Weiter gilt: Die Rate-Limits zählen im Arbeitsspeicher eines Tomcat. Mehrere Tomcat-Instanzen hinter einem
Lastverteiler teilen sie nicht, und SQLite als Datei passt ohnehin nur zu einer Instanz.

---

## Sicherung

Zu sichern sind immer **zwei Dinge zusammen**:

| Datei | Inhalt |
|---|---|
| `~/.fittrack/fittrack.db` | alle Daten, die sensiblen Felder verschlüsselt |
| `~/.fittrack/fittrack.properties` | der `MASTER_KEY`, mit dem diese Felder entschlüsselt werden |

Eine Datenbank ohne ihren Schlüssel ist wertlos, ein Schlüssel ohne Datenbank auch.

SQLite läuft im WAL-Modus. Die jüngsten Änderungen stehen deshalb zeitweise nur in `fittrack.db-wal` und
noch nicht in `fittrack.db`. Wer bei laufendem Tomcat nur die `.db`-Datei kopiert, verliert sie oder bekommt
eine beschädigte Kopie. Das Sicherungswerkzeug kopiert die Datenbank mit `VACUUM INTO`. Das ergibt eine
vollständige Datei und darf laufen, während Tomcat läuft:

```bash
tools/backup.sh                    # nach ~/.fittrack/backups/JJJJMMTT-HHMMSS/
tools/backup.sh /Volumes/USB/fit   # in einen eigenen, leeren Ordner
```

Das Skript ruft `de.fittrack.cli.Backup` auf. Ordner und Dateien sind nur für den eigenen Benutzer lesbar
(Rechte 700 und 600), weil der Master-Key darin liegt. Die Sicherung gehört aus demselben Grund nicht in
einen geteilten Cloud-Ordner.

**Zurückspielen:**

1. Tomcat stoppen.
2. `fittrack.db` und `fittrack.properties` aus der Sicherung nach `~/.fittrack/` kopieren.
3. In `~/.fittrack/` die Dateien `fittrack.db-wal` und `fittrack.db-shm` löschen (sie gehören zur alten Datenbank).
4. Tomcat starten.

---

## Daten der Node-Version übernehmen

Beide Versionen nutzen dasselbe Datenbankschema und dasselbe Verschlüsselungsformat. Die Datenbank des
Originals lässt sich deshalb übernehmen, wenn ihr `MASTER_KEY` aus der `.env` mitkommt:

```bash
# Tomcat vorher stoppen
./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.ImportNodeData \
       "-Dexec.args=\"/pfad/zum/Node-Projekt\""
```

Die Anführungszeichen um den Pfad sind nötig, wenn er Leerzeichen enthält.

Das Werkzeug

1. liest `MASTER_KEY` und, falls gesetzt, `DB_FILE` aus der `.env` (Standard: `server/data/fittrack.db`),
2. arbeitet auf einer Kopie und prüft, ob sich alle Konten mit dem Schlüssel entschlüsseln lassen. Das
   Node-Projekt wird nie verändert. Passt der Schlüssel nicht, bricht es ab, ohne etwas zu ändern,
3. sichert vorhandene Java-Daten nach `~/.fittrack/backups/`,
4. ersetzt `~/.fittrack/fittrack.db` und trägt den `MASTER_KEY` in `fittrack.properties` ein. Alle anderen
   Einstellungen (API-Keys, Limits) bleiben stehen.

Gibt es in der Java-Datenbank schon Konten, bricht das Werkzeug ab. Mit `--force` hinter dem Pfad ersetzt es
sie trotzdem; die Sicherung aus Schritt 3 wird auch dann angelegt. Zusammenführen lassen sich zwei
Datenbanken nicht, weil jede mit ihrem eigenen Schlüssel verschlüsselt ist.

Nach dem Start von Tomcat ergänzt FitTrack die Spalten für die neueren Funktionen (Zwei-Faktor-Anmeldung,
Kalender-Abo, Geräteübersicht) von selbst. Anmelden geht mit den Zugangsdaten aus der Node-Version.
Wiederherstellungscodes gibt es für übernommene Konten noch nicht; sie lassen sich im Profil erzeugen.

Ist die Umgebungsvariable `MASTER_KEY` gesetzt, hat sie Vorrang vor der Datei. Das Werkzeug bricht dann ab,
wenn sie nicht zum übernommenen Schlüssel passt.

---

## Protokoll

FitTrack schreibt über `java.util.logging`:

- nach `$CATALINA_BASE/logs/catalina.out` (wie jede Webanwendung),
- zusätzlich in eine eigene Datei `$CATALINA_BASE/logs/fittrack.JJJJ-MM-TT.log`, die 30 Tage aufbewahrt wird.
  Das regelt `src/main/resources/logging.properties`; Tomcat liest die Datei nur für diese Webanwendung.

Das Level steht in `~/.fittrack/fittrack.properties`:

```properties
LOG_LEVEL=FINE     # SEVERE, WARNING, INFO (Standard), FINE
```

`FINE` zeigt zusätzlich abgebrochene Verbindungen und Details der HTTP-Clients. Ungültige Einstellungen
(Tippfehler in `AI_MODEL`, `AI_EFFORT`, Limits) meldet FitTrack beim Start mit dem Präfix `[config]` und im
Admin-Bereich unter *System*. API-Keys, Master-Key, Passwörter und Gesundheitsdaten werden nie protokolliert.

Präfixe zum Suchen: `[FitTrack]` Start und Ende, `[config]` Einstellungen, `[Fehler]` unerwartete Ausnahmen
mit Stacktrace, `[KI]` Fehler der Claude API, `[Wartung]` Aufräumen abgelaufener Sitzungen.

---

## Umstieg auf Tomcat 10 oder 11 (Jakarta)

Tomcat 9 ist die letzte Linie mit dem Paket `javax.servlet`. Ab Tomcat 10 heißt dasselbe API
`jakarta.servlet`. Eine für Tomcat 9 gebaute WAR startet dort nicht ohne Umwandlung.

### Ohne Änderung am Code

Tomcat 10 und 11 wandeln alte Anwendungen beim Deployen selbst um: die WAR nach `webapps-javaee/` legen
(der Ordner muss gegebenenfalls angelegt werden) statt nach `webapps/`. Tomcat schreibt die umgewandelte
Fassung dann nach `webapps/`. Dasselbe leistet das Werkzeug „Apache Tomcat Migration Tool for Jakarta EE“
auf der Kommandozeile:

```bash
java -jar jakartaee-migration-*-shaded.jar target/fittrack-java.war target/fittrack-jakarta.war
```

### Mit Änderung am Code

FitTrack nutzt vom Servlet-API nur Filter, Servlets, einen Listener und Cookies. Die Umstellung besteht aus:

| Stelle | Änderung |
|---|---|
| alle Klassen unter `web/` und `testsupport/` | `import javax.servlet.` wird zu `import jakarta.servlet.` |
| `pom.xml` | `javax.servlet:javax.servlet-api:4.0.1` wird zu `jakarta.servlet:jakarta.servlet-api` (6.0 für Tomcat 10.1, 6.1 für Tomcat 11) |
| `pom.xml` | `tomcat.version` für die Tests und `tomcat.home` für das Profil `dev` anheben |
| `WEB-INF/web.xml` | Namensraum `https://jakarta.ee/xml/ns/jakartaee`, Schema `web-app_6_0.xsd`, `version="6.0"` |
| `web/support/Cookies.java` | kann bleiben. Ab Servlet 6.0 ginge `SameSite` auch über `Cookie.setAttribute` |

Die Tests starten einen eingebetteten Tomcat mit derselben `web.xml`. Laufen sie nach der Umstellung grün,
stimmen Filter-Reihenfolge, Fehlerseiten und Streaming auch auf der neuen Version. Tomcat 10.1 braucht
mindestens Java 11, Tomcat 11 mindestens Java 17; das Projekt setzt Java 17 ohnehin voraus.
