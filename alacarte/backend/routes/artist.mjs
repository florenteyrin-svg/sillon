import express from 'express'

import { sendAppleError } from '../lib/appleErrors.mjs'
import { readSettings } from '../lib/settingsStore.mjs'
import { loadArtistCatalogCached } from '../lib/artistCatalogCache.mjs'
import { getArtistArtwork, getArtistTopSongs } from '../lib/appleApi.mjs'
import { mapSong } from './search.mjs'

export const artistRouter = express.Router()

artistRouter.get('/:id', async (req, res) => {
  try {
    const id = String(req.params.id || '').trim()
    if (!id) return res.status(400).json({ error: 'id required' })
    const settings = await readSettings()
    const storefront = String(
      req.query.storefront || settings.storefront || 'us',
    )
    const language = settings.language || 'en-US'
    const catalog = await loadArtistCatalogCached({
      artistId: id,
      storefront,
      language,
      explicitFilter: settings.explicitFilter || 'explicit',
    })
    if (!catalog?.artist) return res.status(404).json({ error: 'artist not found' })
    res.json({
      artist: catalog.artist,
      albums: catalog.albums,
      storefront,
    })
  } catch (err) {
    sendAppleError(res, err)
  }
})

// Sillon: the artist's logo (stylised name, transparent picture) and big photo when Apple has them.
// Every artwork whose key holds "logo" is a logo candidate, wherever Apple puts it.
artistRouter.get('/:id/artwork', async (req, res) => {
  try {
    const id = String(req.params.id || '').trim()
    if (!id) return res.status(400).json({ error: 'id required' })
    const settings = await readSettings()
    const storefront = String(req.query.storefront || settings.storefront || 'us')
    const data = await getArtistArtwork({ storefront, id, language: settings.language || 'en-US' })
    const attrs = data?.data?.[0]?.attributes || {}
    const logos = []
    const keys = []
    const walk = (o, path) => {
      if (!o || typeof o !== 'object') return
      for (const [k, v] of Object.entries(o)) {
        const p = path ? `${path}.${k}` : k
        if (v && typeof v === 'object' && typeof v.url === 'string') {
          keys.push(p)
          if (/logo/i.test(p)) logos.push({ key: p, url: v.url, width: v.width, height: v.height })
        } else walk(v, p)
      }
    }
    walk(attrs, '')
    const ea = attrs.editorialArtwork || {}
    const hero = ea.superHeroTall || ea.centeredFullscreenBackground || ea.superHeroWide || null
    res.json({ logos, hero: hero?.url || null, keys })
  } catch (err) {
    sendAppleError(res, err)
  }
})

// Sillon: the artist's top songs, mapped like search results
artistRouter.get('/:id/top-songs', async (req, res) => {
  try {
    const id = String(req.params.id || '').trim()
    if (!id) return res.status(400).json({ error: 'id required' })
    const settings = await readSettings()
    const storefront = String(req.query.storefront || settings.storefront || 'us')
    const limit = Math.min(Math.max(Number(req.query.limit || 20), 1), 50)
    const data = await getArtistTopSongs({ storefront, id, language: settings.language || 'en-US', limit })
    const songs = (data?.data || []).map((x) => mapSong(x, (rel) => rel || id))
    res.json({ songs, storefront })
  } catch (err) {
    sendAppleError(res, err)
  }
})
