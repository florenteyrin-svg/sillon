import express from 'express'

import { getCharts, searchCatalog } from '../lib/appleApi.mjs'
import { sendAppleError } from '../lib/appleErrors.mjs'
import { readSettings } from '../lib/settingsStore.mjs'
import { mapAlbum, mapPlaylist, mapSong } from './search.mjs'

// Sillon : la page « Découvrir » de l'onglet Apple Music, comme l'accueil d'Apple Music : les classements du
// moment (titres, albums, playlists) puis des playlists par ambiance (trouvées par la recherche d'Apple).
// Gardée une heure, pour ne pas solliciter Apple à chaque ouverture.
export const discoverRouter = express.Router()

const MOODS = {
  fr: [
    ['Nouveautés', 'Nouveautés'],
    ['Rap français', 'Rap français'],
    ['Chill', 'Chill'],
    ['Soirée', 'Soirée'],
    ['Sport', 'Sport'],
    ['Concentration', 'Concentration'],
    ['Love', 'Love'],
    ['Années 2000', 'Années 2000'],
  ],
  en: [
    ['New Music', 'New Music'],
    ['Hip-Hop', 'Hip-Hop'],
    ['Chill', 'Chill'],
    ['Party', 'Party'],
    ['Workout', 'Workout'],
    ['Focus', 'Focus'],
    ['Love', 'Love'],
    ['2000s', '2000s'],
  ],
}

let cache = null // { key, at, data }
const TTL = 60 * 60 * 1000

discoverRouter.get('/', async (req, res) => {
  try {
    const settings = await readSettings()
    const storefront = String(req.query.storefront || settings.storefront || 'us')
    const language = settings.language || 'en-US'
    const key = `${storefront}|${language}`
    if (cache && cache.key === key && Date.now() - cache.at < TTL && !req.query.refresh) {
      return res.json(cache.data)
    }
    const own = (rel) => rel || null
    const charts = await getCharts({ storefront, language, limit: 25 })
    const r = charts?.results || {}
    const data = {
      storefront,
      topSongs: (r.songs?.[0]?.data || []).map((x) => mapSong(x, own)),
      topAlbums: (r.albums?.[0]?.data || []).map((x) => mapAlbum(x, own)),
      topPlaylists: (r.playlists?.[0]?.data || []).map(mapPlaylist),
      moods: [],
    }
    const moods = MOODS[String(language).toLowerCase().startsWith('fr') || storefront === 'fr' ? 'fr' : 'en']
    for (const [title, term] of moods) {
      try {
        const found = await searchCatalog({ storefront, term, types: 'playlists', limit: 12, language })
        const playlists = (found?.results?.playlists?.data || []).map(mapPlaylist)
        // Apple's own playlists first (the editorial ones), like Apple Music shows them
        playlists.sort((a, b) => Number(/apple music/i.test(b.curatorName)) - Number(/apple music/i.test(a.curatorName)))
        if (playlists.length) data.moods.push({ title, playlists })
      } catch (err) {
        console.error(`[discover] ${title}:`, err.message)
      }
    }
    cache = { key, at: Date.now(), data }
    res.json(data)
  } catch (err) {
    sendAppleError(res, err)
  }
})
