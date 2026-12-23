# Sillon

Serveur de musique auto-hébergé, simple et rapide, avec son appli Android (à venir).

- **Lit ta bibliothèque telle quelle** : FLAC, ALAC, MP3, AAC, Opus, WAV, AIFF, WavPack, APE, DSD…
  Tes fichiers ne sont jamais modifiés (dossier monté en lecture seule).
- **Ajout instantané** : un morceau qui arrive dans le dossier (par exemple téléchargé par à la carte)
  est dans la bibliothèque en ~2 secondes, sans scan à attendre.
- **Logo de qualité** pour chaque titre et album : `hires` (plus de 16 bit ou plus de 48 kHz),
  `cd` (16 bit / 44,1 kHz, 1411 kbps), `atmos` (Dolby Atmos) ou `lossy` (MP3, AAC…).
- **Pas de doublons Dolby Atmos** : les fichiers Atmos sont ignorés (les mêmes albums existent en FLAC).
  `SILLON_INCLUDE_ATMOS=true` dans le `.env` pour les garder.
- **Respecte les fichiers `.ignore`** comme Jellyfin : un dossier qui en contient un (Mes Découvertes,
  dossiers `cover` des pochettes animées) est ignoré.
- **Compatible Subsonic / OpenSubsonic** : Music Assistant (donc Home Assistant), Symfonium, etc.
- **Recherche et téléchargement Apple Music** via à la carte, sans exposer à la carte sur Internet.
  Ta version personnalisée d'à la carte est dans [`alacarte/`](alacarte/MES_MODIFS.md) (rangement Mes FLAC /
  Mes MP3 / Mes Dolby Atmos / Mes Playlists, Mes Découvertes, pochettes animées, clips).
- **Écoute directe depuis la recherche Apple Music** : appuyer sur un titre le lance en quelques secondes,
  pendant qu'il se télécharge dans un cache à part (hors de ton dossier de musiques, 10 Go max, les plus
  anciens effacés). La flèche le télécharge pour de bon dans ta bibliothèque.
- **Pochettes animées** comme Apple Music : celles qu'à la carte enregistre sont fournies à l'appli.
- **Playlists intelligentes** calculées en quelques millisecondes.
- **Playlist Favoris** : les titres marqués du cœur, avec les autres playlists (appli, Android Auto,
  Music Assistant). Les favoris Jellyfin s'importent depuis l'appli (Bibliothèque › Importer mes favoris Jellyfin).
- **Reprise de lecture** sur n'importe quel appareil (file d'attente et position gardées par le serveur).
- Léger : ~30 Mo de RAM pour 22 000 titres.

## Installation (ZimaOS ou tout Linux avec Docker)

**Un seul conteneur** : Sillon, à la carte et sa connexion Apple, dans une image toute prête
(`ghcr.io/florenteyrin-svg/sillon`). Rien n'est construit sur le serveur.

1. Récupère le projet dans le dossier où tu ranges tes compose :
   ```bash
   git clone https://github.com/florenteyrin-svg/sillon.git
   ```
2. Copie le fichier de réglages et remplis-le :
   ```bash
   cd sillon && cp .env.example .env && nano .env
   ```
   - `MUSIC_PATH` : ton dossier de musiques.
   - `ALACARTE_DATA_PATH` : le dossier de données de ton à la carte actuel (garde la connexion Apple
     et les réglages).
   - `SILLON_ADMIN_PASSWORD` : le mot de passe de ton compte Sillon.
   - `ALACARTE_USER` / `ALACARTE_PASSWORD` : ton compte à la carte.
3. Lance :
   ```bash
   docker compose up -d
   ```

Mettre à jour :

```bash
docker compose pull && docker compose up -d --remove-orphans
```

La connexion Apple, les téléchargements et les réglages d'à la carte se gèrent depuis l'appli
(Bibliothèque › À la carte) : sa page web n'est plus nécessaire.

### Nginx Proxy Manager : un seul domaine

