# LR Import Assistant (LRIA)

Android appka (Kotlin, Compose, minSdk 34, balíček `cz.soukr.lria`) pro telefon Samsung S26 Ultra (SM-S948B, Android 17, One UI 9.0). Importuje fotky a videa z karty foťáku přes USB čtečku (nebo z galerie telefonu) do `Pictures/lria-inbox/<dávka>/`. UI je jen anglicky, komentáře v kódu a dokumentace česky. Podrobnosti pro uživatele: `README.md`.

## Pravidla, která se nemění bez dotazu
- **Na kartu se nikdy nezapisuje** (ani přezdívka karty; ta je jen v appce podle UUID).
- **Formát názvů** `YYYYMMDD_HHMMSS_NNNN_slug.ext` (slug podle modelu z EXIF) a **deduplikace** (nový název + velikost + otisk) se nemění. Falešná shoda = ztracená fotka, proto se přeskakuje jen při shodě všech tří. Log v SQLite nikdy nemazat; „Clear all" i „Clear errors" v Logs záznamy jen skrývají (`hidden`).
- Appka sama nemaže fotky; jen ručně menu „Delete from inbox…".
- **Zelená = uloženo, jantarová = zkontrolovat, červená = selhalo** (pevná paleta v `Theme.kt`, ne barvy z tapety). „Uloženo“/„OK“ se nesmí ukázat bez důkazu (0 souborů, ignorované typy, kopie už není v telefonu). Výjimka na přání: zámek přístupu k čtečce je červený/zelený.
- Karta se čte přes SAF/Android (ne přes USB přímo). Vlastní parsery metadat (`ExifReader`, `VideoReader`), ne `ExifInterface`.

## Import jednoho souboru (`Importer`, `CardVerify`, `ImportService`)
Kopie do `*.part` po 1 MB s CRC32C a fsync → kontrola velikosti → **druhé čtení z karty** (před ním se zahodí page cache přes NDK `posix_fadvise`, `PageCache`/`UncachedSource`) a porovnání po 1 MB; neshodu řeší opakované čtení, dokud se dvě neshodnou (max 6), hlášení `MISMATCH` do časové osy → kontrola nulové hlavy → CRC hotového `.part` na telefonu musí odpovídat CRC z karty → přejmenování bez přepsání → záznam do logu. Při chybě čtení karty se `.part` smaže a zkusí se znovu (2 s, 5 s, pak čekání na návrat karty). Rychlost kopie a kontroly měří `ImportSpeed`. Vysvětlení pro uživatele je v appce pod „?".

## Test import (testovací import)
Menu → „Diagnostics & tools" → „Test import…": čte kartu dokola stejnou cestou jako import, kopie maže, do inboxu ani logu nic nezapisuje, volitelný časový limit; od 2. kola porovnává CRC s 1. kolem. Hlášení v časové ose (Reader diagnostics → `import test: …`).

## Sestavení a vydání
- Lokálně: `JAVA_HOME=/opt/homebrew/opt/openjdk@17 ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ./gradlew test assembleDebug lintDebug -q`. Potřeba JDK 17, Android SDK (compileSdk 37.2: `platforms;android-37.2`, `build-tools;36.0.0`) a **NDK 29.0.14206865** (nativní knihovna `pagecache`). `local.properties` (cesta k SDK) je jen lokální.
- Repo je **SHA-256** git: `actions/checkout` nefunguje, workflow dělají ruční checkout. Push do `main` spustí jen build (`build.yml`).
- **Vydání = tag** `v0.2.<git rev-list --count HEAD>` po pushi do `main` → `release.yml` sestaví podepsané APK `lria_0.2.NN.apk` + `.sha256`. Telefon aktualizuje přes Obtainium z GitHub releases. Před každým vydáním: `test`, `assembleDebug`, `lintDebug` projdou.
- **Vydání bez pushe tagu** (odkud tag pushnout nejde, např. cloudová relace): push commitu na větev `release` (`git push origin <commit>:refs/heads/release`) nebo ruční spuštění `release.yml`; workflow sestaví APK a tag `v0.2.<počet commitů>` vytvoří sám na tom commitu.
- `gh` účty: osobní `xfrm74` (vlastní repo) a firemní. Před pushem/tagem zkontrolovat aktivní (`gh auth status`), na `xfrm74` přepnout jen když je potřeba a pak vrátit původní.
- `sed -i` na macOS chce `-i ''`; po skriptových úpravách zkontrolovat diff.
- Závislosti: AGP 9.5.3, Gradle 9.9.3 (wrapper), Kotlin zabudovaný v AGP; opravené verze knihoven uvnitř build nástrojů se vynucují constraints v `build.gradle.kts` a `app/build.gradle.kts`.
- Commity končí řádky `Co-Authored-By` a `Claude-Session` podle aktuální relace.

