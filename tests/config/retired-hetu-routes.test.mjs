import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';

// S10DC-155: the Hetu upstream and the file-provider `hetu` service were retired in
// Sprint-78/F4; Docker-label routers must not keep pointing at the missing service.
const composeFiles = ['docker-compose-app.yml', 'docker-compose.dev.yml', 'docker-compose.legacy.yml'];

for (const file of composeFiles) {
    test(`${file} declares no routers or middlewares for the retired Hetu upstream`, () => {
        const content = readFileSync(new URL(`../../${file}`, import.meta.url), 'utf8');

        assert.doesNotMatch(content, /hetu@file/);
        assert.doesNotMatch(content, /traefik\.http\.(routers|middlewares)\.hetu-/);
        assert.doesNotMatch(content, /hetu\.upstream:/);
    });
}

test('the dynamic file provider still defines no hetu service', () => {
    const content = readFileSync(new URL('../../services/dts-proxy/dynamic/traefik-dynamic.yml', import.meta.url), 'utf8');
    assert.doesNotMatch(content, /^\s{4}hetu:/m);
});