Un seul « Proxy Host » : ton domaine → `IP-DU-SERVEUR`, port `4747`, avec SSL.
À la carte n'a pas besoin de domaine : l'appli passe par Sillon pour chercher et télécharger.

### Music Assistant

Ajoute le fournisseur de musique **Open Subsonic** :

| Champ | Valeur |
|---|---|
| Adresse | `http://IP-DU-SERVEUR` (ou ton domaine en `https://`) |
| Port | `4747` (ou `443` derrière Nginx) |
| Utilisateur / mot de passe | ceux de `SILLON_ADMIN_USER` / `SILLON_ADMIN_PASSWORD` |

## Appli Android

L'appli est dans [`android/`](android/) (Kotlin, Jetpack Compose, Media3) :

- **Écouter** : reprise de la lecture en cours, récemment écoutés (bibliothèque et Apple Music mélangés),
  playlists, ajouts récents.
- **Bibliothèque** : playlists (et intelligentes), artistes, albums, tous les titres, favoris.
- **Recherche** : ta bibliothèque et Apple Music. Un appui sur un titre Apple Music le lance tout de suite ;
  la flèche le télécharge dans ta bibliothèque.
- **Lecture** : logo HI-RES / CD / MP3, pochette animée, cœur Favoris, file d'attente, aléatoire, répétition.
  Un appui sur la pochette ou le titre ouvre l'album, sur le nom de l'artiste ouvre l'artiste.
- **Toujours prête** : la file d'attente et la position sont gardées sur le téléphone et rechargées avant
  tout le reste, donc rien à charger en ouvrant l'appli ou en montant en voiture.
- **Android Auto** : Récents, Playlists, Albums (tes albums préférés en premier), Artistes, recherche et commande vocale.
- **Hors ligne** : le téléphone entouré (album, playlist, lecteur) garde les titres sur le téléphone, même qualité,
  lus sans réseau (Bibliothèque › Sur le téléphone). Côté Apple Music, le logo serveur télécharge dans ta bibliothèque.
- **Albums préférés** : un cœur sur la page d'un album (indépendant des titres favoris).
- Lit FLAC, ALAC, MP3, AAC, Opus, WAV… (décodeurs FFmpeg intégrés).

L'APK est publié dans les [Releases](https://github.com/florenteyrin-svg/sillon/releases) quand la clé de
signature est enregistrée dans les secrets du dépôt (`SILLON_KEYSTORE_B64`, `SILLON_KEYSTORE_PASSWORD`).

## Appli Windows

