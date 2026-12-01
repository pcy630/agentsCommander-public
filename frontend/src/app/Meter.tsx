/**
 * A percentage bar that needs no inline style.
 *
 * <p>The CSP is `style-src 'self'`, so a `style={{width: …}}` would simply not apply. The bar is therefore
 * an SVG whose track and fill are sized with attributes, and the colours come from classes. A missing
 * value renders as an em dash instead of an empty bar: "unknown" and "zero" must not look the same.
 */
export function Meter({percent, label}: {percent: number | null | undefined; label: string}) {
    if (percent === null || percent === undefined || Number.isNaN(percent)) {
        return <span className="meter meter-unknown" aria-label={`${label}：未采样`}>—</span>;
    }
    const clamped = Math.max(0, Math.min(100, percent));
    const tone = clamped >= 90 ? 'tone-danger' : clamped >= 75 ? 'tone-warn' : 'tone-ok';
    return <svg className="meter" viewBox="0 0 100 6" preserveAspectRatio="none" role="img"
                aria-label={`${label}：${percent.toFixed(0)}%`}>
        <rect className="meter-track" x="0" y="0" width="100" height="6" rx="3"/>
        <rect className={`meter-fill ${tone}`} x="0" y="0" width={clamped} height="6" rx="3"/>
    </svg>;
}
