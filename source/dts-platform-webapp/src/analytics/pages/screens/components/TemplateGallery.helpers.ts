export function extractTemplateV2Spec(rawPayload: Record<string, unknown>): Record<string, unknown> | undefined {
    const rawTemplate = (rawPayload.template && typeof rawPayload.template === 'object' && !Array.isArray(rawPayload.template)
        ? rawPayload.template
        : rawPayload) as Record<string, unknown>;
    const rawConfig = (rawTemplate.config && typeof rawTemplate.config === 'object' && !Array.isArray(rawTemplate.config)
        ? rawTemplate.config
        : rawPayload.config && typeof rawPayload.config === 'object' && !Array.isArray(rawPayload.config)
            ? rawPayload.config
            : rawPayload) as Record<string, unknown>;
    const candidate = rawConfig.v2Spec ?? rawTemplate.v2Spec ?? rawPayload.v2Spec;
    if (candidate && typeof candidate === 'object' && !Array.isArray(candidate)) {
        return candidate as Record<string, unknown>;
    }
    return undefined;
}

export function parseRuntimeTargetsInput(input: string): Array<Record<string, unknown>> {
    const text = String(input || '').trim();
    if (!text) return [];
    const rows = text
        .split('\n')
        .map((line) => line.trim())
        .filter((line) => line.length > 0 && !line.startsWith('#'));
    const targets: Array<Record<string, unknown>> = [];
    for (const row of rows) {
        const rawParts = row.split(',');
        const head = rawParts.slice(0, 7).map((item) => item.trim());
        const tail = rawParts.slice(7).join(',').trim();
        const [id, protocol, host, portText, pathOrEmpty, requiredText, expectedStatus] = head;
        const expectedBodyContains = tail || undefined;
        const port = Number(portText || '');
        if (!host || !Number.isFinite(port) || port <= 0) {
            continue;
        }
        const required = requiredText ? !['false', '0', 'no', 'n'].includes(requiredText.toLowerCase()) : true;
        const item: Record<string, unknown> = {
            id: id || undefined,
            protocol: protocol || 'tcp',
            host,
            port,
            required,
        };
        if (pathOrEmpty) {
            item.path = pathOrEmpty;
        }
        if (expectedStatus) {
            item.expectedStatus = expectedStatus;
        }
        if (expectedBodyContains) {
            item.expectedBodyContains = expectedBodyContains;
        }
        targets.push(item);
    }
    return targets;
}
