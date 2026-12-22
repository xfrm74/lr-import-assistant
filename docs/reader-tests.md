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
| **T2** | Testovací import na baterii | linka je pořád v provozu |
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
