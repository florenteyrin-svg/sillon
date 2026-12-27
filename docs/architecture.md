# Architecture

```
            Nginx Proxy Manager (un seul domaine)
                         │
                   ┌─────▼─────┐   réseau Docker interne   ┌──────────────┐
 Appli Android ───▶│  Sillon   │──────────────────────────▶│  à la carte  │──▶ Apple Music
 Music Assistant ─▶│  :4747    │                           │  :7373       │
 Symfonium ───────▶└─────┬─────┘                           └──────┬───────┘
                         │ lecture seule                          │ écrit les FLAC
                         ▼                                        ▼
                     /music  ◀───────────── même dossier ─────────┘
```

À la carte (dossier `alacarte/`) est la version personnalisée décrite dans `alacarte/MES_MODIFS.md`.
Les fichiers du module Apple (`wrapper/rootfs/system`, ~116 Mo, inchangés) ne sont pas copiés ici :
le Dockerfile du wrapper les récupère dans le dépôt d'origine à un commit fixe.

## Serveur (`server/`)

| Paquet | Rôle |
|---|---|
| `scanner` | Ignore les dossiers contenant un fichier `.ignore` (et les dossiers cachés). Parcourt `/music`, lit les tags et la qualité (FLAC en natif, le reste via ffprobe), suit les changements avec inotify. Un fichier doit rester 2 s sans changer avant d'être lu, pour ne pas lire un téléchargement à moitié écrit. Un scan complet tourne au démarrage puis toutes les 6 h (`SILLON_RESCAN_HOURS`) par sécurité ; seuls les fichiers modifiés sont relus. |
| `db` | SQLite (WAL) : titres, albums, artistes, comptes, playlists, favoris, écoutes, file d'attente. |
| `subsonic` | API Subsonic 1.16.1 + extensions OpenSubsonic (`apiKeyAuthentication`, `songLyrics`, `formPost`). Paroles lues depuis les `.lrc` posés par à la carte. |
| `api` | API propre aux applis Sillon (ci-dessous). |
| `alacarte` | Client d'à la carte (connexion par compte, recherche, téléchargements, file). |
| `smart` | Règles des playlists intelligentes → une requête SQL. |
| `events` | Diffusion des événements en direct (Server-Sent Events). |

### Identifiants

