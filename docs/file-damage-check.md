# Kontrola poškozených souborů („File looks damaged“): co jde zjistit

Návrh z 24. 12. 2026. Od 25. 12. 2026 je v appce pokusně **nekomprimovaný Sony ARW** (menu „Check files for damage…", `DamageCheck`); ostatní formáty zatím ne. Týká se souborů, ke kterým už není originál na porovnání (např. import
přímo v Lightroomu). U importu přes LRIA je spolehlivější druhé čtení a **Compare with card**.

## Princip

- Kontrolní součet obrazu soubory z foťáků běžně nemají. Výjimka je DNG s tagem `NewRawImageDigest`/`RawImageDigest`
  (zapisuje ho hlavně software Adobe).
- **Komprimovaná data** (lossless JPEG, Huffman) se dají projít přísně: kód musí být platný a proud musí skončit přesně
  na konci bloku. Posunutý nebo cizí blok tuhle synchronizaci většinou rozbije.
- **Nekomprimovaná data** nemají co porušit: každá hodnota je platná. Zkontrolovat jde jen hlavička, tabulky a délka.
- Běžné otevření nestačí: dekodéry chyby tiše přejdou.

## Pokus (umělý obrázek 2400 × 1600, 100 poškození od každého druhu)

| Poškození | Běžný dekodér JPEG | Přísná kontrola JPEG (`djpeg -strict`) | Přísná kontrola lossless JPEG |
|---|---|---|---|
| 64 KB posunutých o 1024 B | 1 % | 60 % | 97 % |
| 2 KB posunuté o 1024 B | 2 % | 71 % | 96 % |
| 1023 B cizích dat | 1 % | 71 % | 97 % |
| 4 KB nul | 0 % | 100 % | 100 % |
| 1 převrácený bit | 1 % | 7 % | 37 % |
| useknutý konec | 100 % | 100 % | 100 % |

Umělá data, ne soubory z foťáků; na skutečných RAW se musí čísla změřit znovu, hlavně falešné poplachy.

## Podle značky (zdroj: LibRaw 0.21, ExifTool, popisy formátů)

| Formát | Jak jsou data uložená | Co jde ověřit |
|---|---|---|
| Sony ARW uncompressed | 2 bajty na pixel (`sony` + 32767 → `unpacked_load_raw`) | jen struktura a délka |
| Sony ARW compressed (ztrátový) | pevné bloky, 1 bajt na pixel | jen struktura a délka |
| Sony ARW lossless compressed | dlaždice lossless JPEG (`sony_ljpeg_load_raw`) | dobře, přísný průchod dlaždic |
| Nikon NEF (komprimované) | Huffman; LibRaw hlídá i rozsah hodnot | dobře |
| Nikon NEF High Efficiency | LibRaw 0.21 nepodporuje | jen struktura |
| Canon CR2 | lossless JPEG | dobře |
| Canon CR3 | CRX, dlaždice a roviny s délkami | délky ano, obraz by chtěl celý dekodér CRX |
| Fujifilm RAF uncompressed / compressed | surové hodnoty / vlastní komprese po blocích | délka / chtělo by celý dekodér |
| Samsung a iPhone DNG | podle komprese: lossless JPEG, u novějších iPhonů i JPEG XL | lossless JPEG dobře, JPEG XL dekodérem |
| JPG | Huffman, 8×8 bloky | střední (viz pokus) |
| HEIC | HEVC | délky a dekódování; neměřeno |

## Návrh

1. Přísná kontrola JPG a lossless JPEG (ARW lossless, CR2, DNG) a NEF Huffman; ostatní jen struktura a délky.
2. Výsledky: „Looks damaged“, „No damage found“ a „Cannot check image data (uncompressed)“. Nikdy ne „OK“.
3. Spouštět ručně nad dávkou nebo výběrem z telefonu, nic nemazat ani neblokovat import.
4. Nejdřív ověřit na skutečných souborech z každého foťáku, že zdravé soubory projdou.

## Nekomprimovaný ARW: jak to dělá appka

Hledá hodnoty nad 14 bitů, aspoň 64 nul za sebou a aspoň 4 úseky po 512 B za sebou, které nesedí na řádek stejné barvy
(o dva výš nebo níž), ale sedí po posunu o stejný násobek 1 KB. Kratší série dávaly falešné poplachy na ostrých hranách.

Na 12 umělých obrázcích (skript `tools/damage-check.py`, ne fotky z foťáku): 0 falešných poplachů, posun 64 KB zachycen
ve 100 %, 2 KB v 99 %, cizí a nulová data ve 100 %, převrácený bit v 6–8 %. **Na skutečných souborech neověřeno**; od
toho je v appce „Test the check". Kritérium k ponechání: aspoň 80 % posunů 64 KB a méně než 1 falešný poplach ze 100.

**Na fotkách z A7C II (25. 12. 2026):** první verze měla záchyt 95,5 % (64 KB) a 29,5 % (2 KB), ale označila 5 z 51
zdravých souborů; vždy šlo o hranu futer a dveří. Proto se shoda po posunu počítá, jen když o 96 pixelů vedle sedí
zřetelně hůř (hrana nebo linka sedí i vedle). Na umělých obrázcích s tenkými šikmými linkami klesly falešné poplachy
ze 4 z 8 na 0, záchyt 64 KB je tam ale nižší (81 %, dřív 97 %). U posunu 2 KB záchyt v obtížných scénách (linky na
plynulém přechodu) klesl ze 78 % na 56 %, na hladkých sadách zůstal nízký. Na fotkách po úpravě (v0.2.173, stejná dávka)
0 z 51 označených; zkouška na 10 souborech: 64 KB 94 %, 2 KB 24 %, cizí a nulová data 100 %, 0,1 s na soubor. Na závěr
o falešných poplaších je to málo souborů (pro „méně než 1 ze 100“ jich je potřeba zhruba 300).

**Skutečný vzorek (25. 12. 2026):** v dávce `20261209-001449` (208 souborů) čtyři ARW (DSC01796, 01804, 01811, 01825)
začínají nulami (ověřeny první 4 KB) a hlavička TIFF leží až na bajtu 65536, tedy data jsou nejspíš posunutá o 64 KB
(konec souboru pak chybí; neověřeno). Dávka vznikla před kontrolou nulového začátku při importu (15. 12. 2026), ta by
takový soubor dnes odmítla a četla znovu. Zbylých 204 souborů bez nálezu. Příčina není známá.
