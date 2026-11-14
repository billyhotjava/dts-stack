import { createRequire } from "node:module";
import { describe, expect, it } from "vitest";
import { legacyCssFallbacks } from "./legacy-css-fallbacks";

const requireFromHere = createRequire(import.meta.url);
const requireFromVite = createRequire(requireFromHere.resolve("vite"));
const postcss = requireFromVite("postcss") as typeof import("postcss");

async function runPlugin(css: string): Promise<string> {
	const result = await postcss([legacyCssFallbacks()]).process(css, { from: undefined });
	return result.css;
}

describe("legacyCssFallbacks", () => {
	it("converts oklch() to accurate sRGB values without hue distortion", async () => {
		const out = await runPlugin(":root { --color-blue-600: oklch(54.6% 0.245 262.881); }");
		expect(out).toContain("--color-blue-600: rgb(21, 93, 252);");
		expect(out).toContain("--color-blue-600: oklch(54.6% 0.245 262.881);");
	});

	it("preserves opacity in pre-@supports color-mix fallbacks for var(--opacity-*) and literal %", async () => {
		const input = `
:root { --color-blue-600: oklch(54.6% 0.245 262.881); --color-black: #000; }
.bg-black\\/50 { background-color: var(--color-black); }
@supports (color: color-mix(in lab, red, red)) {
  .bg-black\\/50 { background-color: color-mix(in oklab, var(--color-black) var(--opacity-50), transparent); }
}
.bg-blue-600\\/10 { background-color: var(--color-blue-600); }
@supports (color: color-mix(in lab, red, red)) {
  .bg-blue-600\\/10 { background-color: color-mix(in oklab, var(--color-blue-600) var(--opacity-10), transparent); }
}
.bg-primary\\/10 { background-color: rgb(var(--colors-palette-primary-defaultChannel)); }
@supports (color: color-mix(in lab, red, red)) {
  .bg-primary\\/10 { background-color: color-mix(in oklab, rgb(var(--colors-palette-primary-defaultChannel)) var(--opacity-10), transparent); }
}
.bg-muted\\/30 { background-color: var(--muted); }
@supports (color: color-mix(in lab, red, red)) {
  .bg-muted\\/30 { background-color: color-mix(in oklab, var(--muted) var(--opacity-30), transparent); }
}
`;
		const out = await runPlugin(input);
		expect(out).toContain(".bg-black\\/50 { background-color: rgba(0 0 0 / var(--opacity-50)); }");
		expect(out).toContain(".bg-blue-600\\/10 { background-color: rgba(21 93 252 / var(--opacity-10)); }");
		expect(out).toContain(".bg-primary\\/10 { background-color: rgba(var(--colors-palette-primary-defaultChannel) / var(--opacity-10)); }");
		expect(out).toContain(".bg-muted\\/30 { background-color: rgba(var(--mutedChannel) / var(--opacity-30)); }");

		const minified = `:root{--color-black:#000}.bg-black\\/50{background-color:#000}@supports (color:color-mix(in lab,red,red)){.bg-black\\/50{background-color:color-mix(in oklab,var(--color-black)var(--opacity-50),transparent)}}`;
		const minOut = await runPlugin(minified);
		expect(minOut).toContain("rgba(0 0 0 / var(--opacity-50))");
	});

	it("emits @supports not (translate: 0) transform fallbacks for translate, rotate, and static translate", async () => {
		const input = `
.translate-x-1\\/2 { --tw-translate-x: 50%; translate: var(--tw-translate-x) var(--tw-translate-y); }
.rotate-90 { rotate: 90deg; }
.react-flow__resize-control.handle { translate: -50% -50%; }
`;
		const out = await runPlugin(input);
		expect(out).toContain("@supports not (translate: 0)");
		expect(out).toContain("transform: translate(var(--tw-translate-x, 0), var(--tw-translate-y, 0)) rotate(var(--tw-rotate, 0deg)) scale(var(--tw-scale-x, 1), var(--tw-scale-y, 1))");
		expect(out).toContain("--tw-rotate: 90deg");
		expect(out).toContain("transform: translate(-50%, -50%)");
	});

	it("strips `in oklab` gradient interpolation for Chrome 95 while preserving @supports", async () => {
		const input = `.bg-gradient-to-br { --tw-gradient-position: to bottom right in oklab; background-image: linear-gradient(var(--tw-gradient-stops)); }`;
		const out = await runPlugin(input);
		expect(out).toContain("--tw-gradient-position: to bottom right;");
		expect(out).toContain("@supports (background-image: linear-gradient(to right in oklab, red, blue))");
		expect(out).toContain("--tw-gradient-position: to bottom right in oklab;");
	});
});
