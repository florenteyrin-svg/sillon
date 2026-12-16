import crypto from 'node:crypto'
import fs from 'node:fs'
import fsp from 'node:fs/promises'
import path from 'node:path'

import { readAppleCreds, readSettings } from './settingsStore.mjs'
import { getAlbum, getArtistMusicVideos, getMusicVideo, searchCatalog } from './appleApi.mjs'
import { withAppleRetry } from './appleWait.mjs'
import { collectAlbumDirs, findAppleAlbumId } from './animatedArtwork.mjs'
import { spawnAmdp, writeAmdpConfig } from './amdpRunner.mjs'
import { fitFileName, sanitizeSegment } from './libraryMatchKey.mjs'

// Clips (perso) : telechargement des clips Apple Music dans
// <musique>/Mes Clips/<Artiste>/<Titre>.mp4, avec la vignette <Titre>.jpg a
// cote (Jellyfin la prend comme image). Une file a part de celle des albums,
// un clip a la fois. amdp a besoin de mp4decrypt (installe dans le Dockerfile)
// et du media-user-token.

const MUSIC_ROOT = process.env.AMDL_MUSIC_PATH || '/music'
export const CLIPS_FOLDER = process.env.AMDL_CLIPS_FOLDER || 'Mes Clips'
// Sur le meme disque que la musique : un clip 4K fait vite 1 Go.
const STAGING_ROOT = path.join(MUSIC_ROOT, '.amdl-tmp')
const MAX_JOBS_KEPT = 60
const STALL_MS = 10 * 60 * 1000

export function clipsRoot() {
  return path.join(MUSIC_ROOT, CLIPS_FOLDER)
}

function artworkFrom(attrs, maxWidth = 1920) {
  const a = attrs?.artwork
  if (!a?.url) return null
  let w = Number(a.width) || 1280
  let h = Number(a.height) || 720
  if (w > maxWidth) {
    h = Math.round((h * maxWidth) / w)
    w = maxWidth
  }
  return a.url.replace('{w}', String(w)).replace('{h}', String(h)).replace('{f}', 'jpg')
}

// Rangement comme Mes FLAC : Mes Clips/<Artiste - Album>/NN. Titre.mp4 (+ .jpg). Sans album connu :
// Mes Clips/<Artiste - Clips>/Titre.mp4. album = { id, name, artistName, trackNumber }.
export function clipPaths(artistName, name, album) {
  const folder = album?.name
    ? `${album.artistName || artistName || 'Artiste inconnu'} - ${album.name}`
    : `${artistName || 'Artiste inconnu'} - Clips`
  const dir = path.join(clipsRoot(), sanitizeSegment(folder))
  const n = Number(album?.trackNumber) || 0
  const title = `${n ? `${String(n).padStart(2, '0')}. ` : ''}${name || 'Clip'}`
  const base = fitFileName(`${sanitizeSegment(title)}.mp4`).replace(/\.mp4$/, '')
  return { dir, video: path.join(dir, `${base}.mp4`), thumb: path.join(dir, `${base}.jpg`) }
}

// L'ancien rangement (Mes Clips/<Artiste>/<Titre>.mp4)
function oldClipPaths(artistName, name) {
  const dir = path.join(clipsRoot(), sanitizeSegment(artistName || 'Artiste inconnu'))
  const base = fitFileName(`${sanitizeSegment(name || 'Clip')}.mp4`).replace(/\.mp4$/, '')
  return { dir, video: path.join(dir, `${base}.mp4`), thumb: path.join(dir, `${base}.jpg`) }
}

// Index des clips rangés (lu aussi par Sillon) : chemin relatif -> { id, artist, title, album, albumArtist, track }
const INDEX_NAME = '.sillon-clips.json'
let clipIndex = null
function indexFile() {
  return path.join(clipsRoot(), INDEX_NAME)
}
function loadIndex() {
  if (clipIndex) return clipIndex
  try {
    clipIndex = JSON.parse(fs.readFileSync(indexFile(), 'utf8')) || {}
  } catch {
    clipIndex = {}
  }
  return clipIndex
}
let indexChain = Promise.resolve()
function saveIndex() {
  indexChain = indexChain.then(async () => {
    await fsp.mkdir(clipsRoot(), { recursive: true })
    const tmp = `${indexFile()}.tmp`
    await fsp.writeFile(tmp, JSON.stringify(loadIndex(), null, 1))
    await fsp.rename(tmp, indexFile())
  }).catch((err) => console.warn(`[clips] index : ${err.message}`))
  return indexChain
}
function indexClip(videoAbs, entry) {
  loadIndex()[path.relative(clipsRoot(), videoAbs).split(path.sep).join('/')] = entry
  return saveIndex()
}