Stables et préfixés : `tr-` titre (chemin du fichier), `al-` album (artiste de l'album + nom),
`ar-` artiste, `pl-` playlist. Un album réparti sur plusieurs dossiers reste un seul album.

### Champs ajoutés aux réponses Subsonic

- `quality` sur les titres et albums : `hires`, `cd`, `atmos` ou `lossy` (le logo à afficher).
  La version Dolby Atmos d'un album reste un album séparé.
- `animatedCover: true` sur les titres et albums qui ont une pochette animée (`cover/animated.mp4`
  dans le dossier de l'album, enregistrée par à la carte).
- `smart` sur les playlists.

## API Sillon (`/api`)

Connexion identique à Subsonic : `Authorization: Bearer <clé API>` (clé donnée par `/api/me`),
Basic, ou paramètres `u`/`p` (ou `t`/`s`).

| Méthode | Chemin | Rôle |
|---|---|---|
| GET | `/api/health` | État (sans connexion) |
| GET | `/api/me` | Compte et clé API |
| GET | `/api/events` | Flux d'événements : `library.added`, `library.removed`, `library.scan`, `download.job` |
| GET | `/api/library/status` | Nombre de titres, albums, répartition des qualités |
| GET | `/api/library/changes?since=<unix>` | Titres ajoutés depuis, pour une mise à jour locale rapide |
| GET | `/api/animated-cover/{id}` | Pochette animée (vidéo MP4 en boucle) d'un album ou d'un titre |
| GET | `/api/catalog/search?q=` | Recherche Apple Music ; chaque album/titre porte `inLibrary` (+ `libraryId`) |
| GET | `/api/catalog/album/{id}` | Détail d'un album Apple Music |
| GET | `/api/catalog/artist/{id}` | Détail d'un artiste Apple Music |
| POST | `/api/catalog/download` | `{"type":"album"\|"song"\|"playlist","id":"…"}` |
| GET | `/api/catalog/jobs` | Téléchargements en cours et récents |
| POST | `/api/catalog/play` | Écoute directe d'un titre Apple Music `{"id","albumId","title","artist","album","artwork","duration"}` → `{"url"}` |
| GET | `/api/catalog/stream/{id}` | Le son du titre (MP4/ALAC), envoyé pendant qu'il se télécharge, puis depuis le cache |
| GET | `/api/mix/transition?from=&to=` | Mix DJ : passage entre deux titres (voir « Mix DJ ») |
| GET | `/api/mix/segment?id=&prev=&next=` | Mix DJ : un titre et son passage d'entrée, en un seul fichier |
| GET | `/api/recent` | Récemment écoutés : titres de la bibliothèque et du catalogue mélangés |
| GET/POST | `/api/smart-playlists` | Liste / création `{"name","rules"}` |
| PUT | `/api/smart-playlists/{id}` | Modification |
| POST | `/api/smart-playlists/preview` | Nombre de titres d'un jeu de règles |

### Règles des playlists intelligentes

```json
{
  "match": "all",
  "rules": [
    {"field": "genre", "op": "contains", "value": "rap"},
    {"field": "year", "op": "between", "value": [2000, 2010]},
    {"field": "added", "op": "inlast", "value": 30},
    {"field": "quality", "op": "is", "value": "hires"},
    {"field": "starred", "op": "is", "value": true}
  ],
  "sort": "random",
  "limit": 200
}
```

- Champs texte : `title artist album albumartist genre path quality suffix`
  (opérateurs `is isnot contains notcontains startswith`).
- Champs nombre : `year duration playcount bitdepth samplerate track` (`is isnot gt lt between`).
- Dates : `added lastplayed` (`inlast notinlast`, en jours).
- `starred` : `true` / `false`.
- Tri : `random added added_asc plays last_played title artist year`.

## Écoute directe (catalogue Apple Music)

1. L'appli appelle `POST /api/catalog/play`. Sillon demande à à la carte (`POST /api/stream/song/{id}`,
   ajouté dans `alacarte/backend/routes/stream.mjs`) de récupérer le titre dans `/cache/{id}/`, jamais
   dans la bibliothèque.
2. L'outil de téléchargement est réglé pour écrire le fichier au fil du déchiffrement
   (`max-memory-limit: 0`) ; Sillon envoie ce fichier qui grandit au téléphone (`/api/catalog/stream/{id}`).
   Le son démarre dès les premiers fragments, quelques secondes après l'appui.
3. Réécouter le titre = lecture depuis le cache, instantanée et avec avance rapide.
4. Le cache garde sa taille sous `SILLON_CACHE_MAX_GB` (10 Go) : les titres écoutés le moins récemment
   partent en premier. Télécharger un titre avec la flèche le retire du cache.

## Mix DJ (téléphone)

`dj/sillon_dj.py` (numpy, scipy, rubberband, ffmpeg, et Demucs avec PyTorch pour séparer les voix) est dans l'image de
Sillon et lancé par `server/internal/mix`, un calcul à la fois, en priorité basse. `SILLON_DJ_SCRIPT` change son chemin
(fichier absent : pas de mix). Aucune musique ne quitte le serveur.

1. **Écoute** : tempo, battements suivis d'un bout à l'autre (un groupe qui accélère reste calé), premiers temps de
   mesure, tonalité, niveau mesure par mesure. Vérifié sur de vrais morceaux : battements à 5 ms, et tempo
   déformé de ±2 à 3 % toujours suivi ; un son sans rythme est reconnu comme tel.
2. **Séparation** : les 88 dernières secondes de A et les 72 premières de B en batterie, basse, instruments et voix, puis les
   phrases chantées (début et fin). Modèle `htdemucs` (Meta, 84 Mo) récupéré une fois par Sillon dans `<data>/dj` ;
   environ une minute de calcul et 1,6 Go de mémoire par transition sur 4 cœurs. Sans le modèle ou sans mémoire libre :
   mix sans séparation (comme avant).
3. **Transition** :
   - `glide` : 8 mesures (ou 4), le BPM glisse de l'un à l'autre. Toutes les places possibles de départ de A et d'entrée de B
     sont comparées, avec qui chante quand : A finit sa phrase sur le rythme de B, ou B commence sur celui de A, jamais
     deux voix ensemble, jamais une phrase coupée si c'est évitable, jamais de trou dans le rythme : la
     grosse caisse et la basse de A restent jusqu'à ce que celles de B jouent vraiment (une ouverture calme laisserait un
     trou) ; un disque fort descend doucement vers un disque plus faible. Les instruments peuvent boucler 4 mesures après la fin de A ou avant le début de B. Grosses caisses et basses échangées
     sur un premier temps ; tonalités différentes : l'harmonie change avec le chanteur. Jusqu'à 30 % d'écart de tempo.
     L'instrumental de B arrive sous les dernières phrases de A, sans la voix de B, qui n'entre qu'une fois A fini. Une
     ouverture de B sans batterie reçoit quatre mesures de sa propre batterie. Passage de 8, 12 ou 16 mesures (4 au pire) ;
   - `echo` : écart plus grand, A finit sa phrase, s'arrête sur une mesure et s'éloigne en échos, B démarre ;
   - `fade` : pas de rythme, simple fondu, la voix de B après celle de A.
