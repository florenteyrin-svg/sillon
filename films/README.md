# Films

Appli pour demander des films et des séries à Seerr (qui les envoie à Radarr / Sonarr, puis Transmission).
Serveur : https://films.tazr2.ovh

- `tvos/` : appli Apple TV (SwiftUI). GitHub la construit à chaque modification
  (workflow « Films Apple TV ») : `.ipa` non signé dans les Releases, à signer avec Signulous.
  Connexion avec le compte Jellyfin, ou un compte Seerr local (e-mail) pour un mot de passe plus court.
- `android/` : appli Android (WebView sur films.tazr2.ovh). `./build.sh` construit `Films.apk`
  (SDK Android requis). La clé de signature n'est pas dans le dépôt.
