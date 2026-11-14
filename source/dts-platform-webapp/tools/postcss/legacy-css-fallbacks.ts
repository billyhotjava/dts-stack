import type { Declaration, PluginCreator, Rule } from "postcss";

const OKLCH_GLOBAL_RE =
	/oklch\(\s*([\d.]+%?)\s+([\d.]+%?)\s+([\d.]+(?:deg|rad|grad|turn)?)\s*(?:\/\s*([\d.]+%?))?\s*\)/gi;

const COLOR_MIX_WITH_TRANSPARENT =
	/^color-mix\(\s*in\s+[^,]+,\s*(.+?)(?:\s+|(?<=\)))(var\(--opacity-[^)]+\)|\d+(?:\.\d+)?%)\s*,\s*transparent\s*\)$/i;

const GRADIENT_INTERP_RE = /\s+in\s+(?:oklab|oklch|srgb|hsl|lab|lch)\b/gi;

const hasLegacyViewportUnit = (value: string) => /\b\d*\.?\d+(?:s|d|l)vh\b/.test(value);
const replaceLegacyViewportUnit = (value: string) => value.replace(/\b(\d*\.?\d+)(?:s|d|l)vh\b/g, "$1vh");

const THEME_CHANNEL_MAP: Record<string, string> = {
	"var(--background)": "--backgroundChannel",
	"var(--card)": "--cardChannel",
	"var(--muted)": "--mutedChannel",
	"var(--accent)": "--accentChannel",
	"var(--secondary)": "--secondaryChannel",
	"var(--destructive)": "--destructiveChannel",
	"var(--ring)": "--ringChannel",
	"var(--muted-foreground)": "--muted-foregroundChannel",
	"var(--sidebar-foreground)": "--sidebar-foregroundChannel",
};

const clamp01 = (v: number) => Math.max(0, Math.min(1, v));

function parseOklchToRgb(
	rawL: string,
	rawC: string,
	rawH: string,
	rawAlpha?: string,
): { r: number; g: number; b: number; alpha: number } {
	let L = Number.parseFloat(rawL);
	if (rawL.endsWith("%")) L /= 100;

	let C = Number.parseFloat(rawC);
	if (rawC.endsWith("%")) C = (C / 100) * 0.4;

	let H = Number.parseFloat(rawH);
	if (rawH.endsWith("rad")) H *= 180 / Math.PI;
	else if (rawH.endsWith("grad")) H *= 0.9;
	else if (rawH.endsWith("turn")) H *= 360;

	const hRad = (H * Math.PI) / 180;
	const a = C * Math.cos(hRad);
	const b = C * Math.sin(hRad);

	// OKLab -> LMS -> linear sRGB (Björn Ottosson exact matrices)
	const l_ = L + 0.3963377774 * a + 0.2158037573 * b;
	const m_ = L - 0.1055613458 * a - 0.0638541728 * b;
	const s_ = L - 0.0894841775 * a - 1.291485548 * b;

	const l = l_ * l_ * l_;
	const m = m_ * m_ * m_;
	const s = s_ * s_ * s_;

	const rl = +4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s;
	const gl = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s;
	const bl = -0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s;

	const encode = (x: number) => {
		const c = clamp01(x);
		const srgb = c <= 0.0031308 ? 12.92 * c : 1.055 * c ** (1 / 2.4) - 0.055;
		return Math.round(clamp01(srgb) * 255);
	};

	let alpha = 1;
	if (rawAlpha !== undefined) {
		alpha = Number.parseFloat(rawAlpha);
		if (rawAlpha.endsWith("%")) alpha /= 100;
	}

	return { r: encode(rl), g: encode(gl), b: encode(bl), alpha: clamp01(alpha) };
}

