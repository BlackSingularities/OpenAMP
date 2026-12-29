<!-- header:start -->
<h1 align="center">OpenAMP</h1>

<p align="center">
  <a href="https://redzikowski.com/portfolio/openamp"><img src="docs/readme/icon.png" alt="OpenAMP" width="128" height="128"></a>
</p>

<p align="center">
  <strong>Odtwarzacz dla tych, którzy mają własną muzykę: biblioteka, teksty LRC, korektor, wizualizacje i widżety.</strong><br>
  <em>A player for people with their own music: library, LRC lyrics, equaliser, visualisations and widgets.</em>
</p>

<p align="center">
  <a href="https://redzikowski.com/portfolio/openamp"><img alt="download" src="https://img.shields.io/github/v/release/BlackSingularities/OpenAMP?label=download&color=fe7d37&filter=v*"></a>
  <a href="https://buycoffee.to/adamredzikowski"><img alt="support buycoffee.to" src="https://img.shields.io/badge/support-buycoffee.to-ff5f5f"></a>
  <a href="https://paypal.me/AdamRedzikowski"><img alt="support PayPal" src="https://img.shields.io/badge/support-PayPal-0070ba"></a>
  <img alt="Android 10+" src="https://img.shields.io/badge/Android-10%2B-34A853">
</p>

<p align="center">
  <img src="docs/readme/screenshot-1.webp" alt="Biblioteka utworów z miniodtwarzaczem" width="260">
  <img src="docs/readme/screenshot-2.webp" alt="Ekran odtwarzania z taśmą utworu" width="260">
  <img src="docs/readme/screenshot-3.webp" alt="OpenAMP – Odtwarzacz (Android)" width="260">
</p>
<!-- header:end -->

Odtwarzacz muzyki na Androida (10+) o otwartym kodzie źródłowym. Kotlin, Jetpack Compose, Media3/ExoPlayer.

## Funkcje

- **Biblioteka** – utwory, albumy, wykonawcy, gatunki, foldery, playlisty; wyszukiwanie we wszystkich listach naraz, z wynikami jako nową bieżącą listą; sortowanie m.in. według liczby odtworzeń, daty dodania i ostatniego odtworzenia; widok listy, kompaktowej listy, siatki i dużej siatki.
- **Ekran odtwarzania** – duża okładka (gest w bok zmienia utwór), tło z rozmytej okładki, kolory interfejsu dopasowane do okładki, metadane (format, częstotliwość, bitrate, kanały).
- **Analiza AI** – kategorie (nastroje, style, epoki, okazje) i miksy złożone z utworów; z własnym kluczem API Anthropic układa je Claude (wysyłana jest tylko lista utworów z metadanymi), bez klucza – analiza lokalna. Propozycja ponownej analizy po zmianie biblioteki o co najmniej 5 utworów; usunięte pliki znikają ze wszystkich list.
- **Taśma utworu** – osiem stylów (fala, lustrzana fala, linia konturu, matryca kropek, segmenty LED, taśma przesuwana, spektrogram, kaseta); przewijanie przeciągnięciem w całym polu wokół przycisków.
- **Wizualizacje** – widmo liczone z FFT bezpośrednio w torze audio (bez uprawnienia do mikrofonu): słupki, oscyloskop, okrąg wokół okładki.
- **Teksty** – LRC ze stemplami czasu (podświetlanie, przewijanie, przeskok do linii, przesunięcie czasu) albo zwykły tekst przewijany razem z utworem. Źródła: tagi ID3 (USLT/SYLT), komentarze Vorbis we FLAC, M4A, plik `.lrc` obok utworu, plik wskazany ręcznie, [LRCLIB](https://lrclib.net).
- **Dźwięk** – korektor parametryczny (5–31 pasm) z edytowalną krzywą, presetami, cofaniem, automatycznym zapasem i importem/eksportem AutoEQ (Equalizer APO), wzmocnienie basów, przestrzenność, wzmocnienie głośności, szybkość i wysokość, pomijanie ciszy, płynne przejścia głośności, przenikanie utworów.
- **Wygoda** – kolejka z edycją, wyłącznik czasowy, statystyki odtworzeń, scrobbling do [ListenBrainz](https://listenbrainz.org), ulubione, playlisty, pamięć kolejki, powiadomienie i ekran blokady (MediaSession), wznawianie po podłączeniu słuchawek.
- **Playlisty i pliki** – inteligentne playlisty z własnymi regułami, import i eksport M3U, zmiana kolejności przeciąganiem, edycja znaczników MP3 i FLAC, kopia zapasowa do pliku.
- **Android Auto** – przeglądanie playlist, albumów i wykonawców oraz wyszukiwanie głosowe.
- **Widżety na pulpicie** – cztery rodzaje (Okładka 2×2, Pasek 4×1, Odtwarzacz 4×2+, Skróty), każdy z własną konfiguracją i podglądem na żywo: tło (rozmyta okładka, kolor okładki, ciemne, czarne, jasne, przezroczyste, własny kolor), krycie, zaokrąglenie rogów, kolor akcentu, kształt okładki, pasek postępu w trzech stylach, czasy, losowanie i powtarzanie, serduszko, pozycja w kolejce, rozmiar tekstu, działanie dotknięcia; skróty do miksów, losowania, ulubionych, wyłącznika czasowego, wyszukiwania i korektora. Układ dopasowuje się do rozmiaru widżetu.
- **Język** – polski i angielski (przełącznik w ustawieniach).
- **Aktualizacje** – aplikacja sama sprawdza GitHub Releases, powiadamia o nowej wersji, pobiera i instaluje APK.

## Instalacja

Pobierz najnowszy plik `OpenAMP-x.y.z.apk` z [Releases](https://github.com/BlackSingularities/OpenAMP/releases/latest) i zainstaluj go. Kolejne wersje zainstalujesz z poziomu aplikacji (Ustawienia → Aktualizacje).

## Budowanie

```
gradle :app:assembleDebug
```

Wymaga JDK 17 i Android SDK 36. Każdy wypchnięty tag `vX.Y.Z` buduje podpisany APK i publikuje wydanie (wersja z tagu).

## Licencja

MIT

---

**Projekt i wykonanie: [redzikowski.com](https://redzikowski.com)**

<a href="https://buycoffee.to/adamredzikowski" target="_blank"><img src="https://buycoffee.to/static/img/share/share-button-dark--pl.png" style="width: 351px; height: 92px" width="351" height="92" alt="Postaw kawę dla adamredzikowski na buycoffee.to"></a>
<a href="https://paypal.me/AdamRedzikowski" target="_blank"><img src="https://img.shields.io/badge/PayPal-Wesprzyj%20przez%20PayPal-0070ba?style=for-the-badge&logo=paypal&logoColor=white" height="46" alt="Wesprzyj przez PayPal"></a>

## Plakaty

<!-- posters:start -->
<p align="center">
  <img src="docs/posters/android.png" alt="OpenAMP – Android" width="460">
</p>

<p align="center"><a href="https://redzikowski.com/portfolio/openamp">redzikowski.com/portfolio/openamp</a></p>
<!-- posters:end -->