/** Chemin relatif du clip s'il est déjà dans Mes Clips (par id Apple, ou artiste + titre), sinon null. */
export function ownedClip(clip) {
  if (!clip?.name) return null
  const key = `${titleKey(clip.artistName)}|${titleKey(clip.name)}`
  for (const [rel, e] of Object.entries(loadIndex())) {
    if ((e.id && e.id === String(clip.id)) || `${titleKey(e.artist)}|${titleKey(e.title)}` === key) {
      if (fs.existsSync(path.join(clipsRoot(), rel))) return rel
    }
  }
  const old = oldClipPaths(clip.artistName, clip.name).video
  return fs.existsSync(old) ? path.relative(clipsRoot(), old) : null
}

function albumOf(raw) {
  const a = raw?.relationships?.albums?.data?.[0]
  if (!a?.attributes?.name) return null
  return { id: String(a.id), name: a.attributes.name, artistName: a.attributes.artistName || null, trackNumber: null }
}

export function normalizeMusicVideo(raw) {
  const at = raw?.attributes || {}
  const artistName = at.artistName || ''
  const name = at.name || ''
  return {
    id: String(raw?.id || ''),
    name,
    artistName,
    artistId: raw?.relationships?.artists?.data?.[0]?.id || null,
    albumName: at.albumName || null,
    durationMs: at.durationInMillis || null,
    releaseDate: at.releaseDate || null,
    year: at.releaseDate ? String(at.releaseDate).slice(0, 4) : null,
    has4K: Boolean(at.has4K),
    hasHDR: Boolean(at.hasHDR),
    contentRating: at.contentRating || null,
    artwork: artworkFrom(at, 640),
    artworkLarge: artworkFrom(at, 1920),
    url: at.url || null,
    album: albumOf(raw),
    inLibrary: Boolean(name) && ownedClip({ id: raw?.id, artistName, name }) !== null,
  }
}

function withJobState(clip) {
  const job = [...state.jobs.values()].find(
    (j) => j.clipId === clip.id && (j.status === 'queued' || j.status === 'running'),
  )
  return job ? { ...clip, job: publicJob(job) } : clip
}

// --- Recherche ------------------------------------------------------------

export async function searchClips(term) {
  const settings = await readSettings()
  const json = await searchCatalog({
    storefront: settings.storefront || 'us',
    term,
    types: 'music-videos,artists',
    limit: 25,
    language: settings.language || 'en-US',
  })
  const clips = (json?.results?.['music-videos']?.data || []).map(normalizeMusicVideo).map(withJobState)
  const artists = (json?.results?.artists?.data || []).slice(0, 8).map((a) => ({
    id: String(a.id),
    name: a.attributes?.name || '',
    artwork: a.attributes?.artwork?.url
      ? a.attributes.artwork.url.replace('{w}', '300').replace('{h}', '300').replace('{f}', 'jpg')
      : null,
  }))
  return { clips, artists }
}

export async function artistClips(artistId) {
  const settings = await readSettings()
  const storefront = settings.storefront || 'us'
  const language = settings.language || 'en-US'
  const out = []
  for (let offset = 0, page = 0; page < 5; page += 1) {
    const json = await getArtistMusicVideos({ storefront, id: artistId, language, offset })
    const data = json?.data || []
    out.push(...data)
    if (!json?.next || data.length === 0) break
    offset += data.length
  }
  const clips = out.map(normalizeMusicVideo).map(withJobState)
  clips.sort((a, b) => String(b.releaseDate || '').localeCompare(String(a.releaseDate || '')))
  return { artistName: clips[0]?.artistName || null, clips }
}

// --- File de telechargement ---------------------------------------------

const state = {
  jobs: new Map(), // id -> job
  queue: [],
  running: null,
}

function publicJob(j) {
  const { abort, ...rest } = j
  return rest
}

export function listClipJobs() {
  return [...state.jobs.values()].sort((a, b) => b.createdAt - a.createdAt).map(publicJob)
}

function update(job, patch) {
  Object.assign(job, patch, { updatedAt: Date.now() })
}

