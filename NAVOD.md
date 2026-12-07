# Krypto Obchod – návod k instalaci

Android aplikace pro ruční obchodování na burze KuCoin (spot).

**Co umí:**
- seznam trhů s živými cenami (obnova každých 10 s), přidávání a odebírání párů
- graf ceny (15 min / 1 h / 4 h / 1 den)
- nákup a prodej: tržní i limitní příkaz, tlačítka 25 / 50 / 100 %
- potvrzovací okno před každým příkazem
- pojistka: maximální hodnota jednoho příkazu (výchozí 100 USD)
- otevřené příkazy se zrušením, historie posledních obchodů
- portfolio se zůstatky a odhadem hodnoty v USD
- API klíče jsou v telefonu zašifrované (Android Keystore), obrazovku nejde nahrávat ani fotit

- **Bot (záložka Bot)**: automaticky obchoduje kryptoměny ze seznamu gainers (viz níže)

## Jak funguje bot

Každých 30 sekund:
1. Sestaví **top 20 gainers** (počet změníš v pravidlech, max. 100): páry proti zvolené měně (USDT / USDC / EUR), které za 24 h nejvíc vzrostly a mají objem aspoň 1 mil. Vynechá stablecoiny a pákové tokeny (BTC3L apod.).
2. Hlídá své pozice. Prodá při **zisku +10 %** nebo při **ztrátě −5 %** od nákupní ceny.
3. Pokud drží méně než **3 coiny** a máš dost peněz, koupí za **10 USD** nejlepší gainer, který ještě nemá.
4. Po prodeji 6 hodin tentýž coin znovu nekupuje, aby se nezacyklil v ztrátách.
5. Po 3 stop lossech za hodinu na hodinu přestane nakupovat (pojistka).
6. Hned po nákupu zadá **stop loss přímo na burzu KuCoin**. Ten prodá i tehdy, když je telefon vypnutý. U každé pozice v záložce Bot vidíš, jestli stop na burze leží (✔) nebo ne (⚠).

Uzavřené obchody najdeš v záložce **Obchody** (souhrn, úspěšnost, tlačítko „Sdílet obchody (CSV)"). Deník jde sdílet tlačítkem „Sdílet".

Pravidla změníš v záložce Bot, když je bot zastavený.

**Důležité:**
- Bot běží jako služba s trvalým oznámením, takže pracuje i se zhasnutou obrazovkou. **Vypni pro aplikaci optimalizaci baterie** (tlačítko je v záložce Bot), jinak ho systém může uspat.
- Když je telefon vypnutý, bez internetu nebo bot zastavený, **stop loss na burze dál platí, ale take profit (+10 %) se neprovede.** Coiny z gainers umí spadnout o desítky procent během pár minut.
- Stop loss se kontroluje každých 30 s tržním příkazem, takže skutečná ztráta může být i větší než 5 %.
- Bot hlídá jen coiny, které sám koupil. Na tvé ostatní zůstatky nesahá.
- Po restartu telefonu se bot nespustí sám, musíš ho znovu zapnout.
- Pokud na KuCoin EU nejsou páry s USDT, přepni v pravidlech měnu na USDC nebo EUR.

---

## 1. Nainstaluj Android Studio (jednorázově, asi 20 minut)

1. Stáhni Android Studio z https://developer.android.com/studio a nainstaluj ho.
2. Při prvním spuštění klikej na **Next** a nech výchozí volby (**Standard**). Stáhne se Android SDK.

## 2. Otevři projekt

1. Rozbal soubor `KryptoObchod.zip` (např. do složky Dokumenty).
2. V Android Studiu zvol **File → Open** a vyber rozbalenou složku `KryptoObchod`.
3. Počkej, až dole doběhne **Gradle Sync** (poprvé to může trvat i 5–10 minut, stahují se knihovny).
   - Kdyby Android Studio nabídlo aktualizaci („Upgrade Assistant“ nebo „update Gradle plugin“), klidně ji odmítni. Projekt funguje i tak.

## 3. Dostaň aplikaci do telefonu

### Varianta A: přes kabel (nejjednodušší)
1. V telefonu: **Nastavení → O telefonu** a 7× ťukni na **Číslo sestavení**. Tím zapneš režim vývojáře.
2. **Nastavení → Systém → Pro vývojáře** a zapni **Ladění USB**.
3. Připoj telefon kabelem k počítači a na telefonu povol ladění.
4. V Android Studiu nahoře vyber svůj telefon a klikni na zelené tlačítko ▶ **Run**.

### Varianta B: soubor APK
1. V Android Studiu: **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
2. Po dokončení klikni v oznámení na **locate**. Soubor `app-debug.apk` pošli do telefonu (e-mailem, přes Google Disk nebo kabelem).
3. V telefonu ho otevři a povol instalaci z neznámých zdrojů.

## 4. Vytvoř API klíč na KuCoinu

1. Na webu KuCoin: **Profil → API Management → Create API**.
2. Typ: **API Trading**. Vymysli si **Passphrase** a zapiš si ji.
3. Oprávnění: **General + Spot Trading**.
4. **Withdrawal (výběry) NIKDY nezapínej.**
5. Zkopíruj **API Key**, **Secret** a **Passphrase**. Secret se ukáže jen jednou.

## 5. První spuštění

1. V aplikaci otevři **Nastavení**, zvol region (**EU**, pokud máš účet KuCoin EU, jinak **Global**) a vlož klíče.
2. Klikni na **Uložit a otestovat**. Mělo by se ukázat „Připojení funguje ✔“.
3. Peníze musí být na účtu **Trading** (ne Funding). Převedeš je v aplikaci KuCoin přes **Transfer**.
4. Nejdřív si to vyzkoušej s malou částkou, třeba 5–10 USD.

---

## Řešení problémů

| Hláška | Co s tím |
|---|---|
| Neplatný API klíč | Zkontroluj klíč a hlavně region EU / Global |
| Neplatný podpis | Špatně zkopírovaný Secret (pozor na mezery) |
| Neplatná passphrase | Zadej heslo, které sis zvolil při tvorbě klíče |
| Čas v telefonu nesouhlasí | Zapni automatický čas v nastavení telefonu |
| Nedostatek prostředků | Převeď peníze z Funding na Trading účet |
| Gradle Sync selže | **File → Invalidate Caches → Restart**, pak zkus znovu |

## Upozornění

Aplikace posílá příkazy se skutečnými penězi. Kód je jednoduchý a nebyl auditován. Používáš ho na vlastní riziko. Obchodování s kryptoměnami je velmi rizikové, takže investuj jen to, o co můžeš přijít.
