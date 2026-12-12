export interface ResizeBox {
    x: number;
    y: number;
    width: number;
    height: number;
}

export function isAspectRatioLocked(config: Record<string, unknown> | undefined): boolean {
    return config?.lockAspectRatio === true;
}

/**
 * Keep the start box's width/height ratio while resizing from a handle.
 * Corner handles follow whichever side moved more (relative to its size); the
 * edge opposite to a west/north handle stays put.
 */
export function keepAspectRatio(start: ResizeBox, next: ResizeBox, direction: string, minSize: number): ResizeBox {
    if (start.width <= 0 || start.height <= 0) return next;
    const ratio = start.width / start.height;
    const horizontal = direction.includes('e') || direction.includes('w');
    const vertical = direction.includes('n') || direction.includes('s');
    const widthDriven = horizontal && (!vertical
        || Math.abs(next.width - start.width) / start.width >= Math.abs(next.height - start.height) / start.height);
    let width = widthDriven ? next.width : next.height * ratio;
    let height = widthDriven ? next.width / ratio : next.height;
    if (width < minSize || height < minSize) {
        const grow = Math.max(minSize / width, minSize / height);
        width *= grow;
        height *= grow;
    }
    width = Math.round(width);
    height = Math.round(height);
    return {
        width,
        height,
        x: direction.includes('w') ? start.x + start.width - width : start.x,
        y: direction.includes('n') ? start.y + start.height - height : start.y,
    };
}
