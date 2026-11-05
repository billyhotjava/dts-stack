import assert from 'node:assert/strict';
import test from 'node:test';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { NumberCardBasic, StatCardBasic } from './renderers/basic/ResponsiveText';
import { getThemeTokens } from './screenThemes';

test('StatCardBasic renders prefix and suffix around the metric value', () => {
    const html = renderToStaticMarkup(
        <StatCardBasic
            c={{
                title: '预算执行',
                value: '91.2',
                prefix: '¥',
                suffix: '万',
                trend: 'up',
                trendValue: '+3.1%',
            }}
            t={getThemeTokens('enterprise-light')}
        />,
    );

    assert.match(html, /预算执行/);
    assert.match(html, /¥/);
    assert.match(html, /91\.2/);
    assert.match(html, /万/);
});

test('S10DC-216: indicator values default to 30px and keep a configured fixed size', () => {
    const t = getThemeTokens('enterprise-light');
    const valueSizes = (html: string) => [...html.matchAll(/font-size:(\d+)px/g)].map((m) => Number(m[1]));
    assert.ok(valueSizes(renderToStaticMarkup(<NumberCardBasic c={{ title: '合同额', value: 12 }} t={t} />)).includes(30));
    assert.ok(valueSizes(renderToStaticMarkup(<StatCardBasic c={{ title: '合同额', value: '12' }} t={t} />)).includes(30));
    const fixed = valueSizes(
        renderToStaticMarkup(<StatCardBasic c={{ title: '合同额', value: '12', valueFontSize: 44, titleFontSize: 17 }} t={t} />),
    );
    assert.ok(fixed.includes(44));
    assert.ok(fixed.includes(17));
    assert.ok(!fixed.includes(30));
});
