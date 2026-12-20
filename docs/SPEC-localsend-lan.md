# Specificație: Partajare Locală (LocalSend v2.1 — strict LAN)

## 1. Principii fundamentale și siguranță
- **Strict LAN-only:** Nicio conexiune nu părăsește rețeaua locală.
  - Orice conexiune outbound (`probePeer`, `prepareUpload`, `uploadFile`, `cancelSession`, `register`) validează adresa peer-ului prin `LocalNetwork.resolve(host)` / `LocalNetwork.isLocal(address)` (RFC 1918, link-local, loopback, IPv6 ULA `fc00::/7`) și fixează socket-ul TCP direct pe `InetAddress`-ul validat (fără re-rezolvare DNS / fără TOCTOU).
  - Orice conexiune inbound (socket TCP acceptat de serverul HTTPS sau pachet UDP multicast recepționat) verifică imediat `LocalNetwork.isLocal(remoteAddress)` și închide/ignoră instantaneu orice peer din afara rețelei locale.
- **Zero internet, zero servere externe, zero telemetrie:** Nu există niciun server de semnalizare, relay, STUN/TURN, cloud sau analytics.
- **Interoperabilitate LocalSend v2.1:** Compatibil direct cu aplicațiile oficiale LocalSend (Android, Windows, Linux, macOS, iOS) aflate pe aceeași rețea locală.

---

## 2. Protocolul LocalSend v2.1

### 2.1 Descoperire în rețea (UDP Multicast + HTTP Register)
- **Grup multicast:** `224.0.0.167`
- **Port implicit:** `53317`
- **TTL:** `1` (pachetele multicast nu părăsesc subrețeaua locală)
- **Lock Android:** Se achiziționează `WifiManager.MulticastLock` pe durata descoperirii și se eliberează garantat la `stop()`.
- **Fallback port UDP:** Dacă portul `53317` este deja ocupat local (de ex. aplicația LocalSend rulează simultan pe același dispozitiv), socket-ul UDP cade grațios pe un port efemer (`MulticastSocket()`), putând în continuare să anunțe prezența și să descopere peer-uri prin multicast + `/register`.
- **Payload JSON multicast:**
  ```json
  {
    "alias": "Telefon",
    "version": "2.1",
    "deviceModel": "Pixel 8",
    "deviceType": "mobile",
    "fingerprint": "<64-char-sha256-hex>",
    "port": 53317,
    "protocol": "https",
    "download": false,
    "announce": true
  }
  ```
  - La parsare se acceptă atât cheia `announce` (v2.1), cât și `announcement` (v2.0).
  - Pachetele cu `!LocalNetwork.isLocal(packet.address)` sau cu `fingerprint` identic cu al propriului dispozitiv sunt ignorate.
  - La recepția unui pachet cu `announce == true`, dispozitivul răspunde:
    1. Prin multicast cu `announce = false`.
    2. Best-effort asincron prin `POST /api/localsend/v2/register` către peer (dacă `port > 0`).
  - Peer-urile inactive de peste `30s` sunt expirate automat, iar lista actualizată este notificată prin `onPeersChanged`.

### 2.2 Endpoint-uri HTTPS (`https://<lan-ip>:<port>`)
Serverul ascultă pe `0.0.0.0:53317` (fallback pe port efemer `0` în caz de `BindException`), cu TLS efemer activat implicit și timeout de socket de `30s`.

| Metodă | Rută | Descriere |
|---|---|---|
| `GET` | `/api/localsend/v2/info` (și `/api/localsend/v1/info`) | Returnează metadatele `LocalSendDeviceInfo` ale dispozitivului local (`200 OK`). |
| `POST` | `/api/localsend/v2/register` | Înregistrează un peer care se anunță direct și returnează propriul `LocalSendDeviceInfo` (`200 OK`). |
| `POST` | `/api/localsend/v2/prepare-upload` (opțional `?pin=...`) | Solicită aprobarea recepției unui lot de fișiere. Returnează `200 OK` cu `{ "sessionId", "files": { "<fileId>": "<token>" } }`, `204 No Content` (0 fișiere valide), `401 Unauthorized` (PIN necesar/greșit), `403 Forbidden` (respins/timeout 60s), `409 Conflict` (altă sesiune activă), `400 Bad Request` (payload sau cale invalidă). |
| `POST` | `/api/localsend/v2/upload?sessionId=...&fileId=...&token=...` | Încarcă fluxul binar al fișierului în streaming (`Content-Length` sau `Transfer-Encoding: chunked`, buffer `128 KB`). Returnează `200 OK` la finalizare, `403` la token/IP invalid, `404` la sesiune/fișier inexistent, `400`/`500` la eroare sau nepotrivire SHA-256. |
| `POST` | `/api/localsend/v2/cancel?sessionId=...` | Anulează sesiunea activă și curăță fișierele temporare `.nc-part-*` (`200 OK`). |

---

## 3. TLS efemer și Pinning pe Fingerprint
- La pornire se generează în memorie o pereche RSA-2048 (`KeyPairGenerator.getInstance("RSA")`) și un certificat X.509 v3 auto-semnat (`SHA256withRSA`, valabil 10 ani) folosind BouncyCastle (`JcaX509v3CertificateBuilder`, `JcaContentSignerBuilder`, `JcaX509CertificateConverter`, fără `.setProvider("BC")`).
- **Fingerprint:** digest SHA-256 pe `certificate.encoded`, codificat hex lowercase (64 de caractere). `shortCode` reprezintă primele 8 caractere uppercase (util pentru verificare vizuală rapidă).
- **Client TLS:**
  - Când `expectedFingerprint != null`, `X509TrustManager` verifică amprenta certificatului leaf cu `MessageDigest.isEqual` (constant-time).
  - Când `expectedFingerprint == null` (ex. `probePeer` inițial), se verifică cel puțin validitatea temporală `leaf.checkValidity()`, iar din răspuns se obține identitatea peer-ului.
  - `HostnameVerifier` acceptă conexiunea pe IP LAN deoarece identitatea este garantată criptografic prin pinning pe fingerprint-ul SHA-256.
