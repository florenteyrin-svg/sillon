# Sillon et Spiral

Spiral range et convertit les fichiers du disque. Sillon les lit et suit les changements : favoris, playlists,
écoutes, file d'attente et titres gardés sur le téléphone restent attachés au bon morceau.

## Les dossiers

Les chemins partent du dossier de musique, celui qui contient `Mes FLAC` et `Mes MP3`.

```
Mes FLAC/Albums/Artiste - Album/01. Titre.flac
Mes FLAC/Compilations/Artiste - Album/01. Titre.flac
Mes FLAC/Singles/Artiste - Titre/01. Titre.flac        (les EP vont aussi ici)
Mes MP3/Albums, Mes MP3/Compilations, Mes MP3/Singles   (pareil)
```

- Les noms `Albums`, `Compilations` et `Singles` sont exacts. Le nom du dossier de chaque album ne change pas.
- Dès qu'un de ces trois dossiers existe, à la carte y range aussi ses nouveaux téléchargements. Un album déjà
  présent garde sa place, même si elle a été choisie à la main.
- Spiral ne touche pas à `Mes Playlists`, `Mes Découvertes`, `Mes Dolby Atmos`, `Mes Clips`.

## Ce que Spiral doit respecter

1. Déplacer le dossier d'album entier (pochette, paroles `.lrc`, fichier `.alacarte-version`, dossier `cover`), par un simple
   renommage quand c'est possible.
2. À la conversion en MP3, garder tous les tags (titre, artiste, album, artiste de l'album, numéros de piste et de disque)
   et la pochette. Écrire le MP3 en entier sous un nom commençant par un point, puis le renommer.
3. Mettre les FLAC remplacés dans un dossier « Mis de côté » que Sillon ne lit pas : hors du dossier de musique, ou avec un
   fichier vide nommé `.ignore` dedans. Ne rien supprimer sans demander.
4. Ajouter une ligne par fichier déplacé ou converti à la fin de `.sillon/deplacements.jsonl` (UTF-8), **avant** de
   déplacer le fichier :

```
{"from":"Mes FLAC/Zao - Soleil/01. Un.flac","to":"Mes FLAC/Albums/Zao - Soleil/01. Un.flac"}
{"from":"Mes FLAC/Zao - Faux/01. Un.flac","to":"Mes MP3/Albums/Zao - Faux/01. Un.mp3"}
```

   Une annulation est un déplacement comme un autre : une ligne dans l'autre sens.

## Ce que fait Sillon

Quand un fichier disparaît et qu'un autre arrive, Sillon regarde d'abord cette liste. Sans elle, il reconnaît le morceau à
son titre, son artiste, son album, son numéro et sa durée. Un morceau disparu reste reconnaissable pendant 90 jours.