function oklchToSrgbFallback(value: string): string | null {
	if (!/oklch\s*\(/i.test(value)) return null;
	let changed = false;
	const replaced = value.replace(
		OKLCH_GLOBAL_RE,
		(_match, rawL: string, rawC: string, rawH: string, rawAlpha?: string) => {
			changed = true;
			const { r, g, b, alpha } = parseOklchToRgb(rawL, rawC, rawH, rawAlpha);
			if (alpha < 1) {
				const a = Math.round(alpha * 1000) / 1000;
				return `rgba(${r}, ${g}, ${b}, ${a})`;
			}
			return `rgb(${r}, ${g}, ${b})`;
		},
	);
	return changed ? replaced : null;
}

function parseHexToChannel(hex: string): string | null {
	const raw = hex.trim().replace(/^#/, "");
	if (/^[0-9a-f]{3}$/i.test(raw)) {
		const r = Number.parseInt(raw[0] + raw[0], 16);
		const g = Number.parseInt(raw[1] + raw[1], 16);
		const b = Number.parseInt(raw[2] + raw[2], 16);
		return `${r} ${g} ${b}`;
	}
	if (/^[0-9a-f]{6}$/i.test(raw)) {
		const r = Number.parseInt(raw.slice(0, 2), 16);
		const g = Number.parseInt(raw.slice(2, 4), 16);
		const b = Number.parseInt(raw.slice(4, 6), 16);
		return `${r} ${g} ${b}`;
	}
	return null;
}

function parseColorExprToChannel(expr: string, colorRgbMap: Map<string, string>): string | null {
	const trimmed = expr.trim();
	if (trimmed.startsWith("#")) return parseHexToChannel(trimmed);
	const rgbMatch = trimmed.match(/^rgb\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*\)$/i);
	if (rgbMatch) return `${rgbMatch[1]} ${rgbMatch[2]} ${rgbMatch[3]}`;
	const oklchMatch = trimmed.match(
		/^oklch\(\s*([\d.]+%?)\s+([\d.]+%?)\s+([\d.]+(?:deg|rad|grad|turn)?)\s*\)$/i,
	);
	if (oklchMatch) {
		const { r, g, b } = parseOklchToRgb(oklchMatch[1], oklchMatch[2], oklchMatch[3]);
		return `${r} ${g} ${b}`;
	}
	const varMatch = trimmed.match(/^var\((--color-[a-z0-9-]+)\)$/i);
	if (varMatch) return colorRgbMap.get(varMatch[1]) ?? null;
	return null;
}

function toColorMixFallback(value: string, colorRgbMap: Map<string, string>): string | null {
	const match = value.trim().match(COLOR_MIX_WITH_TRANSPARENT);
	if (!match) return null;

	const colorExpr = match[1].trim();
	const opacityExpr = match[2].trim();

	// 1. rgb(var(--...-Channel))
	const channelMatch = colorExpr.match(/^rgb\(\s*(var\(--[a-z0-9-]+Channel\))\s*\)$/i);
	if (channelMatch) {
		return `rgba(${channelMatch[1]} / ${opacityExpr})`;
	}

	// 2. var(--color-...) / #hex / rgb(...)
	const staticChannel = parseColorExprToChannel(colorExpr, colorRgbMap);
	if (staticChannel) {
		return `rgba(${staticChannel} / ${opacityExpr})`;
	}

	// 3. Theme semantic vars with companion channel tokens in global.css
	const themeChannel = THEME_CHANNEL_MAP[colorExpr];
	if (themeChannel) {
		return `rgba(var(${themeChannel}) / ${opacityExpr})`;
	}

	// 4. --border / --input already carry alpha; currentcolor cannot take alpha without color-mix
	if (colorExpr === "var(--border)" || colorExpr === "var(--input)") {
		return colorExpr;
	}
	if (/^currentcolor$/i.test(colorExpr)) {
		return "currentColor";
	}

	return colorExpr;
}

function splitCssArgs(value: string): string[] {
	const parts: string[] = [];
	let current = "";
	let depth = 0;
	for (const ch of value.trim()) {
		if (ch === "(") depth += 1;
		else if (ch === ")") depth = Math.max(0, depth - 1);
		if (/\s/.test(ch) && depth === 0) {
			if (current) {
				parts.push(current);
				current = "";
			}
		} else {
			current += ch;
		}
	}
	if (current) parts.push(current);
	return parts;
}

function prependFallbackDecl(decl: Declaration, fallbackValue: string) {
	const prev = decl.prev();
	if (
		prev?.type === "decl" &&
		prev.prop === decl.prop &&
		prev.value === fallbackValue &&
		prev.important === decl.important
	) {
		return;
	}
	decl.cloneBefore({ value: fallbackValue });
}

/**
 * Chrome 95+ compatibility PostCSS pass (enabled when LEGACY_BROWSER_BUILD=1):
 * 1. Exact OKLCH -> sRGB fallback (`rgb(...)` / `rgba(...)`).
 * 2. Alpha-preserving `color-mix(in oklab, ...)` fallback (fixes opaque `#000`/`#fff`
 *    pre-`@supports` rules emitted by Tailwind v4 when `opacity` uses CSS variables).
 * 3. `translate:` / `rotate:` / `scale:` -> `transform:` inside `@supports not (translate: 0)`.
 * 4. Gradient `in oklab` / `in oklch` interpolation -> stripped fallback + `@supports`.
 * 5. `svh` / `dvh` / `lvh` -> `vh` fallback.
 */
export const legacyCssFallbacks: PluginCreator<void> = () => ({
	postcssPlugin: "legacy-css-fallbacks",
	Once(root, { AtRule, Declaration: DeclarationCtor, Rule: RuleCtor }) {
		// Pass 1: Collect sRGB RGB triplets for all `--color-*` tokens in the stylesheet.
		const colorRgbMap = new Map<string, string>([
			["--color-white", "255 255 255"],
			["--color-black", "0 0 0"],
		]);
		root.walkDecls((decl) => {
			if (!decl.prop.startsWith("--color-")) return;
			const channel = parseColorExprToChannel(decl.value, colorRgbMap);
			if (channel) {
				colorRgbMap.set(decl.prop, channel);
			}
		});

		// Pass 2: Handle oklch(), color-mix(), and viewport units.
		root.walkDecls((decl) => {
			const oklchFallback = oklchToSrgbFallback(decl.value);
			if (oklchFallback && oklchFallback !== decl.value) {
				prependFallbackDecl(decl, oklchFallback);
			}

			const mixFallback = toColorMixFallback(decl.value, colorRgbMap);
			if (mixFallback && mixFallback !== decl.value) {
				const directParent = decl.parent;
				const grandParent = directParent?.parent;
				if (
					directParent?.type === "atrule" &&
					directParent.name === "supports" &&
					directParent.params.includes("color-mix") &&
					grandParent?.type === "rule"
				) {
					// Nested @supports inside a rule (standard Tailwind v4 PostCSS AST before lightningcss flattening)
					let updatedDirect = false;
					for (const node of grandParent.nodes) {
						if (node.type === "decl" && node.prop === decl.prop) {
							node.value = mixFallback;
							updatedDirect = true;
						}
					}
					if (!updatedDirect) {
						directParent.cloneBefore(
							new DeclarationCtor({ prop: decl.prop, value: mixFallback, important: decl.important }),
						);
					}
				} else if (
					directParent?.type === "rule" &&
					grandParent?.type === "atrule" &&
					grandParent.name === "supports" &&
					grandParent.params.includes("color-mix")
				) {
					// Flattened @supports sibling rule
					let updatedSibling = false;
					let prev = grandParent.prev();
					while (prev) {
						if (prev.type === "rule" && prev.selector === directParent.selector) {
							prev.walkDecls(decl.prop, (siblingDecl) => {
								siblingDecl.value = mixFallback;
								updatedSibling = true;
							});
							if (updatedSibling) break;
						}
						if (prev.type === "rule" && prev.selector !== directParent.selector) break;
						prev = prev.prev();
					}
					if (!updatedSibling) {
						const fallbackRule = new RuleCtor({ selector: directParent.selector });
						fallbackRule.append(
							new DeclarationCtor({ prop: decl.prop, value: mixFallback, important: decl.important }),
						);
						grandParent.parent?.insertBefore(grandParent, fallbackRule);
					}
				} else {
					prependFallbackDecl(decl, mixFallback);
				}
			}

			if (hasLegacyViewportUnit(decl.value)) {
				const viewportFallback = replaceLegacyViewportUnit(decl.value);
				if (viewportFallback !== decl.value) {
					prependFallbackDecl(decl, viewportFallback);
				}
			}
		});

		// Pass 3: Individual transform properties (`translate`, `rotate`, `scale`) and gradient `in oklab`.
		const rulesToProcess: Rule[] = [];
		root.walkRules((rule) => {
			rulesToProcess.push(rule);
		});

		for (const rule of rulesToProcess) {
			const parent = rule.parent;
			const insideSupportsNotTranslate =
				parent?.type === "atrule" && parent.name === "supports" && parent.params.includes("translate");

			// 3a. Gradient `in oklab` / `in oklch` interpolation fallback
			if (parent?.type !== "atrule" || parent.name !== "supports") {
				const gradientDecls: Array<{ decl: Declaration; orig: string; clean: string }> = [];
				rule.walkDecls((decl) => {
					if (
						(decl.prop === "--tw-gradient-position" || decl.prop === "background-image" || decl.prop === "background") &&
						GRADIENT_INTERP_RE.test(decl.value)
					) {
						GRADIENT_INTERP_RE.lastIndex = 0;
						const clean = decl.value.replace(GRADIENT_INTERP_RE, "");
						if (clean !== decl.value) {
							gradientDecls.push({ decl, orig: decl.value, clean });
						}
					}
				});
				if (gradientDecls.length > 0 && parent) {
					const supportsRule = new AtRule({
						name: "supports",
						params: "(background-image: linear-gradient(to right in oklab, red, blue))",
					});
					const modernRule = new RuleCtor({ selector: rule.selector });
					for (const item of gradientDecls) {
						modernRule.append(
							new DeclarationCtor({ prop: item.decl.prop, value: item.orig, important: item.decl.important }),
						);
						item.decl.value = item.clean;
					}
					supportsRule.append(modernRule);
					parent.insertAfter(rule, supportsRule);
				}
			}

			// 3b. Individual `translate`, `rotate`, `scale` properties -> `@supports not (translate: 0)`
			if (insideSupportsNotTranslate || !parent) continue;
			let hasTransform = false;
			let translateDecl: Declaration | null = null;
			let rotateDecl: Declaration | null = null;
			let scaleDecl: Declaration | null = null;

			rule.walkDecls((decl) => {
				if (decl.prop === "transform") hasTransform = true;
				else if (decl.prop === "translate") translateDecl = decl;
				else if (decl.prop === "rotate") rotateDecl = decl;
				else if (decl.prop === "scale") scaleDecl = decl;
			});

			if (hasTransform || (!translateDecl && !rotateDecl && !scaleDecl)) continue;

			const hasStaticTranslate = Boolean(translateDecl && !translateDecl.value.includes("--tw-translate"));
			const isTailwindTransform = !hasStaticTranslate;

			const fallbackRule = new RuleCtor({ selector: rule.selector });
			if (isTailwindTransform) {
				let rotateExpr = "var(--tw-rotate, 0deg)";
				let scaleExpr = "scale(var(--tw-scale-x, 1), var(--tw-scale-y, 1))";
				if (rotateDecl) {
					fallbackRule.append(new DeclarationCtor({ prop: "--tw-rotate", value: rotateDecl.value }));
					rotateExpr = rotateDecl.value;
				}
				if (scaleDecl) {
					const args = splitCssArgs(scaleDecl.value);
					const sx = args[0] || "1";
					const sy = args[1] || sx;
					fallbackRule.append(new DeclarationCtor({ prop: "--tw-scale-x", value: sx }));
					fallbackRule.append(new DeclarationCtor({ prop: "--tw-scale-y", value: sy }));
					scaleExpr = `scale(${sx}, ${sy})`;
				}
				const important = Boolean(translateDecl?.important || rotateDecl?.important || scaleDecl?.important);
				fallbackRule.append(
					new DeclarationCtor({
						prop: "transform",
						value: `translate(var(--tw-translate-x, 0), var(--tw-translate-y, 0)) rotate(${rotateExpr}) ${scaleExpr}`,
						important,
					}),
				);
			} else {
				const parts: string[] = [];
				if (translateDecl) {
					const args = splitCssArgs(translateDecl.value);
					if (args.length === 1) parts.push(`translateX(${args[0]})`);
					else if (args.length >= 2) parts.push(`translate(${args[0]}, ${args[1]})`);
				}
				if (rotateDecl) {
					parts.push(`rotate(${rotateDecl.value})`);
				}
				if (scaleDecl) {
					const args = splitCssArgs(scaleDecl.value);
					if (args.length === 1) parts.push(`scale(${args[0]})`);
					else if (args.length >= 2) parts.push(`scale(${args[0]}, ${args[1]})`);
				}
				if (parts.length > 0) {
					const important = Boolean(translateDecl?.important || rotateDecl?.important || scaleDecl?.important);
					fallbackRule.append(new DeclarationCtor({ prop: "transform", value: parts.join(" "), important }));
				}
			}

			if (fallbackRule.nodes.length > 0) {
				const supportsAtRule = new AtRule({ name: "supports", params: "not (translate: 0)" });
				supportsAtRule.append(fallbackRule);
				parent.insertAfter(rule, supportsAtRule);
			}
		}
	},
});

legacyCssFallbacks.postcss = true;
