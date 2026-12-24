d="lib/Nova Ray/Nuit orange"
mkdir -p "$(dirname "$d/cover/animated.mp4")"
ffmpeg -v error -y -f lavfi -i "testsrc2=s=1080x1080:r=25:d=6" -pix_fmt yuv420p -c:v libx264 -an "$d/cover/animated.mp4"
ffmpeg -v error -y -f lavfi -i "mandelbrot=s=1080x1920" -frames:v 1 photo.jpg; true
