import assert from "node:assert/strict";
import test from "node:test";
import { renderToStaticMarkup } from "react-dom/server";
import { type BasicRendererProps, renderBasic } from "./renderers/BasicRenderer";
import { prepareH5SrcDoc } from "./renderers/h5SrcDoc";
import { getThemeTokens } from "./screenThemes";
import type { ScreenComponent } from "./types";

function renderIframe(c: Record<string, unknown>): string {
	const props: BasicRendererProps = {
		c,
		t: getThemeTokens("enterprise-light"),
		component: { id: "h5-page", type: "iframe", config: c } as ScreenComponent,
		runtime: { values: {}, setVariable: () => {} },
		currentTime: new Date(0),
		carouselItems: [],
		carouselIndex: 0,
		setCarouselIndex: () => {},
		setCarouselPaused: () => {},
		tabOptions: [],
		tabRuntimeValue: "",
		tabDefaultValue: "",
		tabVariableKey: "",
	};
	return renderToStaticMarkup(renderBasic("iframe", props));
}

test("iframe with embedded H5 html renders srcdoc in a script-only sandbox with anchor fix", () => {
	const markup = renderIframe({ html: "<p>驾驶舱</p>", src: "https://example.com/ignored" });

	assert.match(markup, /srcDoc="&lt;p&gt;驾驶舱&lt;\/p&gt;&lt;script&gt;.*__dtsSrcdocAnchorFix.*&lt;\/script&gt;"/i);
	assert.match(markup, /sandbox="allow-scripts"/);
	assert.doesNotMatch(markup, /allow-same-origin/);
	assert.doesNotMatch(markup, /example\.com/);
});

test("prepareH5SrcDoc injects anchor shim before closing body without breaking doctype and stays idempotent", () => {
	const doc = '<!DOCTYPE html><html><body><a href="#s2">Go</a><section id="s2">S2</section></body></html>';
	const once = prepareH5SrcDoc(doc);

	assert.ok(once.startsWith("<!DOCTYPE html>"));
	assert.match(once, /__dtsSrcdocAnchorFix[\s\S]*<\/body><\/html>$/);
	assert.equal(prepareH5SrcDoc(once), once);

	const noBody = '<html><a href="#top">Top</a></html>';
	assert.match(prepareH5SrcDoc(noBody), /__dtsSrcdocAnchorFix[\s\S]*<\/html>$/);
});

test("iframe without embedded html keeps the url mode", () => {
	const markup = renderIframe({ src: "/h5/pm-home.html" });

	assert.match(markup, /src="\/h5\/pm-home\.html"/);
	assert.match(markup, /allow-scripts allow-same-origin/);
});
