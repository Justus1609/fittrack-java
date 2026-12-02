# Der Weg einer Anfrage durch die Filterkette

Jede Anfrage läuft in Tomcat erst durch die Filter und erreicht dann ein Servlet. Die Reihenfolge steht in
`src/main/webapp/WEB-INF/web.xml`, weil sie bei `@WebFilter` laut Servlet-Spezifikation nicht festgelegt ist.
Die Kette entspricht der Middleware-Kette des Node-Originals (`server/app.js`).

## Übersicht

| Nr. | Filter | Pfad | Aufgabe | Antwort bei Ablehnung |
|---|---|---|---|---|
| 1 | `LocalOnlyFilter` | `/*` | Nur Anfragen von diesem Rechner (abschaltbar mit `LOCAL_ONLY=false`) | 403 (Text) |
| 2 | `SecurityHeadersFilter` | `/*` | Content-Security-Policy, Permissions-Policy und weitere Sicherheits-Header | – |
| 3 | `StaticCacheFilter` | `/*` | `Cache-Control` für statische Dateien (Hash im Namen: ein Jahr, sonst `no-cache`) | – |
| 4 | `ApiBaseFilter` | `/api/*` | `no-store`, JSON-Body lesen (höchstens 2 MB), Fehler aller späteren Stufen als JSON | 400, 413, 500 |
| 5 | `SessionFilter` | `/api/*` | Cookie `fittrack_sid` lesen, Nutzer-ID an die Anfrage hängen | – |
| 6 | `CsrfFilter` | `/api/*` | Ändernde Anfragen: `Sec-Fetch-Site` und `Origin` prüfen, Inhalt muss JSON sein | 403, 415 |
| 7 | `AuthFilter` | `/api/*` | Anmeldung nötig, außer `/api/auth/*`, `GET /api/health`, `/api/calendar/*` | 401 |
| 8 | `RateLimitFilter` | `/api/*` | Limits für Login, KI-Coach, Lebensmittelsuche, Kalender-Abo | 429 mit `Retry-After` |
| 9 | `AdminFilter` | `/api/admin/*` | Nur Konten mit der Rolle `admin` (wird bei jeder Anfrage aus der Datenbank gelesen) | 403 |

Statische Dateien (`index.html`, `js/…`, `css/…`) durchlaufen nur die Filter 1 bis 3 und werden dann von
Tomcats `DefaultServlet` ausgeliefert, wenn möglich vorkomprimiert (`.br`, `.gz`).

## Ablauf einer API-Anfrage

Beispiel: `PATCH /api/training/sessions/42` (Einheit als erledigt markieren) von einem angemeldeten Nutzer.

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser
    participant L as LocalOnlyFilter
    participant H as SecurityHeaders- und StaticCacheFilter
    participant A as ApiBaseFilter
    participant S as SessionFilter
    participant C as CsrfFilter
    participant U as AuthFilter
    participant R as RateLimitFilter
    participant T as TrainingServlet
    participant D as Service und Repository (SQLite)

    B->>L: PATCH /api/training/sessions/42 (Cookie, JSON)
    L->>H: Absender ist 127.0.0.1
    H->>A: Sicherheits-Header gesetzt
    A->>S: Cache-Control no-store, JSON-Body gelesen
    S->>C: Cookie gehört zu Nutzer 7
    C->>U: Sec-Fetch-Site und Origin passen
    U->>R: Nutzer ist angemeldet
    R->>T: kein Limit für diesen Pfad
    T->>D: Eingaben geprüft, setSessionStatus(7, 42, "done")
    D-->>T: geänderte Einheit (in einer Transaktion)
    T-->>B: 200 mit JSON
```

## Wo eine Anfrage abgelehnt wird

Die Filter 5 bis 9 werfen bei einer Ablehnung einen `HttpError`. Der `ApiBaseFilter` umschließt sie alle,
fängt den Fehler und schreibt die Antwort als JSON (`{"error": "…"}`). Deshalb bekommt das Frontend auch bei
401, 403 oder 429 nie eine HTML-Seite von Tomcat.

```mermaid
flowchart TD
    A[Anfrage] --> L{LocalOnlyFilter:<br/>von diesem Rechner?}
    L -- nein --> E403a[403 Text]
    L -- ja --> H[SecurityHeadersFilter<br/>StaticCacheFilter]
    H --> P{Pfad beginnt mit /api/?}
    P -- nein --> DS[DefaultServlet:<br/>statische Datei oder 404.html]
    P -- ja --> B{ApiBaseFilter:<br/>JSON gültig und höchstens 2 MB?}
    B -- nein --> E400[400 oder 413]
    B -- ja --> S[SessionFilter:<br/>Cookie zu Nutzer-ID]
    S --> C{CsrfFilter:<br/>gleiche Herkunft, Inhalt JSON?}
    C -- nein --> E403b[403 oder 415]
    C -- ja --> U{AuthFilter:<br/>angemeldet oder offener Pfad?}
    U -- nein --> E401[401]
    U -- ja --> R{RateLimitFilter:<br/>Limit eingehalten?}
    R -- nein --> E429[429 mit Retry-After]
    R -- ja --> AD{Pfad /api/admin/?}
    AD -- nein --> SV[Servlet]
    AD -- ja --> AF{AdminFilter:<br/>Rolle admin?}
    AF -- nein --> E403c[403]
    AF -- ja --> SV
```

## Warum diese Reihenfolge

- **LocalOnly zuerst:** Fremde Rechner bekommen nichts zu sehen, auch keine statischen Dateien.
- **ApiBase vor allen anderen API-Filtern:** Nur so kann er deren Fehler als JSON beantworten.
- **Session vor Csrf und Auth:** Beide brauchen die Information, wer anfragt.
- **Csrf vor Auth:** Eine Anfrage von einer fremden Website wird abgelehnt, bevor geprüft wird, ob ein Konto
  dahintersteht. So verrät die Antwort nichts über den Anmeldestatus.
- **RateLimit nach Auth:** Die Limits für Coach und Suche zählen pro Nutzer und brauchen die Nutzer-ID.
  Login und Registrierung sind offene Pfade und zählen pro IP-Adresse.
- **Admin zuletzt:** Er gilt nur für `/api/admin/*` und setzt eine Anmeldung voraus.

Nach dem Servlet läuft die Kette rückwärts: Der `ApiBaseFilter` schließt den Zwischenspeicher der Anfrage
(`RequestCache`) und protokolliert unerwartete Fehler. Bricht der Browser die Verbindung ab, ist das kein
Fehler und wird nur auf Level `FINE` vermerkt.