function prune() {
  const done = [...state.jobs.values()]
    .filter((j) => j.status === 'done' || j.status === 'failed')
    .sort((a, b) => b.createdAt - a.createdAt)
  for (const j of done.slice(MAX_JOBS_KEPT)) state.jobs.delete(j.id)
}

export async function enqueueClip(clipId, albumHint = null) {
  const id = String(clipId || '').trim()
  if (!/^\d+$/.test(id)) {
    const e = new Error('identifiant de clip invalide')
    e.statusCode = 400
    throw e
  }
  for (const j of state.jobs.values()) {
    if (j.clipId === id && (j.status === 'queued' || j.status === 'running')) return publicJob(j)
  }
  const creds = await readAppleCreds()
  if (!creds.mediaUserToken) {
    const e = new Error('Les clips demandent un media-user-token (Réglages)')
    e.statusCode = 400
    throw e
  }
  const settings = await readSettings()
  const storefront = settings.storefront || 'us'
  const raw = await getMusicVideo({ storefront, id, language: settings.language || 'en-US' })
  const clip = normalizeMusicVideo(raw?.data?.[0])
  if (!clip.id) {
    const e = new Error('clip introuvable')
    e.statusCode = 404
    throw e
  }
  if (clip.inLibrary) {
    const e = new Error('Déjà dans Mes Clips')
    e.statusCode = 409
    throw e
  }
  const album = albumHint?.name ? albumHint : await placeInAlbum(clip.album, clip.name, settings).catch(() => clip.album)
  const job = {
    id: crypto.randomUUID(),
    clipId: id,
    name: clip.name,
    artistName: clip.artistName,
    artwork: clip.artwork,
    artworkLarge: clip.artworkLarge,
    album,
    storefront,
    status: 'queued',
    progress: 0,
    message: 'En attente',
    error: null,
    file: null,
    createdAt: Date.now(),
    updatedAt: Date.now(),
  }
  state.jobs.set(job.id, job)
  state.queue.push(job.id)
  prune()
  setImmediate(tick)
  return publicJob(job)
}

export function cancelClipJob(jobId) {
  const job = state.jobs.get(jobId)
  if (!job) return false
  if (job.status === 'queued') {
    state.queue = state.queue.filter((x) => x !== jobId)
    update(job, { status: 'failed', error: 'Annulé', message: 'Annulé' })
    return true
  }
  if (job.status === 'running') {
    job.cancelled = true
    job.abort?.abort()
    return true
  }
  return false
}

export function clearFinishedClipJobs() {
  for (const j of [...state.jobs.values()]) {
    if (j.status === 'done' || j.status === 'failed') state.jobs.delete(j.id)
  }
}

function tick() {
  if (state.running) return
  const nextId = state.queue.shift()
  if (!nextId) return
  const job = state.jobs.get(nextId)
  if (!job || job.status !== 'queued') return setImmediate(tick)
  state.running = job.id
  runClip(job)
    .catch((err) => {
      console.error(`[clips] ${job.artistName} - ${job.name}:`, err.message)
      update(job, {
        status: 'failed',
        error: job.cancelled ? 'Annulé' : err.message,
        message: job.cancelled ? 'Annulé' : `Échec : ${err.message}`,
      })
    })
    .finally(() => {
      delete job.abort
      state.running = null
      setImmediate(tick)
    })
}

async function findVideos(dir, out = []) {
  const entries = await fsp.readdir(dir, { withFileTypes: true }).catch(() => [])
  for (const e of entries) {
    const abs = path.join(dir, e.name)
    if (e.isDirectory()) await findVideos(abs, out)
    else if (/\.(mp4|m4v)$/i.test(e.name)) {
      const st = await fsp.stat(abs).catch(() => null)
      if (st) out.push({ abs, size: st.size })
    }
  }
  return out
}

async function moveFile(from, to) {
  try {
    await fsp.rename(from, to)
  } catch (err) {
    if (err.code !== 'EXDEV') throw err
    await fsp.copyFile(from, to)
    await fsp.rm(from, { force: true })
  }
}

async function saveThumb(url, dest) {
  if (!url) return
  try {
    const res = await fetch(url, { signal: AbortSignal.timeout(30_000) })
    if (!res.ok) return
    await fsp.writeFile(dest, Buffer.from(await res.arrayBuffer()))
  } catch {
    /* la vignette est un bonus */
  }
}

