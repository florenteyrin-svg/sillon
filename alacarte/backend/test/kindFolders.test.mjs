import { test } from 'node:test'
import assert from 'node:assert/strict'
import fsp from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'

const { computeFinalDir, releaseKindOf } = await import('../lib/folderLayout.mjs')

test('downloads follow Albums / Compilations / Singles once one of them exists', async () => {
  const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'kinds-'))
  const flac = path.join(root, 'Mes FLAC')
  await fsp.mkdir(flac)
  assert.equal(await computeFinalDir(flac, 'Zao', 'Soleil', null, 'album'), path.join(flac, 'Zao - Soleil'))
  await fsp.mkdir(path.join(flac, 'Albums'))
  assert.equal(await computeFinalDir(flac, 'Zao', 'Soleil', null, 'album'), path.join(flac, 'Albums', 'Zao - Soleil'))
  assert.equal(await computeFinalDir(flac, 'Zao', 'Soleil', null, undefined), path.join(flac, 'Albums', 'Zao - Soleil'))
  assert.equal(await computeFinalDir(flac, 'Zao', 'Ancien', null, 'single'), path.join(flac, 'Singles', 'Zao - Ancien'))
  // Already somewhere: stays there
  await fsp.mkdir(path.join(flac, 'Compilations', 'Zao - Soleil'), { recursive: true })
  assert.equal(await computeFinalDir(flac, 'Zao', 'Soleil', null, 'album'), path.join(flac, 'Compilations', 'Zao - Soleil'))
  // Other folders are never sorted
  const atmos = path.join(root, 'Mes Dolby Atmos')
  await fsp.mkdir(path.join(atmos, 'Albums'), { recursive: true })
  assert.equal(await computeFinalDir(atmos, 'Zao', 'Soleil', null, 'album'), path.join(atmos, 'Zao - Soleil'))
  await fsp.rm(root, { recursive: true })
})

test('releaseKindOf', () => {
  assert.equal(releaseKindOf({ name: 'Tubes', isCompilation: true }), 'compilation')
  assert.equal(releaseKindOf({ name: 'Une - Single', isSingle: true }), 'single')
  assert.equal(releaseKindOf({ name: 'Quatre - EP' }), 'single')
  assert.equal(releaseKindOf({ name: 'Soleil' }), 'album')
  assert.equal(releaseKindOf(null), 'album')
})

test('the library index finds the albums moved into the sorted folders, and forgets the old place', async () => {
  const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'kinds-'))
  process.env.AMDL_MUSIC_PATH = root
  process.env.AMDL_CONFIG_DIR = path.join(root, '.config')
  const mod = await import('../lib/libraryIndex.mjs')
  const put = async (...p) => {
    await fsp.mkdir(path.join(root, ...p), { recursive: true })
    await fsp.writeFile(path.join(root, ...p, '01. Titre.flac'), 'x')
  }
  await put('Mes FLAC', 'Zao - Soleil')
  await put('Mes FLAC', 'Zao - Une')
  const names = async () => (await mod.scanLibrary()).albums.map((a) => a.relPath).sort()
  assert.deepEqual(await names(), ['Mes FLAC/Zao - Soleil', 'Mes FLAC/Zao - Une'])
  await fsp.mkdir(path.join(root, 'Mes FLAC', 'Albums'))
  await fsp.mkdir(path.join(root, 'Mes FLAC', 'Singles'))
  await fsp.rename(path.join(root, 'Mes FLAC', 'Zao - Soleil'), path.join(root, 'Mes FLAC', 'Albums', 'Zao - Soleil'))
  await fsp.rename(path.join(root, 'Mes FLAC', 'Zao - Une'), path.join(root, 'Mes FLAC', 'Singles', 'Zao - Une'))
  const want = ['Mes FLAC/Albums/Zao - Soleil', 'Mes FLAC/Singles/Zao - Une']
  assert.deepEqual(await names(), want)
  assert.deepEqual(await names(), want) // from the cache
  assert.equal((await mod.scanLibrary()).albums[0].artistName, 'Mes FLAC')
  await fsp.rm(root, { recursive: true })
})
