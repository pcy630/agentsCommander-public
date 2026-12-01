import ReactMarkdown, {type Components} from 'react-markdown';
import remarkGfm from 'remark-gfm';

const components: Components = {
    // react-markdown's default URL transform removes unsafe protocols. Do not turn an empty,
    // rejected URL into a clickable link to the current page.
    a: ({href, children, title}) => href
        ? <a href={href} title={title} target="_blank" rel="noopener noreferrer">{children}</a>
        : <span>{children}</span>,
    pre: ({children}) => <pre tabIndex={0} aria-label="代码，可横向滚动">{children}</pre>,
    table: ({children}) => <div className="markdown-table-scroll" role="region" aria-label="表格，可横向滚动"
                              tabIndex={0}><table>{children}</table></div>,
};

/** The same CommonMark/GFM renderer for stored messages and incomplete live drafts.
 * Raw HTML stays escaped text: do not add rehype-raw or bypass the default URL transform.
 */
export function Markdown({text, className}: {text: string; className?: string}) {
    return <div className={`markdown${className ? ` ${className}` : ''}`}>
        <ReactMarkdown remarkPlugins={[remarkGfm]} components={components}>{text}</ReactMarkdown>
    </div>;
}
