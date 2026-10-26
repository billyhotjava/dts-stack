// @vitest-environment jsdom
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import React, { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it } from 'vitest';
import { ScreenRuntimeProvider, useScreenRuntime } from '../ScreenRuntimeContext';
import type { ScreenComponent } from '../types';
import { RuntimeVisibilityGate } from './RuntimeVisibilityGate';

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

const box = (id: string, config: Record<string, unknown>) =>
    ({ id, type: 'shape', name: id, x: 0, y: 0, width: 1920, height: 1080, zIndex: 900, locked: false, visible: true, config }) as ScreenComponent;
const popup = box('popup', { visibilityRuleEnabled: true, visibilityVariableKey: 'detail', visibilityMatchMode: 'equals', visibilityMatchValues: ['打开'] });

function Setter({ value }: { value: string }) {
    const runtime = useScreenRuntime();
    return <button type="button" onClick={() => runtime.setVariable('detail', value)}>{value}</button>;
}

it('leaves out the runtime box of a component hidden by its variable rule until the rule shows it', async () => {
    const host = document.createElement('div');
    document.body.append(host);
    const root = createRoot(host);
    const shown = () => host.querySelector('[data-testid="popup-box"]') !== null;
    const click = (index: number) => (host.querySelectorAll('button')[index] as HTMLButtonElement).click();
    try {
        await act(async () => {
            root.render(
                <ScreenRuntimeProvider definitions={[]}>
                    <Setter value="打开" />
                    <Setter value="0" />
                    <RuntimeVisibilityGate component={popup}>
                        <div data-testid="popup-box" style={{ position: 'absolute', width: 1920, height: 1080 }} />
                    </RuntimeVisibilityGate>
                    <RuntimeVisibilityGate component={box('plain', {})}>
                        <div data-testid="plain-box" />
                    </RuntimeVisibilityGate>
                </ScreenRuntimeProvider>,
            );
        });
        expect(shown()).toBe(false);
        expect(host.querySelector('[data-testid="plain-box"]')).not.toBeNull();
        await act(async () => click(0));
        expect(shown()).toBe(true);
        await act(async () => click(1));
        expect(shown()).toBe(false);
    } finally {
        await act(async () => {
            root.unmount();
        });
    }
});

it('gates every runtime render of a component, not only its content', () => {
    for (const page of ['ScreenPreviewPage.tsx', 'PublicScreenPage.tsx', 'ScreenExportPage.tsx']) {
        const source = readFileSync(resolve(process.cwd(), 'src/analytics/pages/screens', page), 'utf8');
        const renders = source.split('<ComponentRenderer').length - 1;
        expect(renders, page).toBeGreaterThan(0);
        expect(source.split('<RuntimeVisibilityGate key=').length - 1, page).toBe(renders);
    }
});
