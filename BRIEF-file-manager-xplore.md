# Brief: File manager Android în stil X-plore, pornind de la Material Files

## Scop
Fork al **Material Files** (github.com/zhanghai/MaterialFiles, GPL-3.0, Kotlin) pentru uz personal, pe telefon și pe Android TV.
Păstrăm tot ce există (SMB, SFTP, FTP, WebDAV, arhive, root opțional) și adăugăm:
1. Export de aplicații instalate ca APK / ZIP, **cu destinație logică și vizibilă**
2. Mod cu două panouri (stil X-plore / Total Commander)
3. Navigare completă cu telecomanda pe TV

Zero telemetrie, zero crash reporting trimis în rețea, zero reclame. Aplicația folosește rețeaua doar când utilizatorul deschide o locație de rețea.

## Reguli de lucru pentru Claude Code
- Înainte de orice modificare, citește structura reală a repo-ului. Numele de clase/pachete din acest brief sunt orientative (ex. `filelist`, `filejob`, `provider/smb`); verifică-le și folosește ce există de fapt.
- Refolosește mecanismele existente (provider-ele de fișiere `java.nio`, job-urile de copiere cu notificare de progres, dialogurile existente) în loc să scrii unele noi.
- Fiecare etapă se termină cu un APK care se compilează și se instalează, și cu testele de acceptare de mai jos trecute. Nu treci la etapa următoare până nu confirm eu.
- Modificări mici și izolate; cod nou în pachete noi unde e posibil, ca să se poată face merge din upstream mai târziu.

---

## Compatibilitate cu update-urile din proiectul original (obligatoriu, pe tot parcursul)
Vreau să pot prelua în continuare versiunile noi din Material Files. Toate etapele respectă regulile:

**Git**
- `origin` = fork-ul meu, `upstream` = `zhanghai/MaterialFiles`.
- Branch `upstream-main`: copie neatinsă a upstream-ului. Branch `xplore`: modificările noastre. Se lucrează doar pe `xplore`.
- Preluarea unei versiuni noi = `git fetch upstream` + `git merge <tag-ul versiunii>` în `xplore` (merge, nu rebase, ca istoricul să rămână simplu). Scrie procedura pas cu pas în `UPSTREAM.md`.

**Cod**
- **Nu redenumi pachetele Kotlin** (`me.zhanghai.android.files...`). Se schimbă doar `applicationId` și numele afișat. Redenumirea pachetelor ar face orice merge imposibil.
- Funcțiile noi stau în pachete proprii (ex. `...files.xplore.apps`, `...files.xplore.dualpane`) sau într-un modul Gradle separat.
- În fișierele upstream se fac doar „puncte de agățare” minime: înregistrarea provider-ului `apps://`, intrarea din meniul lateral, lansarea activității cu două panouri. Fiecare fișier upstream atins e trecut în `UPSTREAM.md`, cu motivul.
- **Două panouri = o activitate nouă care găzduiește două instanțe ale listei de fișiere existente** (fragmentul din `filelist`), nu o rescriere a listei. Dacă e nevoie de modificări în fragment, să fie mici și generice (ex. un callback „panou activ”).
- Texte noi în fișiere de resurse separate (ex. `strings_xplore.xml`, plus traducere RO), nu în `strings.xml`-ul upstream.
- Fără reformatări, fără redenumiri sau mutări de cod upstream, fără upgrade-uri de dependențe făcute „din treacăt”.

**La fiecare preluare de versiune nouă**
- merge → rezolvare conflicte → build → testele de acceptare din toate etapele → reluarea auditului de telemetrie (fă din audit un script, `tools/audit-telemetry.sh`, ca să poată fi rulat oricând).
- APK-ul se semnează mereu cu aceeași cheie, ca update-ul să se instaleze peste versiunea veche fără pierderea setărilor.

---

## Etapa 0 — Fork curat
- Configurează remote-urile și branch-urile conform secțiunii de compatibilitate de mai sus.
- Schimbă doar `applicationId` (ex. `ro.<nume>.files`) și numele aplicației, ca să se instaleze lângă alte aplicații fără conflict. Pachetele Kotlin rămân neschimbate.
- Audit telemetrie: caută în dependențe și în cod orice analytics, crash reporter cu upload, Firebase, Play Services, verificări de update. Raportează ce ai găsit; elimină ce trimite date în afară.
- Build release semnat cu cheia mea (instrucțiuni pentru generarea keystore-ului, fără să pui parole în repo).