- `deviceType`: `"desktop"` pe Android TV (`TvUi.isTv(context)`), `"mobile"` pe telefon/tabletă; `deviceModel = Build.MODEL`.

---

## 4. Reguli de securitate și integritate
1. **Validare strictă a căilor relative (`LocalSendPaths.validateRelativePath`):**
   - Separator unic `/`. Se resping: șiruri goale, `/` la început/sfârșit, `\`, caracterul nul `\u0000`, caractere de control (`< 0x20`), segmente goale, `.`, `..`, segmente cu lungime > 255 octeți UTF-8.
2. **Protecție director privat aplicație:**
   - `resolveUniqueTarget` refuză scrierea dacă destinația sau orice director părinte se află în directorul privat al aplicației (`Path.isInAppPrivateDir()`).
3. **Scriere atomică cu fișiere temporare `.nc-part-*`:**
   - Fiecare fișier recepționat se scrie întâi într-un fișier temporar `.nc-part-<random>` în directorul destinație, calculând SHA-256 în timpul transferului.
   - Dacă expeditorul a furnizat `sha256`, digest-ul calculat trebuie să coincidă exact; altfel fișierul temporar este șters și transferul eșuează.
   - La succes, fișierul temporar este mutat către ținta unică (`stem (1).ext`, `stem (2).ext` la coliziune), cu fallback copy+delete pentru SAF (`DocumentPath`) dacă `move` nu este suportat nativ.
   - Orice anulare, eroare I/O sau deconectare garantează ștergerea imediată a fișierului `.nc-part-*`.
4. **O singură sesiune activă:**
   - Serverul acceptă o singură sesiune de recepție la un moment dat (`409 Conflict` pentru cereri concurente).
5. **Verificare IP expeditor + token constant-time:**
   - Fiecare `/upload` verifică potrivirea exactă `senderAddress == session.senderAddress` și compară token-ul de 256 biți (hex) în timp constant (`MessageDigest.isEqual`).
6. **Limită pe body-urile JSON de control:**
   - Cererile de control (`/register`, `/prepare-upload`) au limita strictă de `2 MB`; doar `/upload` suportă streaming nelimitat.
7. **Protecție la expandare surse:**
   - `LocalSendPaths.expandSources` suportă `LinuxPath`, `DocumentPath`, `AppsPath`, `SmbPath`, nu urmează symlink-uri în subdirectoare și limitează adâncimea recursivă la 32 niveluri.

---

## 5. Integrare în aplicație (NC / MaterialFiles-SMB)
- Pachet: `me.zhanghai.android.files.nc.share`
- Componente core:
  - `LocalSendModels.kt`: modele protocol & serializare JSON (`org.json.JSONObject`).
  - `LocalSendPaths.kt`: expandare surse multi-provider, validare căi relative, rezolvare ținte unice.
  - `LocalSendTls.kt`: identitate efemeră X.509/TLS și `SSLContext` server/client cu pinning.
  - `LocalSendDiscovery.kt`: descoperire UDP multicast + anunțare/expirare peer-uri.
  - `LocalSendHttpServer.kt`: server HTTP/1.1 peste TLS, sesiune unică, streaming fișiere.
  - `LocalSendClient.kt`: client strict LAN cu socket-uri fixate pe `InetAddress` validat.
- Stratul UI/Service (gestionat separat) se conectează prin interfețele publice `LocalSendDiscovery`, `LocalSendHttpServer` (`LocalSendReceiveListener`, `IncomingDecision`) și `LocalSendClient`.

---

## 6. Teste de acceptanță
1. **Blocare non-LAN:**
   - `LocalSendClient.probePeer("1.1.1.1", 53317, ...)` și domenii publice aruncă `NotLocalNetworkException`.
   - Conexiunile inbound sau pachetele UDP de la adrese non-LAN sunt respinse/ignorate fără procesare.
2. **Descoperire bidirecțională:**
   - Două dispozitive în același LAN (sau aplicația oficială LocalSend) se descoperă automat prin multicast `224.0.0.167:53317` și dispar după > 30s de inactivitate.
3. **Transfer fișiere și directoare:**
   - Trimiterea unui fișier unic, a mai multor fișiere și a unui director cu subdirectoare păstrează structura relativă și integritatea (SHA-256).
   - Coliziunile de nume produc `nume (1).ext`, `nume (2).ext` fără suprascriere.
4. **Protecție Path Traversal & Private Dir:**
   - `../evil.txt`, `/etc/passwd`, `a\\b`, `a/\u0000b`, segmente > 255 octeți sunt respinse cu `400 Bad Request`.
   - Orice încercare de scriere în directorul privat al aplicației aruncă `IOException`.
5. **PIN, respingere, anulare și concurență:**
   - Respingerea ofertei returnează `403`; solicitarea PIN returnează `401`; o a doua ofertă concurentă returnează `409`.
   - Anularea în timpul unui transfer mare întrerupe fluxul și nu lasă fișiere `.nc-part-*` reziduale.
6. **Streaming fișiere mari (> 1 GB):**
   - Memorie constantă (buffer 128 KB, fără încărcare în RAM) atât la upload, cât și la download.