async function runClip(job) {
  update(job, { status: 'running', message: 'Préparation', progress: 0 })
  const settings = await readSettings()
  const creds = await readAppleCreds()
  const staging = path.join(STAGING_ROOT, `clip-${job.id}`)
  await fsp.mkdir(staging, { recursive: true })
  const ctl = new AbortController()
  job.abort = ctl
  try {
    await writeAmdpConfig({ settings, mediaUserToken: creds.mediaUserToken, stagingRoot: staging })
    const url = `https://music.apple.com/${encodeURIComponent(job.storefront)}/music-video/_/${encodeURIComponent(job.clipId)}`
    update(job, { message: 'Téléchargement depuis Apple Music' })

    const tail = []
    let lastLineAt = Date.now()
    const watchdog = setInterval(() => {
      if (Date.now() - lastLineAt > STALL_MS) {
        job.stalled = true
        ctl.abort()
      }
    }, 15_000)
    let result
    try {
      const { waitExit } = spawnAmdp({
        args: [url],
        cwd: staging,
        signal: ctl.signal,
        onLine: ({ line }) => {
          lastLineAt = Date.now()
          tail.push(line)
          if (tail.length > 30) tail.shift()
          const pct = /(\d{1,3}(?:\.\d+)?)\s?%/.exec(line)
          if (pct) {
            const p = Math.max(0, Math.min(99, Math.round(Number(pct[1]))))
            if (p !== job.progress) update(job, { progress: p })
          }
          if (/decrypt/i.test(line)) update(job, { message: 'Déchiffrement' })
          else if (/mux|MP4Box/i.test(line)) update(job, { message: 'Assemblage' })
        },
      })
      result = await waitExit
    } catch (err) {
      if (err.name === 'AbortError' || ctl.signal.aborted) {
        throw new Error(job.stalled ? 'bloqué (aucune sortie depuis 10 min)' : 'Annulé')
      }
      throw err
    } finally {
      clearInterval(watchdog)
    }
    if (job.cancelled) throw new Error('Annulé')

    const videos = (await findVideos(staging)).sort((a, b) => b.size - a.size)
    if (result?.code !== 0 || videos.length === 0) {
      const hint = tail.filter((l) => /error|fail|not found|mp4decrypt|token|unavailable/i.test(l)).slice(-2).join(' | ')
      console.error(`[clips] amdp exit ${result?.code} :\n${tail.join('\n')}`)
      throw new Error(hint || `aucun fichier vidéo (code ${result?.code})`)
    }

    update(job, { message: 'Rangement dans Mes Clips', progress: 99 })
    const dest = clipPaths(job.artistName, job.name, job.album)
    await fsp.mkdir(dest.dir, { recursive: true, mode: 0o775 })
    await moveFile(videos[0].abs, dest.video)
    await fsp.chmod(dest.video, 0o664).catch(() => {})
    await saveThumb(job.artworkLarge, dest.thumb)
    await indexClip(dest.video, indexEntry(job.clipId, job.artistName, job.name, job.album))
    console.log(`[clips] ajouté : ${path.relative(MUSIC_ROOT, dest.video)}`)
    update(job, {
      status: 'done',
      progress: 100,
      message: 'Dans Mes Clips',
      file: path.relative(MUSIC_ROOT, dest.video),
    })
  } finally {
    await fsp.rm(staging, { recursive: true, force: true }).catch(() => {})
  }
}

// --- Clips des albums (perso, pour Sillon) ---------------------------------
// Les clips d'un album = les clips de son artiste dont le titre est celui d'un
// morceau de l'album (+ les clips rangés directement dans l'album par Apple).

const CONFIG_DIR = process.env.AMDL_CONFIG_DIR || '/config'
const SCAN_FILE = path.join(CONFIG_DIR, 'clips-scan.json')
const ARTIST_TTL_MS = 6 * 60 * 60 * 1000
const artistVideos = new Map() // artistId -> { at, clips }

function titleKey(s) {
  return String(s || '')
    .toLowerCase()
    .replace(/\s*[([](feat\.?|ft\.?|with|avec)\s[^)\]]*[)\]]/g, '')
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim()
}