## Výpadky čtečky karet (shrnutí vyšetřování, 16.–21. 12. 2026)
- Původní problém: USB 3 linka spadla → `warm reset` → první čtení `Unit Attention ASC 0x28` → jádro `sd` označí zařízení `offline or changed` a Android drží svazek připojený, ale čtení selhává až do přepojení.
- Vlastní přímé čtení přes USB (SCSI + exFAT/FAT32, reset portu) fungovalo, ale chytilo vadná čtení (data posunutá po 1 KB, 7 případů v 105 GB), proto je v appce **druhé čtení**. Přímé čtení bylo z appky odstraněno (poslední verze s ním: tag `v0.2.97`, kód v gitu: `DirectCard`, `DirectImport`, `UsbReader`, `ScsiDisk`, `CardFs`, `UsbPortReset`, `DirectTestService`).
- Na Macu (`tools/card-read-test.py`, jen čtení) obě čtečky (Lexar RW470 21c4:0253, druhá 14cd:1212 USB 2.0) bez chyby (348 GB). Foťák Sony A7C II jako USB Mass Storage v telefonu bez výpadku (73 MB/s kopie, 55 MB/s kontrola s rychlým kabelem).
- **Aktuální stav:** Lexar přes Android cestu této appky na telefonu: 21. 12. 2026 dvouhodinový Testovací import, 374 GB, **0 failed / 0 differences / 0 bad reads**, 136 MB/s kopie, 107 MB/s kontrola; i na tabletu S10 bez chyby. Původní výpadek se tedy nepodařilo zopakovat; příčina nebyla nikdy určena. Vadná data chytí druhé čtení a časová osa (Reader diagnostics) ukáže okolnosti.
- Jak číst bug report: v `dumpstate.txt` je dmesg jen za posledních ~3 minuty; delší historii dávají řádky `io_stats: !@ 8,80 r …` (skok `iot` = okamžik selhání). Hlášení dělat hned po chybě.
- Otevřené: po odpojení čtečky ze sběrnice potvrzení USB přístupu nepomohlo (ve starém přímém čtení, kód už je pryč); porovnání nastavení tabletu a telefonu (Reader diagnostics → Copy → sekce „Device").
- **Pozorování 21. 12. 2026 (hypotéza, neověřeno): čtečka padá na baterii.** Probe (čte každých 5 min `DSC00003.ARW` z karty 27C5-99BE přes Lexar RW470) hlásil `EIO` 3× (08:29, 10:59, 11:06). Pokaždé po odpojení nabíjení (08:11:39) a po úspěšných čteních (18 a 41 min). Dvouhodinový Testovací import (02:13–04:13: 14 kol, 5 996 souborů, 0 failed/differences/bad reads) i noc do 08:11 běžely na nabíječce bez chyby. Po `EIO` zůstává svazek připojený, ale nečitelný, až do přepojení čtečky. Baterie 86–100 % a teplota 30–33 °C (thermal normal) to nevysvětlují. Vzorek jsou dvě selhání, může to být náhoda.
- **Kernel log 21. 12. 2026 14:58 (hlášení chyby 11 s po EIO):** `warm reset change` při připojení → o 21 s `do warm reset, full device` + `device not accepting address 2, error -71` + `reset SuperSpeed USB device` → o 12 s `ASC=0x28` (Unit Attention), `device offline or changed`, `I/O error, dev sdf`, `exFAT-fs: Filesystem has been set read-only`. Telefon je zdroj VBUS (`dumpsys usb`: `source_power=true`). USB ping (GET_STATUS) po chybě odpoví za 0 ms. Na baterii 6 z 6 pokusů selhalo do 33 s – 41 min po připojení, na nabíječce 0 chyb za 6 h; Lexar je na Macu a tabletu S10 v pořádku. Shrnutí pro Samsung: `docs/samsung-ticket.md`.
- **Noc 24. 12. 2026:** Test import na baterii 3 h 17 min, 535 GB, ze 42 % na 0 %, úsporný režim zapnutý, 17–20 °C: 0 chyb. Samotná baterie, nízké napětí ani úsporný režim tedy k výpadku nestačí; strana USB-C konektoru výpadek také neodstraní (6 zapojení: logem nahoru 1 ze 3, logem dolů 1 ze 3; `docs/reader-tests.md`).
- **Postup ověření napájení.** Každý řádek Reader diagnostics má na konci `pwr=<zdroj> <±mA> <V>` (`batt` = čtečka jede z baterie telefonu, `AC`/`USB`/`wireless` = nabíječka; kontrola „USB power“ varuje při čtečce bez nabíječky). Měnit vždy jen jednu věc, ostatní nechat (stejná karta, čtečka, kabel, port):
  1. Testovací import s limitem 120 min (nebo jen pasivní probe) **na baterii** a stejně dlouho **přes napájený USB-C hub**; v logu porovnat `EIO`/`FAILED` u řádků s `pwr=batt` a `pwr=AC`. Pasivní probe opakovat aspoň 3× a zapsat čas do prvního `EIO`.
  1a. Statistika expozice (řádek „Exposure“, deník `exposure.log`) počítá hodiny a chyby podle zdroje napájení, čtečky (VID:PID) a zátěže, s 95% intervalem; chyby do 30 s po změně napájení jsou zvlášť. Z ní se čte, jestli „období bez chyby“ vůbec něco znamená. Sledování záměrně nemá wake lock (měnil by odběr); výpadky hlásí `monitor was paused`.
  1b. Bez adb: u prvního `EIO` appka sama zapíše stav svazku, řádek `USB ping` (odpovídá čtečka na USB? GET_STATUS, jen čtení) a ve `system notice` systémové oznámení o USB (po zapnutí Přístupu k oznámením). Před testem v Reader diagnostics (ozubené kolo) dát „Allow reader access".
  1c. Sada pokusů T1–T5 (Reader diagnostics → ozubené kolo → „Reader tests…“, návod `docs/reader-tests.md`) nahrazuje ruční zapisování. Lexar deklaruje na USB 3 až 896 mA (`224 mA` z Androidu je hodnota v jednotkách USB 2).
  1d. T4 (22. 12. 2026, čtečka 14cd:1212, USB 2.0, na baterii): čtečka od 16:24 do 18:25 14× zmizela ze sběrnice; 13× se do 1–2 s vrátila, naposledy (18:25:24) až v 19:50. V 19:27 systém ohlásil, že zamčený telefon nové USB zařízení nepustí. V 18:05:43 a 18:19:30 jádro ukazuje `error -71` (18:19: 2 s marné resety, přitom připojená), takže to nebyla ruka. USB 3 samo tedy výpadky nevysvětluje; ve hře je napájení portu a kontakt/čtečka (na Macu ale stejná čtečka běžela bez chyby a foťák s vlastní baterií v telefonu taky). Appka to do v0.2.140 nepočítala jako chybu.
  2. Po prvním `EIO` hned (do 3 minut, než dmesg zmizí) hlášení chyby (Vývojářské možnosti). V `dumpstate.txt` hledat `warm reset`, `Unit Attention` a `io_stats: !@ 8,80 r …` (skok `iot` = okamžik selhání); čtečku přepojit až potom.
  3. Pak jedna změna: druhá čtečka (14cd:1212 USB 2.0), jiný kabel, jiný port.
  4. Kontrola karty mimo telefon: `tools/card-read-test.py` na Macu (jen čtení).
  Když selhání přijde jen u `pwr=batt`, jde o napájení USB portu telefonu (řešení: napájený hub). Když i na nabíječce, hypotéza padá a hledá se dál (kabel, čtečka, jádro).

## Zálohování na Raspberry Pi
Transport řeší Syncthing (telefon Send Only `Pictures/lria-inbox`, Pi Receive Only). Appka nemá internet a jen zapisuje výběr dávek do `.stignore` (menu „Back up to Raspberry Pi…"). Přístupové údaje k Pi do repa nepatří.
