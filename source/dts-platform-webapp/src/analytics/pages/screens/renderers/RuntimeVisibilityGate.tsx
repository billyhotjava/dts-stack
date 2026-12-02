import type { ReactNode } from 'react';
import { useScreenRuntime } from '../ScreenRuntimeContext';
import type { ScreenComponent } from '../types';
import { resolveComponentVariableVisibility } from './shared/chartUtils';

function resolveSingleVisibility(
    component: ScreenComponent,
    visibilityOverrides?: Record<string, boolean>,
    hiddenComponentIds?: Record<string, boolean>,
): boolean {
    if (visibilityOverrides && visibilityOverrides[component.id] !== undefined) {
        return visibilityOverrides[component.id];
    }
    if (hiddenComponentIds?.[component.id] === true) {
        return false;
    }
    return component.visible !== false;
}

export function isRuntimeComponentVisible(
    component: ScreenComponent,
    visibilityOverrides?: Record<string, boolean>,
    hiddenComponentIds?: Record<string, boolean>,
    componentMap?: Map<string, ScreenComponent>,
): boolean {
    if (!resolveSingleVisibility(component, visibilityOverrides, hiddenComponentIds)) {
        return false;
    }
    if (!component.parentContainerId || !componentMap) {
        return true;
    }
    const visited = new Set<string>([component.id]);
    let current: ScreenComponent | undefined = component;
    while (current?.parentContainerId) {
        const parentId = current.parentContainerId;
        if (visited.has(parentId)) {
            return false;
        }
        visited.add(parentId);
        const parent = componentMap.get(parentId);
        if (!parent) {
            break;
        }
        if (!resolveSingleVisibility(parent, visibilityOverrides, hiddenComponentIds)) {
            return false;
        }
        current = parent;
    }
    return true;
}

/**
 * Runtime pages place every component in an absolutely positioned box. A component hidden by its authored `visible: false`,
 * by an ancestor container, by a `toggle-visibility` override, or by its variable rule renders nothing so it never
 * mounts or swallows clicks — yet stays addressable so `show` / `toggle` actions can reveal initially hidden components.
 */
export function RuntimeVisibilityGate({
    component,
    componentMap,
    children,
}: {
    component: ScreenComponent;
    componentMap?: Map<string, ScreenComponent>;
    children: ReactNode;
}) {
    const runtime = useScreenRuntime();
    if (
        !isRuntimeComponentVisible(
            component,
            runtime.visibilityOverrides,
            runtime.hiddenComponentIds,
            componentMap,
        )
    ) {
        return null;
    }
    return resolveComponentVariableVisibility(component.config, runtime.values) ? <>{children}</> : null;
}
