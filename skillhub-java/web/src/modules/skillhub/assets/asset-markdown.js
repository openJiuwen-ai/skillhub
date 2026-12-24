import MarkdownIt from 'markdown-it'

export const MAX_TEXT_PREVIEW_BYTES = 1024 * 1024

const markdown = new MarkdownIt({ html: false, linkify: false })
markdown.renderer.rules.link_open = (tokens, index, options, _env, renderer) => {
  const token = tokens[index]
  if (/^https?:\/\//i.test(token.attrGet('href') || '')) {
    token.attrSet('target', '_blank')
    token.attrSet('rel', 'noopener noreferrer')
  } else {
    token.attrs = token.attrs.filter(([key]) => key !== 'href')
  }
  return renderer.renderToken(tokens, index, options)
}
markdown.renderer.rules.image = (tokens, index) => markdown.utils.escapeHtml(tokens[index].content)

/** 渲染 Markdown，并提取可跳转的标题。 */
export function renderAssetMarkdown(text, headingPrefix) {
  const body = text.replace(/^---[ \t]*\r?\n(?=[\w-]+:[ \t])[\s\S]*?\r?\n---[ \t]*(?:\r?\n|$)/, '')
  const env = {}
  const tokens = markdown.parse(body, env)
  const headings = []
  if (headingPrefix) {
    for (const [index, token] of tokens.entries()) {
      if (token.type !== 'heading_open') continue
      const title = (tokens[index + 1]?.children || [])
        .map((child) => ['softbreak', 'hardbreak'].includes(child.type) ? ' ' : child.content)
        .join('').trim()
      if (!title) continue
      const id = headingPrefix + '-' + index
      token.attrSet('id', id)
      token.attrSet('tabindex', '-1')
      headings.push({ id, title, level: Number(token.tag.slice(1)) })
    }
  }
  return { html: markdown.renderer.render(tokens, markdown.options, env), headings }
}
