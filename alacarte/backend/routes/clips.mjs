import express from 'express'

import {
  albumClips,
  artistClips,
  cancelClipJob,
  clearFinishedClipJobs,
  getClipTidy,
  startClipTidy,
  enqueueClip,
  listClipJobs,
  searchClips,
} from '../lib/clips.mjs'
import { isMissingCatalogResource, sendAppleError } from '../lib/appleErrors.mjs'

// Onglet Clips (perso)
export const clipsRouter = express.Router()

function fail(res, err) {
  if (err?.statusCode) return res.status(err.statusCode).json({ error: err.message })
  return sendAppleError(res, err, isMissingCatalogResource(err) ? 404 : 502)
}

clipsRouter.get('/search', async (req, res) => {
  const term = String(req.query.q || '').trim()
  if (!term) return res.json({ clips: [], artists: [] })
  try {
    res.json(await searchClips(term))
  } catch (err) {
    fail(res, err)
  }
})

clipsRouter.get('/artist/:id', async (req, res) => {
  try {
    res.json(await artistClips(req.params.id))
  } catch (err) {
    fail(res, err)
  }
})

clipsRouter.get('/jobs', (_req, res) => {
  res.json({ jobs: listClipJobs() })
})

clipsRouter.post('/download', async (req, res) => {
  try {
    // album : l'album dont la page a proposé le clip (il y est rangé, au numéro du morceau)
    const a = req.body?.album
    const album = a && typeof a.name === 'string' && a.name
      ? { id: String(a.id || ''), name: a.name, artistName: typeof a.artistName === 'string' ? a.artistName : null, trackNumber: Number(a.trackNumber) || null }
      : null
    res.json(await enqueueClip(req.body?.id, album))
  } catch (err) {
    fail(res, err)
  }
})

clipsRouter.post('/jobs/:id/cancel', (req, res) => {
  res.json({ ok: cancelClipJob(req.params.id) })
})

clipsRouter.post('/jobs/clear', (_req, res) => {
  clearFinishedClipJobs()
  res.json({ ok: true })
})

// Les clips d'un album (page de l'album dans Sillon)
clipsRouter.get('/album/:id', async (req, res) => {
  try {
    res.json(await albumClips(req.params.id))
  } catch (err) {
    fail(res, err)
  }
})

// Ranger les clips déjà là comme Mes FLAC (Artiste - Album/NN. Titre.mp4)
clipsRouter.get('/tidy', (_req, res) => {
  res.json(getClipTidy())
})

clipsRouter.post('/tidy', (_req, res) => {
  res.json(startClipTidy())
})