async function videosOfArtist(artistId, settings, call) {
  const hit = artistVideos.get(artistId)
  if (hit && Date.now() - hit.at < ARTIST_TTL_MS) return hit.clips
  const storefront = settings.storefront || 'us'
  const language = settings.language || 'en-US'
  const out = []
  for (let offset = 0, page = 0; page < 5; page += 1) {
    const json = await call(() => getArtistMusicVideos({ storefront, id: artistId, language, offset }))
    const data = json?.data || []
    out.push(...data)
    if (!json?.next || data.length === 0) break
    offset += data.length
  }
  const clips = out.map(normalizeMusicVideo)
  artistVideos.set(artistId, { at: Date.now(), clips })
  return clips
}

/** Les clips (normalisés) des morceaux de l'album Apple albumId. */
export async function clipsForAlbum(albumId, settings, call = (fn) => withAppleRetry(fn)) {
  const storefront = settings.storefront || 'us'
  const language = settings.language || 'en-US'
  const raw = await call(() => getAlbum({ storefront, id: albumId, language }))
  const album = raw?.data?.[0]
  if (!album) return []
  const tracks = album.relationships?.tracks?.data || []
  const ctx = (n) => ({ id: String(album.id), name: album.attributes?.name || '', artistName: album.attributes?.artistName || null, trackNumber: n || null })
  const found = new Map()
  for (const t of tracks) if (t.type === 'music-videos') found.set(String(t.id), { ...normalizeMusicVideo(t), album: ctx(t.attributes?.trackNumber) })
  const numbers = new Map()
  for (const t of tracks) if (t.type === 'songs' && !numbers.has(titleKey(t.attributes?.name))) numbers.set(titleKey(t.attributes?.name), t.attributes?.trackNumber)
  const names = new Set([...numbers.keys()].filter(Boolean))
  const artistIds = new Set((album.relationships?.artists?.data || []).map((a) => String(a.id)))
  for (const t of tracks) for (const a of t.relationships?.artists?.data || []) if (artistIds.size < 3) artistIds.add(String(a.id))
  for (const artistId of artistIds) {
    const vids = await videosOfArtist(artistId, settings, call).catch(() => [])
    for (const v of vids) if (names.has(titleKey(v.name)) && !found.has(v.id)) found.set(v.id, { ...v, album: ctx(numbers.get(titleKey(v.name))) })
  }
  // Un seul clip par morceau (Apple a parfois deux versions du même clip) : le 4K, sinon le plus récent
  const byTitle = new Map()
  for (const v of found.values()) {
    const k = `${titleKey(v.artistName)}|${titleKey(v.name)}`
    const cur = byTitle.get(k)
    if (!cur || (v.has4K && !cur.has4K) || (v.has4K === cur.has4K && String(v.releaseDate) > String(cur.releaseDate))) byTitle.set(k, v)
  }
  return [...byTitle.values()]
}

async function enqueueMany(clips, tag) {
  let queued = 0
  for (const c of clips) {
    if (c.inLibrary) continue
    try {
      await enqueueClip(c.id, c.album)
      queued += 1
      await new Promise((r) => setTimeout(r, 300)) // doucement avec Apple
    } catch (err) {
      if (err.statusCode !== 409) console.warn(`[clips] ${tag} ${c.name}: ${err.message}`)
      if (/media-user-token/.test(err.message)) break
    }
  }
  return queued
}

/** Après le téléchargement d'un album : ses clips aussi, si « clips avec les albums » est activé. */
export function queueClipsForJob(job) {
  if (!job?.albumId || job.kind !== 'album' || job.discovery) return
  setImmediate(async () => {
    try {
      const settings = await readSettings()
      if (!settings.downloadClips) return
      const creds = await readAppleCreds()
      if (!creds.mediaUserToken) return
      const clips = await clipsForAlbum(job.albumId, { ...settings, storefront: job.storefront || settings.storefront })
      const n = await enqueueMany(clips, 'album')
      if (n) console.log(`[clips] ${n} clip(s) ajouté(s) à la file pour l'album ${job.albumId}`)
    } catch (err) {
      console.warn(`[clips] clips de l'album ${job.albumId} : ${err.message}`)
    }
  })
}

// Recherche dans toute la bibliothèque (Sillon > Clips > Télécharger)
const scan = {
  running: false,
  phase: 'idle',
  scanned: 0,
  total: 0,
  current: null,
  found: [],
  startedAt: null,
  finishedAt: null,
  stopRequested: false,
  error: null,
}