Dans [`windows/`](windows/) (C#, WPF) : décompresse `Sillon-Windows-….zip` depuis les
[Releases](https://github.com/florenteyrin-svg/sillon/releases) et lance `Sillon.exe`, rien à installer.

- **Bit-perfect** : le fichier est envoyé tel quel à la carte son ou au DAC (WASAPI exclusif), sans le mixeur
  de Windows. Sous le titre, « Bit-perfect · 24 bits / 96 kHz » le confirme.
- Bibliothèque, recherche et écoute Apple Music, téléchargement sur le serveur, paroles synchronisées,
  favoris, albums préférés, « Les plus écoutés ».
- Touches multimédia du clavier, panneau de Windows, boutons dans la barre des tâches, mini-lecteur.
- **Appareils** : piloter le téléphone depuis le PC et inversement, « Écouter ici », « Y envoyer ».
- **Music Assistant** : envoyer la musique sur les enceintes et les piloter.
- **À la carte** : file des téléchargements, compte Apple (code de validation), réglages, maintenance.
- **Graver** : MiniDisc ou CD audio (graveur du PC, CD-R fermé, pauses de 2 s, sans CD-Text). **MiniDisc (NetMD)** : envoyer un album, une playlist ou une compile « À graver » sur un MiniDisc branché
  en USB (Sony MZ-N707 et autres NetMD), en SP, LP2 ou LP4, avec les titres et le nom du disque. Le serveur
  prépare le son (PCM pour SP, ATRAC3 avec atracdenc pour LP2/LP4). Une seule fois : installer le pilote
  WinUSB pour le lecteur avec [Zadig](https://zadig.akeo.ie) (les étapes sont dans la page MiniDisc).
  Cette partie est un portage de netmd-js : l'appli Windows est sous GPL-2.0 (voir `windows/LICENCE.md`).

## Appli Apple TV

Pour Apple TV 4K (tvOS 17 ou plus). Elle lit la bibliothèque et les **versions Dolby Atmos** des albums
(dossier « Mes Dolby Atmos ») : le fichier est envoyé tel quel et l'Apple TV transmet l'Atmos à l'ampli
ou à la barre de son en HDMI.

1. Télécharge le dernier `Sillon-AppleTV-….ipa` dans les
   [Releases](https://github.com/florenteyrin-svg/sillon/releases) (tag `tvos-v…`).
2. Fais-le signer et installer par un service de signature (Signulous…) : l'appli n'est pas sur l'App Store.
3. Connecte-toi avec l'adresse du serveur (ex. `192.168.1.20:4747`), ton utilisateur et ton mot de passe.

Pour l'Atmos : Réglages de l'Apple TV › Vidéo et audio › Format audio : Dolby Atmos activé.
Les albums qui ont une version Atmos portent une pastille bleue ; le bouton « Dolby Atmos » de leur page la lance.

## Sécurité (accès depuis l'extérieur)

- Seul nginx (HTTPS) doit être ouvert sur la box : **jamais le port 4747**. À la carte et la session Apple
  ne sont pas joignables de l'extérieur (ils n'écoutent qu'à l'intérieur du conteneur).
- **Mot de passe** : à changer dans l'appli (Réglages → Changer le mot de passe), 12 caractères minimum ;
  un mot de passe de 20 caractères tiré d'un gestionnaire (Bitwarden…) est l'idéal. Il faut ensuite le
  remettre dans Music Assistant (fournisseur Subsonic). Les applis restent connectées (elles ont leur clé).
- **Téléphone perdu** : Réglages → Déconnecter les autres appareils (nouvelle clé pour le compte).
- **Essais de mot de passe** : après 10 erreurs en 15 minutes, l'adresse est bloquée 15 minutes
  (ligne `security:` dans `docker logs sillon`). Les applis connectées ne sont jamais bloquées.
- `SILLON_ADMIN_PASSWORD` du `.env` ne sert qu'au tout premier démarrage : une fois le compte créé, vide-le.

Dans le `server { … }` de nginx :

```nginx
# La vraie adresse de la personne (pour le blocage des essais)
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
proxy_set_header Host $host;
# Pas de clé dans les journaux : seules les adresses sans leurs paramètres sont notées
access_log /var/log/nginx/sillon.log sillon_sans_cle;
# Toujours en HTTPS
add_header Strict-Transport-Security "max-age=31536000" always;
# Écoute en continu : pas de coupure sur les longs morceaux
proxy_buffering off;
proxy_read_timeout 1h;
```

et une fois, dans le bloc `http { … }` :

```nginx
log_format sillon_sans_cle '$remote_addr [$time_local] "$request_method $uri" $status $body_bytes_sent';
```

## Pour les curieux

- [docs/architecture.md](docs/architecture.md) : comment c'est construit, l'API, la suite.
- [docs/spiral.md](docs/spiral.md) : ranger les dossiers avec Spiral sans perdre favoris, playlists et écoutes.
- Le serveur est écrit en Go (`server/`), une base SQLite dans le dossier de données.

## Feuille de route

1. ~~Serveur : bibliothèque, ajout instantané, Subsonic, à la carte, playlists intelligentes~~
2. Appli Android : ~~lecture, bibliothèque, recherche Apple Music, Android Auto, file gardée~~ ;
   à venir : widget vinyle, envoi vers Music Assistant, playlists hors ligne, paroles
3. Appli Windows, carte simple pour le mur Home Assistant
