import { addCollection, addIcon } from "@iconify/react/offline";
import { parseSVGContent } from "@iconify/utils/lib/svg/parse";
import bundledIcons from "./bundled-icons.json";

interface IconifyIcon {
	body: string;
	width: number;
	height: number;
}

interface ParsedSVG {
	body: string;
	attribs?: {
		width?: string;
		height?: string;
		viewBox?: string;
	};
}

// Cache for icon collection
let iconCollection: Record<string, IconifyIcon> | null = null;
const registeredIconNames = new Set(Object.keys(bundledIcons));

/** Keep unknown menu metadata visible without requesting icons from the internet. */
export function resolveRegisteredIcon(name: string): string {
	return registeredIconNames.has(name) ? name : "local:ic-menu";
}

/**
 * Auto import all SVG files to Iconify local collection
 *
 * @example
 * ├── src
 * │   ├── assets
 * │   │   └── icons
 * │   │       └── icon-name.svg
 *
 * @usage
 * import { Icon } from "@/components/icon";
 * <Icon icon="local:icon-name" />
 */

export default async function registerLocalIcons() {
	// If icons are already registered, return early
	if (iconCollection) {
		return;
	}

	const svgModules = import.meta.glob("../../assets/icons/*.svg", {
		query: "?raw",
		eager: true,
		import: "default",
	});
	const icons: Record<string, IconifyIcon> = {};

	for (const [path, svgContent] of Object.entries(svgModules)) {
		try {
			const iconName = path.split("/").pop()?.replace(".svg", "");

			if (iconName) {
				// Parse SVG content
				const parsedSVG = parseSVGContent(svgContent as string) as ParsedSVG;
				if (!parsedSVG) {
					console.warn(`Failed to parse SVG: ${iconName}`);
					continue;
				}

				// Ensure body is valid content
				if (!parsedSVG.body) {
					console.warn(`Failed to get SVG body for ${iconName}`);
					continue;
				}

				// Get SVG width and height
				let width = 24;
				let height = 24;

				// Extract dimensions from viewBox or width/height attributes
				if (parsedSVG.attribs?.viewBox) {
					const viewBox = parsedSVG.attribs.viewBox.split(" ");
					if (viewBox.length === 4) {
						width = Number.parseInt(viewBox[2], 10);
						height = Number.parseInt(viewBox[3], 10);
					}
				}

				// Add icon to collection
				icons[iconName] = {
					body: parsedSVG.body,
					width,
					height,
				};
			}
		} catch (error) {
			console.error("Error processing SVG:", error);
		}
	}

	// Register the vendored third-party subset in the same offline store.
	for (const [name, icon] of Object.entries(bundledIcons)) {
		addIcon(name, icon);
	}

	for (const name of Object.keys(icons)) {
		registeredIconNames.add(`local:${name}`);
	}

	// Cache the icon collection
	iconCollection = icons;

	// Add the entire collection at once
	addCollection({
		prefix: "local",
		icons,
		width: 24,
		height: 24,
	});
}
