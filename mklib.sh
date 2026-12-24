song(){ # artist album n title c1 c2 ext args
  d="lib/$1/$2"; mkdir -p "$d"
  [ -f "$d/cover.jpg" ] || ffmpeg -v error -f lavfi -i "gradients=s=800x800:c0=$5:c1=$6:n=2:d=1" -frames:v 1 "$d/cover.jpg"
  ffmpeg -v error -y -f lavfi -i "sine=f=300:d=60" "${@:8}" -metadata artist="$1" -metadata album_artist="$1" -metadata album="$2" -metadata title="$4" -metadata track=$3 "$d/0$3 $4.$7"
}
song "Nova Ray" "Nuit orange" 1 "Nuit orange" "#f28c28" "#8a1c4a" flac -ar 96000 -sample_fmt s32
song "Nova Ray" "Nuit orange" 2 "Verre" "#f28c28" "#8a1c4a" flac -ar 96000 -sample_fmt s32
song "Anna Essai" "Jardin vert" 1 "Jardin" "#2a9d8f" "#e9c46a" flac -ar 44100
song "Claire Démo" "Marée basse" 1 "Marée basse" "#1d6fa5" "#0b2545" flac -ar 44100
song "Trio Maquette" "Soleil plein" 1 "Soleil plein" "#ffd166" "#d1495b" mp3 -b:a 320k
song "Paul Modèle" "Brume" 1 "Brume" "#dddddd" "#3d405b" mp3 -b:a 320k


