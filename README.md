# LR Import Assistant

Android aplikace („ukládátko", něco jako ImageTank nebo Hyperdrive), která **přenese fotky a videa z karty foťáku do telefonu, přejmenuje je a připraví je pro import do Lightroomu**. Běží na Samsungu S26 Ultra (Android 17) a karta se připojuje USB čtečkou.

> Aplikace je psaná pro jednoho uživatele a jeho tři až čtyři foťáky. Není to obecný nástroj.
>
> Dřívější názvy: „LR Renamer“ a krátce „ImageTank“. Balíček je `cz.soukr.lria`, repozitář `lr-import-assistant`, složka fotek `lria-inbox`. Starší verze appky s balíčkem `cz.soukr.lrrenamer` je jiná appka a po přechodu se má odinstalovat (nová začíná s prázdným logem).

---

## Obsah

1. [K čemu to je (a jak to zapadá do Lightroomu)](#1-k-čemu-to-je)
2. [Co aplikace dělá a co ne](#2-co-aplikace-dělá-a-co-ne)
3. [Jak vypadá jedno použití](#3-jak-vypadá-jedno-použití)
4. [Jak se soubory pojmenovávají](#4-jak-se-soubory-pojmenovávají)
5. [Jak se pozná, že soubor už byl uložen (duplicity)](#5-jak-se-pozná-že-soubor-už-byl-uložen)
6. [Technologie a proč právě ty](#6-technologie-a-proč-právě-ty)
7. [Komponenty: co dělá který soubor](#7-komponenty-co-dělá-který-soubor)
8. [Co se ukládá a kde](#8-co-se-ukládá-a-kde)
9. [Věci, které nás překvapily („magie" v pozadí)](#9-věci-které-nás-překvapily)
10. [Známá omezení](#10-známá-omezení)
11. [Sestavení, testy, instalace](#11-sestavení-testy-instalace)
12. [Slovníček](#12-slovníček)

---

## 1. K čemu to je

Při focení z víc foťáků mají soubory názvy jako `DSCF5086.RAF`, `DSC01234.ARW` nebo `_DSC0261.NEF`. Čísla se po 9999 snímcích opakují, foťáky se v nich nepoznají a po sloučení do jedné knihovny vzniká chaos.

Aplikace ukládá soubory pod jednotným názvem

```
20190827_153012_5086_x100f.raf
 datum  čas   snímek foťák
```

takže se v Lightroomu **řadí podle času pořízení, nekolidují a vždy je vidět, z jakého foťáku jsou**.

Fotky se ukládají do `Pictures/lria-inbox/YYYYMMDD-HHMMSS/`. Je to **vstupní schránka (inbox)**: každé klepnutí na „Save" vytvoří jednu novou složku („dávku") a z ní si fotky vezmete do Lightroomu (import s kopií nebo přesunem, případně se synchronizací do počítače). Aplikace **s Lightroomem sama nemluví** a nic v něm nemění. Jen připravuje soubory.

### Cesta fotek do archivu

```
SD karta → LRIA (Pictures/lria-inbox) → Lightroom v mobilu (ruční přidání)
        → Lightroom cloud → Lightroom Classic (stáhne originály) → archiv na disku → zálohy
```

- LRIA je první krok: bezpečně přečte kartu a soubory pojmenuje. Do archivu je dopraví Lightroom.
- Fotky z foťáku v telefonu jdou do Lightroomu rovnou, ne přes **Import from phone** (ten je přejmenuje).
- [Záloha na Raspberry Pi](#záloha-na-raspberry-pi-syncthing) přes Syncthing **není součástí této cesty**; je to volitelná druhá kopie, například na cestách.
- Kartu a `lria-inbox` mazat, až když jsou fotky v archivu i v záloze. Cloud se za zálohu nepovažuje.

## 2. Co aplikace dělá a co ne

### Dělá

- Pozná, že připojená karta je **z foťáku** (složky `DCIM/100_FUJI`, `100NIKON`, `100MSDCF`…, u Sony videa `PRIVATE/M4ROOT/CLIP`).
- U každého souboru přečte z metadat **čas pořízení** a **model foťáku** (RAW, JPG, videa).
- Podle modelu určí **slug** (`a7c`, `d750`, `x100f`, `d90`, `g9`…). Neznámý model se zeptá jednou a pamatuje si odpověď.
- **Zkopíruje** soubory z karty do telefonu pod novým názvem.
- **Přeskočí to, co už uložilo dřív** (i po výměně karty nebo po smazání souborů z inboxu).
- Umí uložit jen **vybrané dny** podle náhledů (tlačítko **Choose days…**, viz níže), případně **všechno znovu** (úplný backup).
- Ukazuje **průběh, rychlost a odhad zbývajícího času**, **zaplněnost telefonu** (od 80 % oranžově, od 90 % červeně) a po dokončení řekne, že **kartu můžete bezpečně vyjmout**.
- Vede **log importu** (která karta, odkud, kam, kontrolní součet, stav) a log chyb.

### Nedělá

- **Nikdy nezapisuje na kartu ani z ní nemaže.** Karta se jen čte. Žádné „přesunout" ani „vyčistit kartu". Přezdívku karty (tužka u názvu, jde přejmenovat každá karta) drží appka **jen v telefonu** podle UUID karty, nic se na kartu nezapisuje.
- **Nepřepisuje existující soubory.** Při kolizi názvu soubor nezkopíruje a nahlásí chybu.
- **Neupravuje obsah souborů** (nemění EXIF, nekonvertuje RAW, nemění pixely).
- **Nic z `lria-inbox` nemaže sama.** Smazat dávky jde jen ručně v menu **Delete from inbox…** (výběr dávek, potvrzení s počtem souborů a velikostí, nevratné). Mazání nemění kartu ani dedup log, takže smazané soubory se znovu kopírovat nebudou; každé smazání se zapíše do seznamu v **Logs** (stav DELETED, počet souborů a velikost). Smazané dávky se vyřadí i z výběru pro zálohu na Pi. Na Pi se nic nesmaže (příjmová složka ignoruje mazání).
- **Nepracuje s cloudem ani s internetem.** Appka nemá oprávnění k síti.
- **Nepodporuje víc uživatelů, jiné platformy ani Google Play** (instaluje se jako APK).
- **Neodpojí kartu za vás** (Android to běžným aplikacím neumožňuje). Řekne ale, kdy se nic nezapisuje a odpojit lze.

## 3. Jak vypadá jedno použití

```
 zapojíte čtečku s kartou
          │
          ▼
 appka rozpozná kartu ──(poprvé)──► vyžádá přístup ke kartě (systémový výběr složky, jednou)
          │
          ▼
 přečte seznam souborů a metadata (z paměti, co už zná; nové dočte)
          │
          ▼
 ukáže souhrn: modely → slugy, počty, velikost, rozsah dnů, zaplněnost telefonu
          │   (u nového modelu se zeptá na slug)
          ▼
 Save ──► kontrola duplicit ──► kontrola místa ──► kopírování (služba na popředí s notifikací)
          │
          ▼
 „Done. You can unplug the reader" + počty (copied / skipped / errors)
```

Spodní lišta má vždy **jedno hlavní tlačítko** podle stavu (Open settings, Grant access, Refresh, Save, Stop, Done). **Done** appku nezavírá, jen se vrátí na úvodní stránku (aktuální stav karty); appku ukončí až **Quit** v menu. Po nedokončeném importu nebo chybě je hlavní **Save the rest**, **Retry** nebo **Try again** a rovnou spustí ukládání (už uložené soubory se přeskočí).

Panel s kartou ukazuje počet a velikost **nových** souborů a kolik jich je na kartě celkem a už uložených. **Zelený je jen když je podle logu uložená celá karta a kopie pořád leží v `lria-inbox`**; když už v telefonu nejsou (smazané po importu do Lightroomu), je neutrální s textem „All copied before“ a znovu se nekopírují. Prázdná karta ani karta se soubory, které appka neumí uložit (HIF, CR3, MTS…), zelená není a takové soubory appka vypíše jantarově před importem i po něm; když jsou uložené jen zvolené dny, napíše, kolik souborů mimo ně uložených není. Shoda se tu počítá podle názvu a velikosti, otisk obsahu porovná až **Save** (u hotové karty **Check again**). Čtečka je na hlavní obrazovce jeden řádek (vpravo je zámek: zelený **Access allowed**, červený **Access blocked**; klepnutím na červený se povolí USB přístup k čtečce, import na něm nezávisí), celá dlaždice se ukáže až při problému. Přepínač **Back up to Raspberry Pi** zařadí novou dávku rovnou do zálohy; volba se pamatuje, výchozí je vypnuto. Konec importu ohlásí oznámení se zvukem (kanál „Import finished“).

Menu: Refresh, Import from phone…, Verify backup…, Delete from inbox…, Logs, Settings… (přepínač Show inbox in Gallery), Back up to Raspberry Pi…, Diagnostics & tools, Quit. Pod **Diagnostics & tools ›** jsou Reader diagnostics, Test import…, Save all/selected N files again…, Re-read card (zahodí uložená metadata karty a načte ji znovu; log zůstává) a Damage check accuracy test….

**Poznámka ke čtečce:** po výměně karty ve čtečce je potřeba čtečku **odpojit od telefonu a zapojit znovu**. Jinak si Android pamatuje starou kartu (viz [kapitolu 9](#9-věci-které-nás-překvapily)).

## 4. Jak se soubory pojmenovávají

| Druh | Formát | Příklad |
|---|---|---|
| Fotka (RAW i JPG) | `YYYYMMDD_HHMMSS_NNNN_slug.přípona` | `20210213_025408_6546_d90.nef` |
| Video | stejně jako fotka | `20260901_103058_0001_a7c.mp4` |

- **Čas** je čas pořízení z metadat souboru, v místním čase foťáku. U RAW+JPG dvojice mají **oba soubory stejný čas** (bere se z RAWu), aby se dvojice v Lightroomu nerozdělila.
- **NNNN** je **posledních 4 číslice** z původního názvu: `DSCF5086` → `5086`, `DSC01234` (Sony, 5 číslic) → `1234`, `C0001.MP4` → `0001`.
- **Slug** je malými písmeny a odvozuje se **z modelu každého souboru**, ne z celé karty (na jedné kartě mohou být dva foťáky). Výchozí: `ILCE-7CM2→a7c`, `X100F→x100f`, `NIKON D90→d90`, `NIKON D750→d750`, `Canon PowerShot G9→g9`.
- **Přípona** je vždy malými písmeny.
- **Fotka bez modelu v EXIF** se **přeskočí** a zapíše do logu chyb (nehádá se).

## 5. Jak se pozná, že soubor už byl uložen

Duplicitu určuje **log**, ne to, jestli soubor ještě leží v `lria-inbox`. Díky tomu můžete soubory po importu do Lightroomu z inboxu smazat a appka je znovu kopírovat nebude.

Soubor se přeskočí **jen při shodě všech tří věcí**:

1. stejný **nový název** (už obsahuje čas, číslo snímku a slug),
2. stejná **velikost**,
3. stejný **otisk** = kontrolní součet CRC32C z prvních a posledních 256 KB souboru.

Proč tři: falešná shoda by znamenala **ztracenou fotku**, což je mnohem horší než zbytečný duplikát. Plný kontrolní součet celého souboru se počítá při kopírování a ukládá do logu (jako důkaz integrity), ale pro dedup se nepoužívá, protože by znamenal přečíst celou kartu přes USB.

Když chcete znovu zkopírovat všechno (třeba jste smazal dávky): menu → **Diagnostics & tools** → **Save all N files again…** (při zvolených dnech **Save selected N files again…**, uloží jen je). Když na kartě není nic nového, je stejná akce i na hlavní obrazovce jako **Save again** vedle **Check again**. Log se nikdy nemaže.

## 6. Technologie a proč právě ty

| Volba | Proč |
|---|---|
| **Kotlin + Jetpack Compose + Material 3** | Nativní Android. Přístup k USB, souborům a službám na pozadí je nativně nejpřímější. Compose je dnešní standard pro UI. |
| **SAF (Storage Access Framework)** pro čtení karty | Android 17 nezpřístupňuje USB čtečku přes obyčejné cesty (`/storage/UUID`) ani s „přístupem ke všem souborům". Zkusili jsme to a nefungovalo. SAF je oficiální cesta: uživatel jednou vybere kořen karty a appka čte přes `ContentResolver`. |
| **Oprávnění „všechny soubory"** jen pro zápis do `Pictures/lria-inbox` | Zápis do vlastní složky v běžném úložišti. Appka je jen k osobnímu použití (sideload), takže omezení Google Play nevadí. |
| **Vlastní čtečky EXIF a videí** (ne `ExifInterface`) | Jdou testovat na počítači bez Androidu a umí přesně to, co potřebujeme (Fuji RAF, Sony ARW, Nikon NEF, Canon CR2, MOV/MP4/AVI). Ověřeno na skutečných vzorcích. |
| **Služba na popředí** (`ForegroundService`, typ `dataSync`) | Kopírování desítek GB trvá minuty. Systém by běžný proces v pozadí zabil. Služba má notifikaci a drží procesor vzhůru. |
| **SQLite** (bez knihoven) pro log | Jednoduchá tabulka, žádné závislosti, menší riziko rozbitého buildu než Room. |
| **CRC32C** místo SHA-256 | Je zabudovaný v Javě, hardwarově zrychlený a pro detekci náhodných chyb a dedup úplně stačí. Rychlost řeší hlavně to, **kolik se čte**, ne hash. |
| **Čistá logika bez Androidu** | Pojmenování, plánování, dedup, kopírování i parsery jsou psané bez závislosti na Androidu, takže je pokrývá ~100 unit testů, které běží na počítači. |
| **GitHub Actions** | Při každém pushi se spustí testy a sestaví APK. Lokálně se dá sestavit také (viz [kapitolu 11](#11-sestavení-testy-instalace)). |

Verze (stav 8. 12. 2026): Android Gradle Plugin 9.5.3 (Kotlin je v něm zabudovaný, plugin Compose 2.4.21), Gradle 9.9.3 (wrapper v repu s kontrolním součtem), Compose BOM 2026.12.00, compileSdk 37.2, minSdk 34, targetSdk 35. V kořenovém `build.gradle.kts` a v `app/build.gradle.kts` jsou vynucené opravené verze několika knihoven uvnitř build nástrojů (BouncyCastle, guava, jdom2…), aby Dependabot nehlásil jejich zranitelnosti. Do APK se nedostanou.

## 7. Komponenty: co dělá který soubor

Všechno je v `app/src/main/java/cz/soukr/lria/`.

### Karta a přístup k ní

| Soubor | Co dělá |
|---|---|
| `VolumeFinder.kt` | Najde připojené **výměnné svazky** (karta ve čtečce) přes `StorageManager`. |
| `DocumentTree.kt` | Čtení karty přes **SAF**: `DocumentNode` (strom složek), `DocumentSource` (otevření souboru) a `CardAccess` (pamatuje si, ke které kartě, podle UUID, uživatel udělil přístup). |
| `Storage.kt` | Základní **abstrakce**: `RandomReader` (čtení souboru s přeskakováním), `FileSource` (zdroj souboru), `FsNode` (uzel stromu složek). Díky tomu jedna logika funguje nad SAF i nad obyčejnými soubory (v testech). `ChannelReader` má malou cache, protože čtení po bajtech přes USB je pomalé. |
| `CardScanner.kt` | Pozná **kartu z foťáku** a vypíše soubory k importu (`SourceFile`). Hledá složky `100_FUJI`, `100NIKON`, `100MSDCF`… a Sony klipy. K Sony videu přiřadí doprovodné XML (`C0001M01.XML`). |

### Čtení metadat

| Soubor | Co dělá |
|---|---|
| `ExifReader.kt` | **Vlastní čtečka EXIF**: JPG, RAW založený na TIFF (NEF, ARW, CR2, DNG) a Fuji RAF (JPEG uvnitř RAFu). Vrací čas pořízení, model a značku, případně i **vloženou miniaturu** (`thumbnail`) pro náhledy. |
| `VideoReader.kt` | Čas a **značka/model z videa**: MOV/MP4 (blok `mvhd`, u Fuji text v `moov`), AVI (Canon, Nikon) a Sony sidecar XML (`CreationDate`, `modelName`). |
| `MetadataReader.kt` | Spojí fotky a videa do jednoho `Metadata`. **Opakuje čtení při chybě** (USB občas vypadne) a chybu nikdy nezamění za „čas ze souboru". Také čte víc souborů **paralelně** (6 vláken), protože každý soubor přes SAF má velkou režii. |
| `MetadataCache.kt` | **Paměť přečtených metadat** po kartách (podle UUID). Platí, dokud sedí cesta, velikost a čas změny souboru. Příště se čte jen nové a změněné, takže karta s 1500 snímky se načte okamžitě. |
| `VideoModels.kt` | Dohledá **model videa**, který v souboru není (Canon AVI, Sony MP4 bez sidecaru): z fotek téže značky na kartě, nebo zástupný model „Canon (video)", na který se zeptá. |

### Pojmenování a plánování

| Soubor | Co dělá |
|---|---|
| `NameBuilder.kt` | Skládá **názvy souborů** a obsahuje pravidla: `NameBuilder` (formát), `FrameNumber` (posledních 4 číslice), `Slug` (normalizace), `Media` (co je video). |
| `Slugs.kt` | `SlugStore`: **model → slug**, výchozí hodnoty plus to, co jste zadal. |
| `PrefsStore.kt` | Ukládá slugy do `SharedPreferences`. |
| `ImportPlanner.kt` | Pro každý soubor spočítá **nový název**. Řeší **dvojice RAW+JPG** (stejný čas), chybějící slug a model. Vrací buď název, nebo důvod, proč soubor nejde importovat. |
| `RangeFilter.kt` | Filtr souborů podle data pořízení: **ručně zvolené dny**; (starší výběr „posledních X dnů“ umí služba dál, UI ho nenabízí). |
| `DayGroups.kt` | Rozdělí soubory po **dnech a položkách** (RAW+JPG dvojice = jedna položka) pro výběr s náhledy. Den určuje stejné pravidlo jako import. |
| `DayPickerUi.kt` | Okno výběru dnů (**Choose days…**) s náhledy po dnech a `ThumbLoader` (miniatury z karty, mezipaměť, omezená paralelita). |
| `AutoLevels.kt` | Automatické vyvážení jasu náhledů (vyrovnání histogramu jasu), jen pro zobrazení. |
| `PowerTrail.kt` | Kruhový záznam napájení telefonu (každé 2 s, posledních 60 s); při první chybě čtení se vypíše do časové osy (`power trail …`). |
| `SafeFiles.kt` | Zápis diagnostických souborů bez výjimek (plné úložiště neshodí import): připojení řádku, nahrazení souboru najednou, čtení od konce. |
| `EventLog.kt` | Soubor časové osy: otáčení (4 soubory po 2 MB), záloha při „Clear“ a její vrácení, řádky čekající na zápis. |
| `ReaderEvents.kt` | Jednotné místo pro zápis do časové osy (`ReaderEvents.log`), čas od připojení čtečky, `power trail`. |
| `ReaderMonitor.kt` | Sledování: broadcasty, 2s vlákno (USB zařízení, svazky, vzorek napájení, výpadky sledování) a samostatné 16s vlákno probe čtení karty. |
| `ReaderRecovery.kt`, `RecoveryPlan.kt` | Softwarové přepojení čtečky po výpadku; `RecoveryPlan` rozhoduje, co a kdy zkusit (bez Androidu, testy), `jni/usbctl.c` reset portu a vrácení ovladače |
| `UsbAttachActivity.kt` | Neviditelná aktivita pro automatický přístup k čtečce |
| `ProbeLogic.kt` | Rozhodování zkušebního čtení (první chyba, návrat, vytažená čtečka) a rozpoznání výpadku sledování; bez Androidu, testované. |
| `ExposureJournal.kt` | Deník měřených úseků (`Segment`), jejich skládání (`ExposureRecorder`) a souhrn (`ExposureReport`); bez Androidu, testované. |
| `ExposureTracker.kt` | Napojení deníku na telefon a jeho ukládání (`exposure.log`, `exposure-open.txt`). |
| `ReaderTile.kt` | Dlaždice s technickým stavem čtečky na obrazovce s kartou. |
| `ReaderTests.kt` | Sada pokusů T1–T5 (podmínky, postup, výběr). |
| `UsbLink.kt` | Rychlost linky a deklarovaný odběr z USB deskriptoru. |
| `ExitReasons.kt` | Zápis, kdy a proč appka naposledy skončila. |
| `FailureRecord.kt` | Samostatný záznam okolností první chyby čtení (řádek chyby, `power trail`, USB ping, 90 s po chybě); „Clear“ ho nemaže a přikládá se ke kopii diagnostiky. |
| `BatchContents.kt`, `BatchPreviewUi.kt` | Obsah jedné zálohované dávky po dnech a náhled dávky v ověření zálohy (čas z názvu souboru). |

**Výběr dnů s náhledy (Choose days…).** Na obrazovce s načtenou kartou je blok **What to save** se dvěma tlačítky: **All days** a **Choose days…** (po výběru ukazuje počet dnů). Zvolené tlačítko je modře vyplněné se zaškrtnutím. **Choose days…** otevře celoobrazovkové okno podobné importu v Lightroomu: fotky po dnech (nejnovější nahoře), u každého dne zaškrtávátko s počtem souborů a velikostí, nahoře **All** a **None**. Nad prvním dnem každého měsíce je řádek **Whole month** se zaškrtávátkem pro celý měsíc (částečně zvolený měsíc je zaškrtnutý napůl; klepnutí ho zvolí celý, další klepnutí vypne). Klepnutí na náhled přepne celý jeho den, nezvolené dny jsou ztlumené. RAW+JPG dvojice je jedna položka (přípony jsou vidět na náhledu) a patří do dne podle času RAWu, stejně jako při importu. Výběr platí jen pro právě načtenou kartu (po výměně karty nebo změně souborů zaniká); tlačítko **All days** ho vrátí na všechny dny. Ruční výběr zůstane označený i tehdy, když v okně potvrdíš všechny dny. Dřívější čipy „posledních X dnů“ appka už nenabízí.

Náhledy se berou z **miniatury vložené přímo v souboru** (EXIF u JPG, RAW i RAF), takže se z karty čte jen hlavička a pár desítek KB na soubor, ne celé fotky. U videa se zkusí první snímek. Soubor bez miniatury má zástupný obrázek. Karta se jen čte, nic se na ni nezapisuje.

**Statistika expozice.** „2 hodiny bez chyby“ nic neříká, dokud není jasné, kolik hodin čtečka běžela na baterii a kolik na nabíječce. Appka proto vede deník úseků `exposure.log`: jeden řádek = doba, kdy se karta četla za stejných podmínek (zdroj napájení, VID:PID čtečky, klid/import), a čím skončila. Řádek **Exposure** v Reader diagnostics (i v Copy) se z deníku vždy dopočítá:
- pro **battery** a **charger** změřený čas, počet chyb, jedna chyba za jak dlouho s 95% intervalem (při nule chyb jen „méně často než jedna za …“) a nejdelší souvislý čas; když se podmínky lišily, i zvlášť pro každou kombinaci,
- chyby do 30 s po změně zdroje napájení se počítají zvlášť, ne k baterii ani k nabíječce,
- posledních 10 chyb s časem od připojení čtečky; `≥` znamená, že appka připojení neviděla nebo měla výpadek.

Vytažení čtečky není chyba (má vlastní počet). Mezera v měření nad 2 min se započte jen do 2 min. Rozběhnutý úsek se každou minutu ukládá, takže ho aktualizace appky neztratí. Interval předpokládá, že chyby přicházejí náhodně a stále stejně často.

**Výpadky sledování.** Sledování nedrží telefon vzhůru, protože by tím měnilo odběr, který se zkoumá. Když se 2s vlákno neozve přes minutu, zapíše se `monitor was paused …` s dobou, kdy telefon spal (nejvýš jednou za 10 min).

**Stav čtečky u karty.** Po připojení čtečky je na obrazovce s kartou (při načítání, před uložením, při importu i při problému s kartou) dlaždice s rychlostí USB linky, napájením a stavem baterie, proudem, teplotou, deklarovaným odběrem čtečky, dobou od připojení, výsledkem posledního zkušebního čtení a zvoleným pokusem. Obnovuje se po 2 s, klepnutí otevře Reader diagnostics. Žlutý trojúhelník s vykřičníkem znamená, že karta přestala odpovídat (linka nejspíš spadla), čtečka zmizela, nebo čtečka, která dřív běžela na USB 3, jede jen na USB 2. Samotný reset linky appka nevidí; pozná ho až podle neúspěšného zkušebního čtení (do asi 20 s).

**Pokusy se čtečkou.** Ozubené kolo → **Reader tests…** nabídne pět pokusů (T1–T5), které mají odlišit příčiny výpadků. Zvolený pokus se zapisuje do deníku a řádek **Reader test** ukazuje postup; počítá se jen čas, kdy podmínky pokusu opravdu platily. Návod a vyhodnocení: `docs/reader-tests.md`.

**Trvalé sledování.** Se zapnutým **Notification access** systém appku sám spustí i po restartu telefonu nebo po ukončení, a sledování čtečky tak běží bez otevření appky. Kdy a proč appka předtím skončila, říká řádek `app ended at …`.

**Rychlost linky a odběr.** Po potvrzení USB přístupu appka zapíše, jestli čtečka běží na USB 3, nebo USB 2, a její deklarovaný odběr. Android ho počítá v jednotkách USB 2, takže u USB 3 je skutečná hodnota čtyřnásobná (Lexar RW470: 896 mA, dřív appka ukazovala 224 mA).

**Krátká zmizení čtečky.** Když čtečka zmizí ze sběrnice a do asi 4 s se vrátí, zapíše se řádek `reader DROPPED off USB` s průběhem napájení a počítá se jako chyba (i do pokusů T1–T5). Rychlé přepojení rukou od toho appka nerozezná. Po takovém návratu Android na zamčeném telefonu kartu nepřipojí, dokud se telefon neodemkne; do té doby se neměří a v ose je na to upozornění.

**Clear a Undo Clear.** **Clear** se zeptá, co vyčistit (časovou osu, statistiku). Obojí jde do zálohy a ozubené kolo → **Undo Clear** ho vrátí, i po několika Clear za sebou. Záznam poslední chyby a poslední rozbor hlášení Clear nemaže.

**Záznam poslední chyby.** Při první chybě čtení se řádky časové osy z následujících 90 s ukládají do samostatného souboru (`last-failure.txt`, max. 64 kB). „Clear“ ho nemaže. Záznam začíná i při ztrátě karty během importu. Záznam se přikládá na konec textu při „Copy“ a „Share“ v Reader diagnostics („Last failure record“).

**Záznam napájení před chybou.** Každé 2 s se ukládá zdroj nabíjení, proud, napětí baterie, displej, doze a teplota (posledních 60 s, jen v paměti). Při první chybě čtení karty se do časové osy (Reader diagnostics) vypíše shrnutí a všechny vzorky (`power trail …`): je vidět, jestli těsně před resetem linky skočil proud, klesla baterie nebo se změnil zdroj. VBUS napětí na portu appka nezměří.

**Velké náhledy a automatický jas.** V záhlaví (v **Choose days…** i v náhledu dávky) jsou vpravo dva čtvercové přepínače se symbolem: lupa (**Large**) a slunce (**Auto brightness**). V **Choose days…** jsou **All** a **None** v řádku nad mřížkou. **Large** zobrazí náhledy po dvou vedle sebe (půl šířky obrazovky), v lepším rozlišení a celé, bez ořezu. **Auto brightness** vyrovná histogram jasu (`AutoLevels.kt`), takže je poznat, co je na záměrně podexponovaných snímcích. Úprava je jen pro zobrazení (miniatura se bere z vloženého JPEGu, originál ani soubor se nemění), barvy se zachovávají a zesílení je omezené, ať se šum nenafoukne.

Aby se okno otevíralo rychle i u karty s mnoha dny, ukáže se u každého dne **prvních 6 náhledů** a zbytek dne se rozbalí klepnutím na **…more** vedle data dne (a zase sbalí přes **Show less**). Zaškrtávátko dne přitom platí pro celý den, ne jen pro viditelné náhledy.

**Náhled zálohované složky.** Klepnutí na dávku ve **Verify backup** ukáže celou složku dávky v `lria-inbox` po dnech (bez omezení počtu náhledů, soubory jsou v telefonu, takže se čtou rychle). Jen prohlížení, karta se nečte a nic se nemění.

### Kopírování a log

| Soubor | Co dělá |
|---|---|
| `Fingerprint.kt` | **Otisk** souboru (CRC32C z hlavy a konce) a `BatchFolder` (název složky dávky `YYYYMMDD-HHMMSS`). |
| `Importer.kt` | Samotné **kopírování**: kontrola duplicit, kopie do `.part`, ověření velikosti, přejmenování, CRC celého souboru, zápis do logu. Nikdy nepřepisuje. Při chybě nebo zrušení smaže nedokončený soubor. |
| `ImportLog.kt` / `SqliteImportLog.kt` | **Log importu** v SQLite (karta, zdroj → cíl, dávka, velikost, CRC, otisk, stav, zpráva). Slouží i k deduplikaci. Rozhraní má i verzi v paměti pro testy. |
| `ImportService.kt` | **Služba na popředí**: spojuje plánování, kontrolu duplicit a místa a kopírování. Nahlašuje průběh, umí se **zastavit po dokončení souboru** a ohlídá systémový limit délky služby. |
| `ImportState.kt` | **Sdílený stav** mezi obrazovkou a službou (zadání, průběh, výsledek). |

### Umístění a místo

| Soubor | Co dělá |
|---|---|
| `InboxFolder.kt` | Ověří/vytvoří složku `lria-inbox`. |
| `InboxLocation.kt` | Kde `lria-inbox` leží (`Pictures/lria-inbox`), **jednorázový přesun** ze starého umístění, **volné místo** a **úrovně zaplněnosti** (80 %, 90 %). |

### Obrazovka

| Soubor | Co dělá |
|---|---|
| `MainActivity.kt` | **Jediná obrazovka** a řízení: z toho, co víme o kartě, přípravě a importu, odvodí aktuální stav a zobrazí ho. Obsahuje i hledání karty a spouštění importu. |
| `Session.kt` | **Stav obrazovky mimo Activity** (přežije přepnutí do jiné appky i zámek displeje). |
| `Ui.kt` | Opakovaně použité **komponenty**: velká stavová karta, progress, dlaždice výsledků, spodní lišta, **graf zaplněnosti**. |
| `Theme.kt` | **Pevná paleta** (petrolejová podle ikony, světlá i tmavá). Zelená = uloženo, jantarová = zkontrolovat, červená = selhalo; k ničemu jinému se nepoužívají. Barvy z tapety ne, mohly by vypadat jako stav importu. |

### Testy a build

`app/src/test/…`: jednotkové testy (`./gradlew test`). `SamplesTest` ověřuje čtení na **skutečných souborech z foťáků** ze složky `samples/` (není v gitu, na jiném počítači se přeskočí). `.github/workflows/build.yml` spouští testy a build při každém pushi.

## 8. Co se ukládá a kde

| Co | Kde | K čemu |
|---|---|---|
| Fotky a videa | `Pictures/lria-inbox/YYYYMMDD-HHMMSS/` | výsledek práce |
| Log importu | databáze `import-log.db` v datech appky | historie a duplicity |
| Paměť metadat | `meta-cache/*.tsv` v datech appky (po UUID karty) | rychlé načtení karty |
| Slugy a poslední volba rozsahu dnů | `SharedPreferences` | pamatování nastavení |
| Přístup ke kartám | systém (trvalá oprávnění SAF) | nemusí se znovu potvrzovat |

Odinstalace appky smaže log, paměť metadat i uložené přístupy ke kartám. **Soubory v `Pictures/lria-inbox` zůstávají.**

## 9. Věci, které nás překvapily

Tohle jsou věci, které nejsou z kódu vidět a které se při vývoji ukázaly:

- **Android 17 nepustí aplikaci na USB čtečku „po cestě".** Svazek se hlásí jako `/mnt/media_rw/UUID` (nepřístupný) a `/storage/UUID` neexistuje. Proto SAF.
- **Čtečka nehlásí výměnu karty.** Android pak dál drží starý svazek. Pomůže odpojit čtečku od telefonu a zapojit znovu. Appka na to upozorní.
- **Čas ve videu není všude stejný.** Fuji MOV zapisuje místní čas, Sony MP4 čas v UTC (aplikace ho převádí do místního času telefonu, nebo použije `CreationDate` ze sidecaru XML). Nikon AVI má o sekundu jiný čas než název souboru, který jsme měli dřív.
- **Čtení souborů přes SAF je pomalé na soubor, ne na bajt.** 1400 souborů trvalo ~90 s jednoho po druhém. Proto paralelní čtení a paměť metadat.
- **První verze appky při výpadku čtení potichu použila čas ze souboru.** Tím by vznikly špatné názvy. Dnes se čtení zopakuje a při selhání se soubor neimportuje.
- **Repozitář používá SHA-256 hashe v gitu.** GitHub s tím umí pracovat, ale standardní `actions/checkout` ne, takže workflow dělá checkout ručně.

## 10. Známá omezení

- **Kolize názvu v jedné dávce** (dva různé soubory se stejným časem, číslem a slugem): druhý se nezkopíruje a objeví se v chybách.
- **Změna slugu** u stejného modelu (třeba `a7c` → `a7c2`) znamená jiné názvy, takže se stejné fotky zkopírují znovu.
- **Čas Sony videa bez sidecaru** se převádí podle časové zóny telefonu. Při importu v jiné zóně než ve které se natáčelo se čas může lišit od fotek.
- **Foťák s chybně nastavenými hodinami** dá souborům špatný čas (appka věří foťáku). Výběr dnů se pak řídí tímto časem.
- **Soubory bez času v metadatech** dostanou čas ze souboru na kartě (a v souhrnu na to appka upozorní).
- Pokud proces zemře přesně po přejmenování souboru a před zápisem do logu, příští import soubor zkopíruje do nové dávky znovu (nic se neztratí).
- **Galerie Samsung** soubory v `Pictures/lria-inbox` nezobrazuje: appka do složky dává `.nomedia`. Tím ji nevidí ani jiné appky, které berou fotky ze seznamu médií telefonu (může se to týkat i importu v Lightroomu). Přepínač **Show inbox in Gallery** (menu → **Settings…**) ji zase zobrazí; soubory zůstávají na místě.
- Texty v appce jsou **jen anglicky** a napevno v kódu.

## 11. Sestavení, testy, instalace

Lokálně je potřeba JDK 17 a Android SDK (platforma 37.2). Gradle není potřeba instalovat, bere se z wrapperu. Například přes Homebrew:

```bash
brew install openjdk@17
brew install --cask android-commandlinetools
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
sdkmanager "platforms;android-37.2" "build-tools;36.0.0"
echo "sdk.dir=$ANDROID_HOME" > local.properties
```

Pak:

```bash
./gradlew test             # unit testy (běží na počítači)
./gradlew assembleDebug    # APK: app/build/outputs/lria/lria_<verze>.apk (verze 0.2.<počet commitů>, hlavní číslo je appMajor v app/build.gradle.kts)
```

Instalace do telefonu: APK se musí dostat do telefonu (kabel + `adb install -r`, nebo přenos souboru) a povolit „Instalovat neznámé aplikace". Na Samsungu může instalaci blokovat **Auto Blocker**. Při prvním spuštění appka vyžádá „Přístup ke všem souborům" (kvůli složce `Pictures/lria-inbox`) a pro každou kartu jednorázový přístup přes systémový výběr složky (vyberte **kořen karty**).

CI (`.github/workflows/build.yml`) po každém pushi spustí testy a sestaví APK jako stažitelný artefakt.

## 12. Slovníček

- **Lightroom (LR)**: Adobe Lightroom, katalog a editor fotek.
- **RAW**: nezpracovaný snímek ze senzoru (`.raf` Fuji, `.arw` Sony, `.nef` Nikon, `.cr2` Canon).
- **EXIF**: metadata uložená v souboru fotky (čas pořízení, model foťáku…).
- **Slug**: krátká značka foťáku v názvu souboru (`a7c`, `d750`).
- **Dávka (batch)**: jedna složka `YYYYMMDD-HHMMSS` v `lria-inbox`, vznikne jedním klepnutím na Save.
- **Inbox**: „vstupní schránka", složka, odkud si fotky bere Lightroom.
- **SAF**: Storage Access Framework, oficiální způsob, jak aplikace čtou soubory z míst, která jim Android sám nezpřístupní (karta ve čtečce).
- **UUID karty**: jednoznačné číslo souborového systému karty (třeba `5B2E-A632`); podle něj appka kartu pozná.
- **Dedup**: rozpoznání, že soubor už byl uložen, a jeho přeskočení.
- **CRC32C**: rychlý kontrolní součet pro odhalení změny nebo chyby v datech.
- **Služba na popředí**: Android komponenta, která smí běžet dlouho i při zavřené appce, pokud ukazuje notifikaci.
- **Compose**: moderní způsob psaní Android obrazovek v Kotlinu.


## Záloha na Raspberry Pi (Syncthing)

V menu **Back up to Raspberry Pi…** zaškrtnete dávky, které se mají zálohovat. Appka výběr zapíše do souboru `.stignore` v `Pictures/lria-inbox` a **přenos dělá Syncthing-Fork**, který tuto složku sdílí jako *Send Only*. Appka sama nemá internet. Na Raspberry Pi je příjmová složka `lria-inbox` na disku Pi (např. `/media/<uživatel>/<disk>/lria-inbox`) (*Receive Only*, mazání se neprojeví). ID i název složky v Syncthingu je `lria-inbox`; na telefonu i na Pi se ID musí shodovat. Stav přenosu se sleduje v Syncthing-Fork (tlačítko *Open Syncthing*).

## Odolnost proti výpadkům čtečky

USB čtečka na telefonu občas na chvíli vypadne (slabé napájení, uspání USB). Import s tím počítá:
1. **Soubor se při chybě čtení zkopíruje znovu** (po 2 s a po 5 s). Za chybu karty se bere `IOException` (EIO), ale i `IllegalArgumentException`/`SecurityException` z Androidu, když telefon odpojí svazek karty („No root for …"). Nedokončená kopie (`.part`) se smaže a nezapočítá do průběhu.
**Displej a zámek.** Zamčený telefon po přepojení čtečky kartu nepřipojí, proto při čtení karty (import i Test import) zůstávej v appce a telefon nezamykej. Displej sám nezhasne; po minutě bez dotyku ztmavne na černou obrazovku, na které svítí jen stav (**Copying 42%**; klepnutí ji zruší, tlačítko **Dim now** ji zapne hned). Když appka potřebuje uživatele, rozsvítí se sama. Když import skončí za tmy, zůstane na černé velká **zelená fajfka** (jen když se opravdu uložilo a nic není k řešení, jinak jantarový vykřičník s důvodem); po 10 minutách se telefon smí zamknout.

2. Když to nestačí, appka **zkusí čtečku sama softwarově přepojit** (`ReaderRecovery`): na chvíli ji vezme systému (odpojí ovladač úložiště) a vrátí, Android pak kartu připojí jako po novém zapojení. První pokus je jen odpojení ovladače, další tři i s resetem USB portu. Na kartu se nic nezapisuje. Potřebuje přístup k čtečce (zelený zámek) a **odemčený telefon** (zamčený Android kartu nepřipojí; při importu s appkou v popředí se displej nezhasíná). Čtečka se nepřepojuje, když je připojené i jiné úložiště.
   Obrazovka je mezitím jantarová „Card lost, reconnecting…“. Upozornění se ozve, až když je potřeba něco udělat: odemknout, povolit přístup, nebo přepojit ručně. Čeká se 5 minut, u zamčeného telefonu 30. Pak se soubor kopíruje znovu od začátku (nejvýš čtyři výpadky na soubor) a výsledek ukáže, kolikrát karta vypadla.
   Mimo import (i při Verify backup) dělá totéž zkušební čtení, nejvýš 5× za 15 minut. Vypíná se v Reader diagnostics (ozubené kolo → **Reconnect automatically**); **Reconnect reader now (test)** přepojí čtečku ručně, takže se to dá ověřit i bez výpadku. **Na telefonu zatím neověřeno.**
3. Když se karta nevrátí, import skončí hláškou o problému s kartou a **zbytek se dokončí dalším Save** (už zkopírované soubory se přeskočí).
4. **Výsledek importu** ukáže i vadná čtení zachycená kontrolními čteními a příčinu první chyby. Výsledek, který si žádá pozornost, po odpojení čtečky nezmizí sám.
5. Do logu se zapíše jen konečný výsledek souboru, ne každý neúspěšný pokus. Chybu `ENOSPC` (plný telefon) appka neopakuje.

**Automatický přístup k čtečce.** V dialogu systému po zapojení čtečky (nebo po klepnutí na zámek) stačí jednou zaškrtnout „vždy“. Android pak přístup uděluje při každém zapojení sám a jen potichu spustí `UsbAttachActivity`, která nic neukáže. Pro každý typ čtečky se potvrzuje zvlášť; po přeinstalování appky znovu.

## Kontrola poškozených souborů (pokusná)

**Verify backup** (obě tlačítka) po porovnání projde i obsah všech souborů dávky v telefonu; porovnání s logem vadu z doby kopírování nepozná. Hloubka se liší podle typu, soubory se jen čtou:
- **nekomprimovaný Sony ARW**: hledá posunutá a cizí data a nuly v senzorových datech,
- **JPG** (baseline): rozkóduje všechny bloky obrazu (ne každé poškození se tak projeví),
- **ostatní RAW** (NEF, RAF, CR2, DNG, komprimovaný ARW) a **video**: jen stavba souboru, délky a dlouhé bloky nul (**File structure only**).

Poškozené soubory jsou v sekci **Look damaged** s obrázkem (celý snímek s červeným rámečkem a zvětšené místo, kreslené ze senzorových dat, barvy jen přibližné) a s původním názvem z karty; místo „OK“ se pak ukáže jantarové **Check needed**. „No damage found“ neznamená, že je soubor v pořádku (v hladké ploše poškození vidět není). Soubor ARW bez správné hlavičky se hlásí jako poškozený s popisem svého začátku. **Damage check accuracy test…** (Diagnostics & tools) na vašich fotkách ukáže, kolik zdravých souborů kontrola hlásí a kolik umělých poškození (jen v paměti) zachytí.

## Import z telefonu (výběr v Galerii)

Menu **Import from phone…** otevře Samsung Galerii (jinak systémový výběr) s výběrem více fotek a videí. Totéž udělá **Sdílet → LR Import Assistant** přímo z Galerie. Vybrané soubory appka uloží stejnou cestou jako z karty: nová dávka `Pictures/lria-inbox/YYYYMMDD-HHMMSS/`, názvy `YYYYMMDD_HHMMSS_NNNN_slug.ext`, kontrola duplicit přes log, kopie se ověřuje CRC. Rozdíly:
- **Originály:** z adresy, kterou Galerie vrátí (`content://`), appka dohledá soubor v telefonu (sloupec `_data`, jde díky „All files access"). Když to nejde, čte přes adresu; takový soubor se uloží, ale nejde k němu přibalit doprovodný soubor.
- **Přibalení doprovodných souborů:** k vybranému souboru se nabídnou soubory se stejným jménem v jiném formátu ve stejné složce (u Expert RAW DNG k JPEG; Galerie DNG často neukáže). Přepínač *Include matching RAW/JPEG files* je ve výchozím stavu zapnutý.
- **Typy:** jpg, jpeg, heic, heif, dng, mp4, mov; jiné vybrané položky se přeskočí a appka to hlásí. V logu je „karta" `phone`.
- **Kopíruje se, nepřesouvá.** Originály zůstávají; smazat je může uživatel sám, až ověří zálohu.
- **Slug:** všem souborům se přiřadí model telefonu (`Build.MODEL`), takže fotky i videa mají stejný slug; při prvním použití se appka zeptá.
- **Záloha na Pi:** přepínač *Back up to Raspberry Pi* (výchozí zapnuto, volba se pamatuje) po zkopírování zapíše novou dávku do `.stignore`, tedy do výběru pro Syncthing; přenos pak dělá Syncthing stejně jako u dávek z karty.

## Kontrola zálohy (Verify backup)

Při běhu se místo seznamu dávek ukáže průběh ve dvou krocích (porovnání a hledání poškozených dat v ARW): ukazatel, číslo a název souboru, co se s ním právě dělá, rychlost a odhad zbývajícího času.

**Verdikt a další krok.** Zelené **OK** dá jen **Compare with card**, když sedí karta i kopie v telefonu a nic nezůstalo neověřené. Jantarová: poškozeně vypadající soubory, soubory bez kontrolního součtu nebo nezkontrolovatelné uvnitř, chybějící dávka v telefonu, nebo na kartě zůstaly soubory, které z ní nebyly zkopírované či mají nepodporovaný typ. Červená: neshoda nebo soubor, který nejde otevřít. **Check phone files** je jen informace (karta se neporovnala). Výsledek jde odshora: verdikt, **What to do now**, **This batch** (shoda a kontrola poškození), **Rest of the card**, nálezy a sbalené **Details**; když na kartě zbývají nezkopírované soubory, hlavní tlačítko je **Go to import**. **Copy report** zkopíruje celý výsledek a poslední výsledek je vidět u dávky v seznamu; ikona seznamu na konci řádku otevře celou uloženou výsledkovou kartu (soubory v `files/verify`, obrázky poškozených se kreslí znovu).

**Prohlížeč.** Klepnutím na zálohu v seznamu se otevře náhled (kolečko ji jen vybere). Klepnutím na fotku v náhledu nebo na obrázek poškozeného souboru se fotka otevře přes celý displej: **Fit / 50 % / 100 %**, posun prstem, dvojklepnutí přepíná Fit a 100 %. ARW se kreslí ze senzorových dat (barvy přibližné), JPG normálně.

Menu → **Verify backup…**. Vyberete jednu dávku z logu (ze všech karet i z telefonu; klepnutím se vybere a otevře se její náhled, kolečko ji jen vybere; u dávky smazané z telefonu se ukáže seznam souborů). Dávky smazané z telefonu jde ze seznamu uklidit tlačítkem **Clean up N deleted**; zmizí i z **Logs** a smažou se jejich uložené výsledky kontrol. Záznamy v databázi zůstávají jen skryté, takže se soubory dál poznají jako zkopírované.
**Check phone files** funguje i bez karty: zkontroluje, že soubory dávky v `lria-inbox` mají pořád velikost a CRC32C
z logu (neukáže ale, jestli na kartě něco nezůstalo nezkopírované). **Compare with card** chce vloženou kartu, ze které
dávka je: soubory se znovu přečtou z karty (jen čtení) a porovná se jejich CRC32C s hodnotou zapsanou při kopírování.
Když se neshodují, čte se soubor ještě dvakrát; pokud další čtení sedí, hlásí se to jako vadné čtení, ne jako rozdíl. Výpis: **nesoulad obsahu**, **soubory na kartě
ve stejném časovém rozsahu, které nemají záznam v záloze**, **soubory dávky, které už na kartě nejsou** (výsledek je pak „Incomplete“, ne „OK“)
a kontrola, že soubory pořád leží v `lria-inbox` na telefonu a odpovídají logu. Zkopírované soubory se po kopii navíc
kontrolují na nulový začátek (chyba čtení z karty), takový soubor se načte znovu a při opakování skončí chybou.
Když karta přestane odpovídat, kontrola po třech nečitelných souborech za sebou skončí a napíše, na kolik souborů nedošlo. Během kontroly displej nezhasne a okno jde zavřít jen tlačítkem **Stop**.

## Logs

Menu → **Logs**: jeden seznam zkopírovaných souborů, chyb a smazaných dávek. Nahoře filtr podle stavu (**All**,
**Errors**, **Imported**, **Deleted**, s počty), období (**Any time**, **Today**, **7 days**, **30 days**), zdroje
(karta podle přezdívky nebo telefon, když je jich víc) a hledání v názvu souboru, dávce nebo hlášce. **Copy** zkopíruje
vybrané záznamy (nejvýš 2000), v seznamu je nejnovějších 200. **Clear all** a
**Clear errors** záznamy jen skryjí (dedup zůstává) a nabízejí se jen bez zúžení obdobím, zdrojem nebo hledáním.

## Diagnostika čtečky (Reader diagnostics)

Menu → **Diagnostics & tools** → **Reader diagnostics**: kontrola nastavení, která mohou odpojovat USB čtečku (baterie a nabíjení, úspora energie,
teplota, optimalizace baterie pro appku, připojená USB zařízení a jejich proudový odběr, stav svazků karty) a časová osa
událostí (USB připojeno/odpojeno, stav karty, BAD_REMOVAL, změny baterie, teploty a úspory energie, ztráta karty při
kopírování) s baterií, teplotou a napájením u každého řádku. Napájení je ve tvaru `pwr=<zdroj> <proud> <napětí>`, např. `pwr=batt -850mA 4.21V` (telefon na baterii, z baterie teče 850 mA) nebo `pwr=AC +1250mA 4.30V` (nabíječka, do baterie teče 1250 mA); `batt` znamená, že čtečka jede z baterie telefonu. Kontrola **USB power** upozorní, když je čtečka připojená a telefon nenabíjí. Systémové údaje o USB portu (`dumpsys usb`) běžná appka nedostane, proto jen zdroj, proud a napětí baterie. Osa se ukládá do `reader-events.log` v datech appky; po 2 MB se otočí (`.1` až `.3`, dohromady asi 8 MB).

Bez adb pomáhají tři věci: (1) při první chybě čtení se do osy zapíše **stav svazku** (`mounted` / `mounted_ro` …); (2) řádek **`USB ping`**: čtečce se pošle jen čtecí požadavek GET_STATUS na řídicí endpoint (na kartu se nesahá) a zapíše se, jestli odpověděla. Odpovídá, ale svazek nejde číst → svazek odhodilo jádro; neodpovídá → spadla linka nebo napájení. Potřebuje potvrzení USB přístupu (ozubené kolo → **Allow reader access**); (3) **Notification access** (ozubené kolo; Nastavení → Oznámení → Přístup k oznámením, u sideloadu případně App info → ⋮ → Allow restricted settings): appka pak zapíše text systémových oznámení o USB/úložišti (např. „Do úložiště USB nelze zapisovat“) s přesným časem jako `system notice`. Ostatní oznámení se zahodí.

**Settings dump** (ozubené kolo → „Settings dump (USB, power)“ nebo „(all)“): vypíše z `Settings.Global`, `Secure` a `System` seřazené řádky `[tabulka] klíč=hodnota` s hlavičkou (model, Android, build, kernel) a ukáže je v okně s tlačítkem Copy. Slouží k porovnání dvou zařízení, např. telefonu a tabletu: na obou udělat výpis, vložit oba do chatu a porovnat. Čte se přímo z běžícího systému, hlášení chyby k tomu není potřeba. Klíče s osobním nebo tajným obsahem (názvy zařízení, účty, adresy, klíče…) se vynechávají a dlouhé hodnoty se zkracují. Kolik klíčů systém appce ukáže, závisí na verzi Androidu, na stav jádra to nedosáhne.

**Hlášení chyby**: v oznámení „Bug report captured“ (Vývojářské možnosti → Take bug report) dej Sdílet → LR Import Assistant. Appka hlášení projde ze sdíleného adresu (bez uložení do souboru), výpis zkopíruje do schránky a zobrazí v Reader diagnostics. Výpis je stručný: závěr (USB reset, disk offline, I/O chyby, události svazku s kernel časy), pár prvních a posledních řádků od každého druhu, poslední řádky `io_stats` a stav USB a baterie z `dumpsys`. Stejný řádek se počítá jednou, jeden souhrnný řádek jde i do časové osy (`bug report analysed`). Poslední rozbor zůstává v Reader diagnostics nahoře (řádek „Last bug report“: **Show** = stručný výpis, **Full** = všechny nalezené řádky, nejvýš 500 od každého druhu); nahradí ho až další hlášení, **Clear** ho nemaže. Dřívější výběr z Downloads je odstraněn (poslední verze s ním: tag `v0.2.117`).

**Test import** (menu → **Diagnostics & tools** → **Test import…**): čte kartu pořád dokola a kontroluje každý soubor; do inboxu, logu ani na kartu nic nezapisuje. Scénáře:
- **Read only** (výchozí): každý soubor se přečte z karty dvakrát a porovná v paměti. Do telefonu se nezapisuje, takže se neopotřebovává jeho úložiště.
- **Read only with breaks**: totéž, ale po každých 10 GB jsou 2 minuty pauza. Hledá výpadky v klidu a při rozjezdu; výsledek je počítá zvlášť (při čtení / v pauze / do minuty po pauze). V pauze dál běží jen zkušební čtení 4 KB po 16 s.
- **Full copy**: přesně jako import včetně zápisu do telefonu (zhruba 160 GB za hodinu), proto jen 15 nebo 30 minut.

Testy do verze 0.2.165 byly vždy Full copy; rychlosti a odběr s Read only nejsou přímo srovnatelné. Statistika „Exposure“ je vede zvlášť (`import`, `read test`, `test with breaks`).

**Upozornění na odpojení**: když čtečka nebo karta zmizí při běžícím importu nebo zkoušce Test import, appka vydá hlasité upozornění (kanál „Reader disconnected“, zvuk budíku, vibrace; zvuk jde změnit v nastavení kanálu). Mimo import se neupozorňuje, takže úmyslné vytažení čtečky neruší. Zvuk si zvolíš v Reader diagnostics (ozubené kolo → **Sound: Reader disconnected** / **Sound: Card stopped reading**): výběr ze systémových zvuků i vlastních souborů, tichý režim, nebo výchozí; po výběru se zvuk krátce přehraje. Změna zvuku vytvoří nový kanál oznámení a starý smaže.
Každých 16 s appka zkusmo přečte 4 KB z náhodného místa největšího souboru na kartě a do osy zapíše, kdy čtení přestalo fungovat a s jakou
chybou (čtečka může zůstat připojená, ale nereagovat; Android to jinak nehlásí). Když nepomůže automatické přepojení (viz Odolnost proti výpadkům), přijde upozornění se zvukem
**Card stopped reading**: nejdřív pořiď hlášení chyby (Vývojářské možnosti), do dvou minut, a teprve pak čtečku přepoj. Tlačítko **Share** pošle celý výpis dál.
Při hromadném výpadku čtení už při kontrole duplicit se čtečka opravuje stejně a po návratu karty import pokračuje.
Jestli karta opravdu čte, se při importu ověřuje z náhodných míst souborů, které se ještě nečetly celé (začátek
rozkopírovaného souboru by mohl přijít z mezipaměti i s mrtvou čtečkou).
**Verify backup** teď ukazuje statistiku (přečtené bajty, rychlost čtení, nejpomalejší soubor, rozpad podle foťáku a
přípony) a nečitelné soubory hlásí zvlášť místo pádu. Na stránce nalezené karty se zobrazí řádek s upozorněním, pokud je něco ve výstraze. Systémový USB log jde zachytit přes
bezdrátové ladění: `adb logcat -b all | grep -iE 'usb|vold|storage'`.

### Čtení karty a kontrola

Import čte kartu přes Android a každý soubor **dvakrát** (kopie a jedno kontrolní čtení); před čtením se soubor
vyhazuje z mezipaměti. Kde se čtení liší, čte se úsek dál, dokud se pět čtení neshodne (nejvýš 12, `MISMATCH` v časové
ose), a celý soubor pak projde ještě dalšími kontrolními čteními; jinak je soubor chyba.

Po zkopírování import projde obsah hotových souborů (viz Verify backup níže). Kontrolu jde přeskočit
(**Skip the check**); při nálezu je výsledek jantarový. Výsledková karta se uloží k dávce (**Import check**).

Rychlost kopírování i kontroly je na obrazovce s výsledkem a v časové ose (`import: … copy X MB/s, check Y MB/s`).
Když je kontrola mnohem rychlejší než kopírování, data přišla z paměti a nic neověřila; appka to k rychlosti připíše.

## Vydání a instalace (Obtainium)

Vydání se dělá tagem `v0.2.<číslo sestavení>` (číslo = počet commitů, viz `app/build.gradle.kts`). Workflow `release.yml`
sestaví podepsaný APK a nahraje ho do GitHub Releases. Podpisový klíč není v repu: je v GitHub secrets
(`LRIA_KEYSTORE_B64`, `LRIA_KEYSTORE_PASSWORD`) a zálohovaný mimo repo. Na telefonu stačí v appce **Obtainium** přidat
tento repozitář; nové verze nabídne k instalaci sám. Lokální podepsaný build: `./deploy.sh` (s `--install` i adb install).

## Licence

Copyright (C) 2026 Martin Frýzl. Program je svobodný software pod licencí **GNU GPL v3** (viz `LICENSE`):
můžete ho používat, upravovat a šířit, ale odvozené verze musí zůstat pod stejnou licencí se zdrojovými kódy.
Bez jakékoli záruky.
