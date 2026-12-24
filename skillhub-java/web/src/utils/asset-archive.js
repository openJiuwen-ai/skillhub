import { BlobReader, BlobWriter, ZipReader, ZipWriter } from '@zip.js/zip.js'

const MAX_PACKAGE_FILES = 1000
const MAX_PACKAGE_BYTES = 512 * 1024 * 1024

/**
 * 把用户选择的目录打包，去掉选择器附带的外层目录名。
 * @param {File[]} files 浏览器返回的目录文件
 */
export async function zipAssetDirectory(files) {
  if (!files.length) throw new Error('请选择包含资产文件的目录')
  if (files.length > MAX_PACKAGE_FILES) throw new Error('资产包最多包含 1000 个文件')
  if (files.reduce((size, file) => size + file.size, 0) > MAX_PACKAGE_BYTES) throw new Error('目录文件总大小不能超过 512 MB')

  const root = files[0].webkitRelativePath?.split('/')[0]
  const names = new Set()
  const entries = files.map((file) => {
    const [folder, ...parts] = (file.webkitRelativePath || '').split('/')
    if (!root || folder !== root || !parts.length || parts.some((part) => !part || part === '.' || part === '..' || /[:\\\u0000]/.test(part))) {
      throw new Error('目录中包含无效的文件路径')
    }
    const path = parts.join('/')
    if (names.has(path)) throw new Error('目录中包含重复的文件路径')
    names.add(path)
    return { path, file }
  })

  const archive = new BlobWriter('application/zip')
  const writer = new ZipWriter(archive, { useWebWorkers: false })
  try {
    for (const { path, file } of entries) {
      // 存储模式避免文本文件压缩比过高而触发服务端的资源包限制。
      await writer.add(path, new BlobReader(file), { level: 0 })
    }
  } catch (error) {
    await writer.close().catch(() => {})
    throw error
  }
  const blob = await writer.close()
  return new File([blob], root + '.zip', { type: 'application/zip' })
}

/**
 * 只解压当前选择的文件，同时兼容旧包清单省略外层目录的情况。
 * @param {Blob} archive 已通过校验的 ZIP
 * @param {string} path 文件清单中的路径
 * @param {number} maxBytes 预览字节上限
 */
export async function readAssetArchiveFile(archive, path, maxBytes) {
  const reader = new ZipReader(new BlobReader(archive), { useWebWorkers: false })
  try {
    const entries = (await reader.getEntries()).filter((entry) => !entry.directory)
    const root = entries[0]?.filename.split('/')[0]
    const prefix = root && entries.every((entry) => entry.filename.startsWith(root + '/')) ? root + '/' : ''
    const matches = entries.filter((entry) => entry.filename === path || (prefix && entry.filename === prefix + path))
    const exact = matches.find((entry) => entry.filename === path)
    const entry = exact || (matches.length === 1 ? matches[0] : null)
    if (!entry) throw new Error('在 ZIP 中找不到该文件')
    if (entry.uncompressedSize > maxBytes) throw new Error('文件超过在线预览大小上限')

    const chunks = []
    let size = 0
    const output = new WritableStream({
      write(chunk) {
        size += chunk.byteLength
        if (size > maxBytes) throw new Error('文件超过在线预览大小上限')
        chunks.push(chunk)
      }
    })
    await entry.getData(output, { checkSignature: true })
    return new Blob(chunks)
  } finally {
    await reader.close()
  }
}
