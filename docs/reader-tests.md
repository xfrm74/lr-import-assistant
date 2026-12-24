# Pokusy: proč čtečka na telefonu padá

Cíl: rozlišit, jestli výpadek způsobují **úsporné stavy** linky, **napájení portu**, **signál USB 3**, nebo **rušení od vysílače**.

## Před začátkem (jednou)
1. Reader diagnostics → ozubené kolo: **Notification access** a **App settings (battery)** mají zelenou fajfku.
2. Po každém připojení čtečky potvrď USB přístup (**Allow reader access**). Kontrola **USB devices** má ukazovat `link usb3` (u T4 `usb2`).

## Jak na každý pokus
1. Ozubené kolo → **Reader tests…** → vyber pokus.
2. Čtečku odpoj a znovu připoj, ať se čas počítá od začátku.
3. Telefon nech ležet. Při pokusech na baterii začni nad 80 %.
   Po každém návratu čtečky telefon jednou odemkni; na zamčeném telefonu Android kartu nepřipojí a čas se nepočítá.
4. Po chybě (zvuk **Card stopped reading**) **do 3 minut** bug report → sdílet do LRIA. Teprve potom čtečku přepoj a pokračuj ve stejném pokusu.
5. Hotovo po **2 hodinách** měření nebo po **3 chybách**; ukazuje to řádek **Reader test**. Pak Copy a výpis poslat.

Měň vždy jen to, co pokus říká: stejná karta, port, obal i místo. Mezi pokusy nemaž statistiku.

## Pokusy (v tomto pořadí)
| | Pokus | Co se mění proti T1 |
|---|---|---|
| **T1** | Klid na baterii | nic, je to srovnávací základ |
| **T2** | Test import (Read only, ne s pauzami) na baterii | linka je pořád v provozu |
| **T3** | Klid na baterii, režim letadlo (i Wi-Fi a Bluetooth vypnout) | bez vysílačů |
| **T4** | Klid na baterii, USB 2.0 čtečka 14cd:1212 | bez linky USB 3 |
| **T5** | Klid, čtečka v USB-C hubu s nabíječkou | čtečku napájí hub |

T5 je potřeba jen s hubem, ostatní nic navíc nevyžadují.

## Co výsledek znamená
Předpoklad: T1 padá jako dosud (zhruba jednou za půl hodiny). Když T1 vydrží 2 hodiny, něco se změnilo a ostatní pokusy zatím nemají s čím porovnat.

| Výsledek | Ukazuje na |
|---|---|
| T2 vydrží | úsporné stavy linky nebo USB řadiče v klidu |
| T2 padá | napájení portu nebo signál USB 3 |
| T3 vydrží | rušení od vysílačů (nebo menší odběr telefonu) |
| T4 vydrží | linka USB 3, nebo čtečka Lexar (mění se obojí; rozliší to Lexar přes USB 2.0 adaptér) |
| T4 padá | napájení portu nebo chyba mimo USB 3 |
| T5 vydrží | hub jako řešení funguje; samo o sobě nerozliší napájení od úsporných stavů, protože telefon se přitom nabíjí |

Dvě hodiny bez chyby by při dosavadní četnosti vyšly náhodou asi ve 2 % případů, takže jeden pokus je silný náznak, ne důkaz. Překvapivý výsledek zopakuj.

## Další pokus po 24. 12. 2026: strana konektoru
Noční běh na baterii (3 h 17 min, 535 GB, ze 42 % na 0 %) prošel bez chyby, večer předtím čtečka padala do minut po zapojení.
Možné vysvětlení (neověřené): rozhoduje **jednotlivé zapojení**, třeba kontakt v konektoru. USB 3 používá podle otočení USB-C konektoru
jiné vodiče, takže vadný kontakt nebo přepínač by mohl zlobit jen v jedné poloze.

Dosud byla čtečka podle uživatele nejspíš vždy zapojená stejně, logem a LED nahoru (A). Výpadky i čisté běhy jsou tedy z téže
strany. Pokusy s opačnou polohou (B, logem dolů) jsou v tabulce níže.

1. A = logo a LED nahoru, B = logo a LED dolů. Telefon nad 50 %, na baterii, celou dobu ve stejném teple.
2. Střídej A, B, A, B… celkem 10 zapojení. Po každém potvrď přístup a spusť Test import → Read only na 15 minut (**30 min** a po 15 minutách Stop;
   5 minut nestačí, v prvním pokusu přišla chyba až po 10 min 31 s).
3. Zapiš stranu, čas zapojení a výsledek (chyba / vadné čtení / čisto). Po chybě čtečku jen přepoj na další stranu.

| Výsledek | Ukazuje na |
|---|---|
| chyby jen na jedné straně | kontakt nebo signálové vodiče té strany (port nebo čtečka) |
| chyby na obou stranách, jen po některých zapojeních | navázání linky při připojení |
| 10× čisto | nic: závada se zrovna neprojevila, zopakovat jindy |

| # | Strana | Zapojeno | Výsledek |
|---|---|---|---|
| 1 | A (logem nahoru) | 24. 12. 09:17:51 | chyba po 10 min 31 s (test běžel 8 min, 414 souborů, 26 GB, 0 vadných čtení), USB 3, baterie 63 %, 28,5 °C |
| 2 | B (logem dolů) | 24. 12. | čisto po celých 30 min |
| 3 | A (logem nahoru) | 24. 12. 10:36:45 | bez výpadku po 30 min (1 343 souborů, 86 GB), ale **2 vadná čtení** (10:55:13 a 10:57:12), baterie 53 → 47 % |
| 4 | B (logem dolů) | 24. 12. | čisto, 0 bad reads |
| 5 | A (logem nahoru) | 24. 12. 11:52:19 | bez výpadku po 30 min (1 307 souborů, 83 GB), **2 vadná čtení** (11:58:28 posun 1024 B, 12:10:33 posun 2048 B), baterie 39 → 33 % |
| 6 | B (logem dolů) | 24. 12. 12:24:22 | **výpadek (`EIO`)** po asi 10 min 53 s (test běžel 10 min, 464 souborů, 29 GB, 0 vadných čtení), USB 3, baterie 33 → 30 %, 30,1 °C, appka v0.2.157 |

**Průběžný závěr po 6 zapojeních:** tvrdý výpadek přišel na obou stranách (A 1× ze 3, B 1× ze 3), takže otočení konektoru ho neodstraní.
Vadná čtení byla zatím jen u A (2 ze 3, u B 0 ze 3); u takhle malého počtu to může být náhoda (asi 1 ku 5).