4. **Un titre = un fichier** : `GET /api/mix/segment?id=&prev=&next=` (44,1 kHz / 24 bits) = transition d'entrée + titre
   jusqu'au départ de la suivante. `prepare=1` ne donne que l'état. `GET /api/mix/transition?from=&to=` donne la transition.
5. **Téléphone** (`DjMixer.kt`, `Cut.kt`, activé dans les Réglages) : seulement ce qui est lancé depuis une playlist
   (Favoris et Les plus écoutés compris), jamais un album, une recherche ou un titre ajouté à la file depuis ailleurs. Les trois prochains
   passages sont demandés d'avance. Un titre de la file est remplacé quand son fichier est prêt ; celui en cours n'est pas
   touché : sa fin est avancée pendant qu'il joue (`Cut.kt`), à l'échantillon près, et remise si la file change. Le fichier
   suivant est demandé à la même fréquence (`rate=`), et lu par le même décodeur, pour que le son ne s'arrête pas entre
   les deux. Au moindre problème, le titre d'origine est joué.
6. **Gardé pour de bon** dans `<data>/dj` : `voices/` = batterie, basse et voix séparées de la fin et du début de chaque
   chanson (environ 19 Mo par chanson, jamais effacées ; un mix avec deux chansons connues prend 10 s au lieu de 60) ; `mix/` = les transitions
   (20 Go au plus, sans limite d'âge). Les fichiers assemblés pour le lecteur restent dans `<cache>/mix`, 4 Go au plus.
7. **Analyse par chanson** (`dj/sillon_song.py`, pour un mix fait par le téléphone ; pas utilisée pour l'instant) : battements, tonalité, niveaux,
   phrases chantées des 70 premières et 80 dernières secondes, et les 60 premières secondes sans la voix (FLAC). Faite sur
   un PC Windows par « Sillon Analyse » (`windows/Analyse`, carte graphique via DirectML ou processeur ; `dj/voices.py` lit
   le modèle sans torch), gardée par le serveur dans `<data>/dj/songs`. `GET /api/mix/playlists`, `GET /api/mix/songs?playlist=`
   (celles à faire), `GET|PUT /api/mix/song/{id}/info|intro` (écriture : administrateur).