function scanStatus() {
  const { running, phase, scanned, total, current, startedAt, finishedAt, stopRequested, error } = scan
  const found = scan.found.map((c) => ({ ...withJobState(c), inLibrary: ownedClip(c) !== null }))
  return { running, phase, scanned, total, current, startedAt, finishedAt, stopRequested, error, found }
}

let scanLoaded = false
async function loadScan() {
  if (scanLoaded) return
  scanLoaded = true
  try {
    const saved = JSON.parse(await fsp.readFile(SCAN_FILE, 'utf8'))
    if (Array.isArray(saved?.found)) Object.assign(scan, { found: saved.found, finishedAt: saved.finishedAt || null, total: saved.total || 0, scanned: saved.total || 0 })
  } catch {
    /* pas encore de recherche */
  }
}

export async function getClipScan() {
  await loadScan()
  return scanStatus()
}

export function stopClipScan() {
  if (scan.running) scan.stopRequested = true
  return scanStatus()
}

export async function startClipScan() {
  await loadScan()
  if (scan.running) return scanStatus()
  Object.assign(scan, { running: true, phase: 'scanning', scanned: 0, total: 0, current: null, found: [], startedAt: Date.now(), finishedAt: null, stopRequested: false, error: null })
  runScan()
    .catch((err) => {
      scan.error = err.message
      console.error('[clips] recherche :', err)
    })
    .finally(async () => {
      Object.assign(scan, { running: false, phase: 'done', current: null, finishedAt: Date.now() })
      await fsp.writeFile(SCAN_FILE, JSON.stringify({ found: scan.found, finishedAt: scan.finishedAt, total: scan.total })).catch(() => {})
    })
  return scanStatus()
}

async function runScan() {
  const settings = await readSettings()
  const call = (fn) => withAppleRetry(fn, { shouldStop: () => scan.stopRequested })
  const albums = []
  await collectAlbumDirs(MUSIC_ROOT, albums)
  const skip = new Set([CLIPS_FOLDER.toLowerCase(), 'mes dolby atmos'])
  const list = albums.filter((a) => !skip.has(path.relative(MUSIC_ROOT, a.dir).split(path.sep)[0].toLowerCase()))
  scan.total = list.length
  scan.phase = 'matching'
  const seen = new Set()
  const doneAlbums = new Set()
  for (const album of list) {
    if (scan.stopRequested) break
    scan.current = path.relative(MUSIC_ROOT, album.dir)
    try {
      const id = await findAppleAlbumId(album, settings, call)
      if (id && !doneAlbums.has(id)) {
        doneAlbums.add(id)
        for (const c of await clipsForAlbum(id, settings, call)) {
          if (seen.has(c.id)) continue
          seen.add(c.id)
          if (!c.inLibrary) scan.found.push(c)
        }
      }
    } catch (err) {
      if (scan.stopRequested) break
      console.warn(`[clips] recherche ${scan.current}: ${err.message}`)
    } finally {
      scan.scanned += 1
    }
  }
  console.log(`[clips] recherche terminée : ${scan.found.length} clip(s) à télécharger sur ${scan.scanned} album(s)`)
}

/** Met en file les clips trouvés (tous, ou ceux de ids). */
export async function downloadScanned(ids) {
  await loadScan()
  const want = Array.isArray(ids) && ids.length ? new Set(ids.map(String)) : null
  const todo = scan.found.filter((c) => (!want || want.has(c.id)) && ownedClip(c) === null)
  setImmediate(() => enqueueMany(todo, 'recherche').catch(() => {}))
  return { queued: todo.length }
}

function indexEntry(id, artist, title, album) {
  return {
    id: id ? String(id) : null,
    artist: artist || '',
    title: title || '',
    album: album?.name || null,
    albumArtist: album?.artistName || null,
    track: Number(album?.trackNumber) || null,
  }
}

/** L'album Apple d'un clip (son single, souvent) avec le numéro du morceau dedans. */
async function placeInAlbum(album, name, settings) {
  if (!album?.id) return album || null
  const raw = await withAppleRetry(() => getAlbum({ storefront: settings.storefront || 'us', id: album.id, language: settings.language || 'en-US' }))
  const a = raw?.data?.[0]
  if (!a) return album
  const key = titleKey(name)
  const t = (a.relationships?.tracks?.data || []).find((x) => titleKey(x.attributes?.name) === key)
  return { id: String(a.id), name: a.attributes?.name || album.name, artistName: a.attributes?.artistName || album.artistName, trackNumber: t?.attributes?.trackNumber || null }
}

