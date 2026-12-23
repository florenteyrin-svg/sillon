# Modifications perso (par-dessus alacarte à jour du 30/10/2026)

- Onglet Library retiré (/library renvoie à l'accueil)
- Albums : Mes FLAC/<Artiste - Album>, Atmos : Mes Dolby Atmos, AAC : Mes MP3
- Playlists : Mes Playlists/<Nom>/NN. Titre.flac, tagguées comme un seul album avec la pochette de la playlist
- NOUVEAU : ce qu'octo-fiesta télécharge quand tu écoutes (Tempus, Symfonium) va dans « Mes Découvertes »
  - ces fichiers ne comptent pas comme « déjà dans la bibliothèque » dans alacarte
  - quand tu télécharges pour de vrai depuis alacarte, ça va dans Mes FLAC et la copie
    de Mes Découvertes est supprimée automatiquement (même ISRC)
  - nom du dossier : DISCOVERY_FOLDER dans backend/lib/folderLayout.mjs
- Mes Découvertes contient un fichier `.ignore` : Jellyfin ne l'affiche pas
- Les découvertes non gardées sont supprimées après 30 jours (variable AMDL_DISCOVERY_DAYS, 0 = jamais)
- API pour Allstarr : POST /api/integration/v1/{songs|albums|playlists}/:id/keep = vrai téléchargement (cœur)
- Pochettes animées (18/11/2026) : quand Apple en propose une, elle est enregistrée dans
  `<dossier de l'album>/cover/animated.mp4` (vidéo muette en boucle, H.264)
  - automatique après chaque téléchargement (album, titre, complétion d'album, découvertes)
  - bibliothèque existante : Réglages > Maintenance > « Récupérer les pochettes animées »
  - le dossier cover contient un `.ignore` : Jellyfin ne le scanne pas
  - code : backend/lib/animatedArtwork.mjs ; AMDL_ANIMATED_ARTWORK=0 pour désactiver
- Onglet Clips (18/11/2026) : chercher un clip ou un artiste, voir tous ses clips, télécharger
  - rangés comme Mes FLAC : `Mes Clips/<Artiste - Album>/NN. Titre.mp4` + vignette `.jpg` (AMDL_CLIPS_FOLDER pour changer) ;
    sans album connu : `Mes Clips/<Artiste - Clips>/Titre.mp4`. Index `Mes Clips/.sillon-clips.json` (lu par Sillon)
  - l'ancien rangement (`<Artiste>/<Titre>.mp4`) est rangé par album au démarrage (`startClipTidy`,
    `GET/POST /api/clips/tidy` ; AMDL_CLIPS_TIDY=0 pour ne pas le faire tout seul)
  - file à part (un clip à la fois), demande le media-user-token
  - Dockerfile : ajout de mp4decrypt (Bento4), nécessaire à amdp pour les clips
  - code : backend/lib/clips.mjs, backend/routes/clips.mjs, frontend/src/pages/Clips.tsx
  - `GET /api/clips/album/:id` : les clips des morceaux d'un album Apple (clips de l'artiste au même titre) ;
    `POST /api/clips/download` accepte `album` ({ name, artistName, trackNumber }) pour ranger le clip avec cet album

- **Pochette animée dans la fiche album** (pour Sillon) : `GET /api/album/:id` renvoie aussi
  `album.animatedVideo`, l'adresse de la pochette animée d'Apple (playlist HLS), ou `null`.
- **Photo des artistes dans la recherche** (pour Sillon) : `GET /api/search` renvoie aussi
  `artworkTemplate` pour chaque artiste.

## Logo et grande photo des artistes (Sillon)
- `lib/appleApi.mjs` : `getArtistArtwork` (artiste avec `extend=editorialArtwork,…`).
- `routes/artist.mjs` : `GET /api/artist/:id/artwork` → `{ logos, hero, keys }` ; tout visuel dont le nom contient « logo » est proposé comme logo.
- `GET /api/artist/:id/top-songs` → `{ songs }` (vue Apple `top-songs`, même format que la recherche) ; `mapSong` exporté de `routes/search.mjs`.
- `lib/queue.mjs` `cancelJob` : sur un téléchargement terminé ou en échec, le retire de la liste (et de `queue_jobs`) au lieu de ne rien faire.
- `lib/queue.mjs` : un téléchargement de playlist annulé retire les morceaux déjà posés dans la bibliothèque (`placedByJob`, `removePlacedFiles`), et le dossier de la playlist s'il l'avait créé et qu'il n'y reste plus de musique.
- `routes/discover.mjs` (`GET /api/discover`) : classements Apple (titres, albums, playlists) + playlists par ambiance, gardés 1 h ; `getCharts` dans `lib/appleApi.mjs` ; `mapAlbum`/`mapPlaylist` exportés ; les titres d'une playlist (`normalizePlaylist`) portent leur `albumId`.
- `routes/stream.mjs` : `MAX_PARALLEL` passé de 2 à 4 (Sillon prépare d'avance les 2 premiers titres d'une page).
- `routes/search.mjs` `mapAlbum` : chaque album porte `hasAtmos` (Apple le propose en Dolby Atmos), pour le badge « Dolby Atmos » des applis Sillon. Sillon télécharge la version Atmos à côté (`POST /api/download` avec `quality: "atmos"`) une fois la version FLAC d'un album « liké » arrivée.

- **Limite quotidienne** (09/12/2026, pour Sillon) : Apple bloque l'adresse environ une journée après
  ~1500 titres d'un coup. La file ne lance plus de téléchargement quand 1000 titres ont été téléchargés
  sur les dernières 24 h : les albums restent « en attente » avec le message « Limite de 1000 titres par
  24 h… reprise dans … » et repartent tout seuls. Réglage : `AMDL_DAILY_TRACK_LIMIT` (0 = pas de limite).
  Au premier démarrage, les téléchargements finis des dernières 24 h (historique de la file) sont comptés aussi.
  Code : `tickQueue` dans backend/lib/queue.mjs. `GET /api/queue` renvoie aussi `daily: {used, limit, nextFreeAt}`.

## Pause automatique si Apple bloque (lib/queue.mjs)

- Si 2 albums de suite échouent entièrement (`N of N track(s) failed to download`), la file se met en pause toute seule pendant 24 h (meta `sillon_block_pause` `{at, until, failed}`).
- Au bout de 24 h, elle reprend toute seule et tente un album : s'il échoue encore entièrement, nouvelle pause de 24 h.
- « Reprendre » à la main annule la pause. `getQueueState()` renvoie `blockPause`.

## Limite quotidienne : seuls les titres vraiment téléchargés comptent (lib/queue.mjs)

- Un album compte tous ses titres pendant qu'il tourne (pour ne jamais dépasser la limite), puis, à la fin, seulement ce qu'il a vraiment téléchargé : les titres en échec et ceux déjà dans la bibliothèque ne comptent plus.
- Une seule fois après la mise à jour, les dernières 24 h sont recomptées depuis l'historique des jobs (meta `sillon_daily_recount`).
- Clips dans les albums (20/12/2026) : mp4decrypt est hors du PATH (`/usr/local/lib/sillon-mv`), seul le
  téléchargement d'un clip l'ajoute (`spawnAmdp({ musicVideos: true })`). Un album (ex. « Video Album »)
  ignore donc ses clips (« skip MV dl ») au lieu d'échouer en entier sur « MV mux failed ».
- Rangement Albums / Compilations / Singles dans Mes FLAC et Mes MP3 (docs/spiral.md) : suivi dès qu'un de ces dossiers existe
