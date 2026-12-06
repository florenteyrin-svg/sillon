# Licence de l'appli Windows

L'appli Sillon pour Windows est distribuée sous la **GNU General Public License, version 2** (texte complet : `LICENSE-GPL-2.0.txt`).

L'envoi vers MiniDisc (dossier `Sillon/NetMd`) est un portage en C# de
[netmd-js](https://github.com/cybercase/netmd-js) (GPL-2.0), lui-même issu de
[linux-minidisc](https://github.com/linux-minidisc/linux-minidisc) (GPL-2.0). Merci à leurs auteurs.

Le code source complet est dans ce dépôt (dossier `windows/`).

Côté serveur, l'encodage ATRAC3 (LP2 / LP4) utilise [atracdenc](https://github.com/dcherednik/atracdenc)
(LGPL-2.1), compilé tel quel dans l'image Docker depuis ses sources (commit indiqué dans le `Dockerfile`).
