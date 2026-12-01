/**
 * The e2e tree is outside `tsconfig.json` (which covers `src/**`) and this workspace has no `@types/node`,
 * so the evidence writer declares the two Node functions it uses. `playwright.config.ts` does the same for
 * `process`. This is a type declaration only: the runner is Node and the functions exist at runtime.
 */
declare module 'node:fs/promises' {
    export function mkdir(path: string, options?: {recursive?: boolean}): Promise<void>;
    export function writeFile(path: string, data: string, encoding?: string): Promise<void>;
}
