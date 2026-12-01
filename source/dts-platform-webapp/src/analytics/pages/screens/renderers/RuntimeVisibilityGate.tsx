import type { ReactNode } from 'react';
import { useScreenRuntime } from '../ScreenRuntimeContext';
import type { ScreenComponent } from '../types';
import { resolveComponentVariableVisibility } from './shared/chartUtils';

/**
 * Runtime pages place every component in an absolutely positioned box. A component hidden by its variable rule
 * renders nothing inside that box, but the empty box still lies over what is beneath it and swallows clicks (a hidden
 * full-screen popup blocks the whole page). Leave the box out until the rule shows the component.
 */
export function RuntimeVisibilityGate({ component, children }: { component: ScreenComponent; children: ReactNode }) {
    const runtime = useScreenRuntime();
    if (runtime.hiddenComponentIds?.[component.id] === true) {
        return null;
    }
    return resolveComponentVariableVisibility(component.config, runtime.values) ? <>{children}</> : null;
}