// --- Ranger les clips déjà là (ancien rangement Artiste/Titre.mp4) ---------

const tidy = { running: false, total: 0, done: 0, moved: 0, current: null, finishedAt: null, error: null }

export function getClipTidy() {
  return { ...tidy }
}

export function startClipTidy() {
  if (tidy.running) return getClipTidy()
  Object.assign(tidy, { running: true, total: 0, done: 0, moved: 0, current: null, finishedAt: null, error: null })
  runTidy()
    .catch((err) => {
      tidy.error = err.message
      console.error('[clips] rangement :', err)
    })
    .finally(() => Object.assign(tidy, { running: false, current: null, finishedAt: Date.now() }))
  return getClipTidy()
}

async function findAppleClip(artist, title, settings) {
  const storefront = settings.storefront || 'us'
  const language = settings.language || 'en-US'
  const json = await withAppleRetry(() => searchCatalog({ storefront, term: `${artist} ${title}`, types: 'music-videos', limit: 10, language }))
  const hit = (json?.results?.['music-videos']?.data || []).find(
    (v) => titleKey(v.attributes?.name) === titleKey(title) && titleKey(v.attributes?.artistName).includes(titleKey(artist)),
  )
  if (!hit) return null
  const full = await withAppleRetry(() => getMusicVideo({ storefront, id: hit.id, language }))
  return normalizeMusicVideo(full?.data?.[0] || hit)
}

async function runTidy() {
  const settings = await readSettings()
  const root = clipsRoot()
  const index = loadIndex()
  const todo = []
  for (const d of await fsp.readdir(root, { withFileTypes: true }).catch(() => [])) {
    if (!d.isDirectory() || d.name.startsWith('.')) continue
    for (const f of await fsp.readdir(path.join(root, d.name)).catch(() => [])) {
      if (!/\.mp4$/i.test(f) || f.startsWith('.')) continue
      const rel = `${d.name}/${f}`
      if (!index[rel]) todo.push({ dir: d.name, file: f })
    }
  }
  tidy.total = todo.length
  for (const { dir, file } of todo) {
    const artist = dir.replace(/ - Clips$/, '')
    const title = file.replace(/\.mp4$/i, '').replace(/^\d{1,3}\.\s+/, '')
    tidy.current = `${artist} – ${title}`
    const from = path.join(root, dir, file)
    try {
      const clip = await findAppleClip(artist, title, settings).catch(() => null)
      const album = clip?.album ? await placeInAlbum(clip.album, clip.name, settings).catch(() => clip.album) : null
      const dest = clipPaths(clip?.artistName || artist, clip?.name || title, album)
      if (dest.video !== from) {
        if (fs.existsSync(dest.video)) {
          console.warn(`[clips] rangement : ${path.relative(root, dest.video)} existe déjà, ${dir}/${file} reste en place`)
          await indexClip(from, indexEntry(clip?.id, clip?.artistName || artist, clip?.name || title, null))
          continue
        }
        await fsp.mkdir(dest.dir, { recursive: true, mode: 0o775 })
        await moveFile(from, dest.video)
        const thumb = from.replace(/\.mp4$/i, '.jpg')
        if (fs.existsSync(thumb)) await moveFile(thumb, dest.thumb).catch(() => {})
        else if (clip?.artworkLarge) await saveThumb(clip.artworkLarge, dest.thumb)
        tidy.moved += 1
        const left = await fsp.readdir(path.join(root, dir)).catch(() => ['?'])
        if (left.length === 0) await fsp.rmdir(path.join(root, dir)).catch(() => {})
      }
      await indexClip(dest.video, indexEntry(clip?.id, clip?.artistName || artist, clip?.name || title, album))
    } catch (err) {
      console.warn(`[clips] rangement ${dir}/${file}: ${err.message}`)
    } finally {
      tidy.done += 1
      await new Promise((r) => setTimeout(r, 300))
    }
  }
  console.log(`[clips] rangement terminé : ${tidy.moved} clip(s) déplacé(s) sur ${tidy.total}`)
}

// Au démarrage : les clips encore à l'ancien rangement sont rangés par album (une fois l'appli prête)
setTimeout(() => {
  if (process.env.AMDL_CLIPS_TIDY === '0') return
  startClipTidy()
}, 90_000).unref?.()
