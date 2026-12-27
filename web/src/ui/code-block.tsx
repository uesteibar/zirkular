import { copyCode } from './clipboard'
import { COPY_CODE_CLASS, COPY_CODE_LABEL, CODE_BLOCK_CLASS } from './codeBlockNames'
import { Icon } from './icons'

/**
 * A fenced code block as text. The button stands beside the `pre`, not in it, so it stays where it is while a long
 * line scrolls. The same markup as the editor's (`editor/codeBlockView.ts`), styled together.
 */
export function CodeBlock({ text, lang }: { text: string; lang?: string }) {
  return (
    <div className={CODE_BLOCK_CLASS} data-language={lang}>
      <pre>
        <code>{text}</code>
      </pre>
      {/* As on Android: a block with nothing in it has nothing to copy. */}
      {text.trim() && (
        <button
          type="button"
          className={COPY_CODE_CLASS}
          aria-label={COPY_CODE_LABEL}
          onClick={(e) => {
            e.stopPropagation()
            void copyCode(text)
          }}
        >
          <Icon name="copy" size="sm" />
        </button>
      )}
    </div>
  )
}