**Acceptare:** se instalează pe telefon și pe TV; SMB merge ca în original; raportul de audit e scris în `AUDIT.md`.

---

## Etapa 1 — Aplicații instalate ca „folder” (problema principală)
**Problema de rezolvat:** în alte aplicații, la export APK ajungi într-un folder ales de aplicație, pe care nu-l vezi și nu-l poți schimba. Aici destinația trebuie să fie întotdeauna aleasă de utilizator, explicit.

**Soluția preferată (ca în X-plore):** un provider virtual de fișiere, ex. schema `apps://`, apare în meniul lateral ca **„Aplicații”**.
- Fiecare aplicație instalată apare ca un fișier read-only, cu iconița aplicației:
  - un singur APK → `Nume_aplicatie_versiune.apk`
  - split APK (base + split-uri) → `Nume_aplicatie_versiune.zip` care conține toate APK-urile (format instalabil cu SAI / instalatoare de split APK)
- Filtru: doar aplicații utilizator implicit; opțiune pentru aplicații de sistem.
- Detalii la apăsare lungă / meniu: nume pachet, versiune, dimensiune, data instalării, deschide, dezinstalează, info sistem.
- Pentru că sunt „fișiere”, **copierea folosește exact mecanismul normal de copiere**: selectezi, Copiază, navighezi unde vrei (local, card, USB, SMB), Lipește. Destinația e folderul în care te afli, deci e mereu vizibilă.

**Dacă provider-ul virtual se dovedește prea invaziv** în arhitectură, varianta de rezervă:
- ecran „Aplicații” separat, cu selecție multiplă și buton „Exportă”;
- dialogul de export arată **calea destinație complet, pe primul rând**, cu buton „Schimbă” care deschide navigatorul de foldere al aplicației (inclusiv SMB);
- se ține minte ultima destinație folosită.
Propune-mi varianta aleasă înainte de implementare, cu motivul.

**Acceptare:**
- exportez o aplicație cu un singur APK într-un folder ales de mine → fișierul apare acolo, se instalează;
- exportez o aplicație din Play cu split-uri → ZIP-ul apare unde am ales, se instalează cu SAI;
- export direct pe un share SMB funcționează;
- selecție multiplă: 5 aplicații exportate deodată, cu progres în notificare.

---

## Etapa 2 — Două panouri
- Pe ecran lat (TV, telefon pe orizontală, tabletă): două liste de fișiere una lângă alta, fiecare cu propria cale și istoric de navigare.
- Pe telefon pe verticală: comutare rapidă între panoul A și B (tab sau gest), nu două liste înghesuite.
- Panoul activ are un contur/accent clar.
- **Copiază / Mută din panoul activ merg implicit în folderul panoului opus**, cu un dialog de confirmare care arată sursa și destinația. Aceasta devine și calea cea mai rapidă pentru export de aplicații: „Aplicații” în stânga, folderul dorit în dreapta, Copiază.
- Starea celor două panouri (căile) se păstrează la repornire.

**Acceptare:** pe TV și pe telefon pe orizontală văd ambele panouri; copiez din SMB în local și invers între panouri; după repornire, panourile sunt unde le-am lăsat.

---

## Etapa 3 — Android TV cu telecomanda
- Totul se poate folosi doar cu săgeți, OK și Back: focus vizibil pe orice element, fără capcane de focus.
- Stânga/Dreapta la marginea unui panou → trece în celălalt panou.
- Tasta Menu (sau apăsare lungă pe OK) → meniul contextual al fișierului.
- Selecție multiplă fără touch (ex. o tastă dedicată sau o opțiune în meniul contextual).
- Fonturi și rânduri suficient de mari pentru citit de la distanță.
- Verifică permisiunea de stocare pe Android TV 11+ (upstream a avut deja fix-uri aici; nu le strica).

**Acceptare:** pe TV, fără mouse: navighez pe SMB, copiez un fișier în celălalt panou, export o aplicație pe un stick USB.

---

## În afara scopului (deocamdată)
- Arborele ierarhic exact ca în X-plore (pot cere după etapa 3).
- Cloud (Google Drive etc.), server FTP/SMB integrat, player media propriu.
