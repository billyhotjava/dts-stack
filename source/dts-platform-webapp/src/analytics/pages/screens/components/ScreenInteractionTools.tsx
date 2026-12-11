import { useState } from 'react';
import { useScreen } from '../ScreenContext';
import { detectInteractionCycles } from '../interactionGraph';
import { commitScreenPageDraft } from '../screenPageState';
import type { LinkageLocation } from '../screenLinkages';
import { GlobalVariableManager } from './GlobalVariableManager';
import { LinkageGraphPanel } from './LinkageGraphPanel';

export function ScreenInteractionTools({ currentPageIndex, onLocate }: {
    currentPageIndex: number;
    onLocate: (location: LinkageLocation) => void;
}) {
    const { state, updateConfig, editorReadonly } = useScreen();
    const { config, selectedIds } = state;
    const [open, setOpen] = useState<'graph' | 'variables' | null>(null);

    return (
        <>
            <div className="flex shrink-0 flex-wrap gap-2 border-b border-border-default px-3 py-2">
                <button type="button" className="property-btn-small" onClick={() => setOpen('graph')}>联动关系图</button>
                <button type="button" className="property-btn-small" disabled={editorReadonly} onClick={() => setOpen('variables')}>
                    全局变量
                </button>
            </div>
            {open === 'graph' && (
                <LinkageGraphPanel config={commitScreenPageDraft(config, currentPageIndex)} selectedIds={selectedIds}
                    onLocate={onLocate} onClose={() => setOpen(null)} />
            )}
            {open === 'variables' && !editorReadonly && (
                <GlobalVariableManager open variables={config.globalVariables ?? []} cycleWarnings={detectInteractionCycles(config)}
                    components={config.components} onChange={globalVariables => updateConfig({ globalVariables })}
                    onClose={() => setOpen(null)} />
            )}
        </>
    );
}
