import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import test from "node:test";

const repoFile = (path: string) => new URL(`../../../../../../${path}`, import.meta.url);
const read = (path: string) => readFileSync(repoFile(path), "utf8");

const APP_COMPOSE = read("docker-compose-app.yml");
const LEGACY_COMPOSE = read("docker-compose.legacy.yml");
const INIT_SH = read("init.sh");
const BUILD_SH = read("builds/dts-build.sh");
const IMGVERSION = read("imgversion.conf");
const IMGVERSION_SOURCE = read("imgversion.dts-source.conf");
const ROOT_POM = read("source/pom.xml");
const PLATFORM_APPLICATION_YML = read("source/dts-platform/src/main/resources/config/application.yml");

const METRICS_DEPLOY_KEYS =
	/IMAGE_DTS_METRICS|PG_DB_METRICS|PG_USER_METRICS|PG_PWD_METRICS|DTS_INBOUND_FROM_METRICS|DTS_METRICS_TO_PLATFORM|DTS_METRICS_API_BASE_PATH|DTS_METRICS_SERVICE_NAME|DTS_LEGACY_METRICS_ENABLED/;

for (const [name, compose] of [
	["app", APP_COMPOSE],
	["legacy", LEGACY_COMPOSE],
] as const) {
	test(`${name} compose no longer starts, routes or configures dts-metrics`, () => {
		assert.doesNotMatch(compose, /^\s{2}dts-metrics:/m);
		assert.doesNotMatch(compose, /dts-metrics-api|dts-metrics-ui/);
		assert.doesNotMatch(compose, METRICS_DEPLOY_KEYS);
		// Old /metrics bookmarks must reach platform-webapp, which redirects them in-app.
		assert.doesNotMatch(compose, /!PathPrefix\(`\/metrics`\)/);
	});
}

test("init no longer generates or writes dts-metrics configuration", () => {
	assert.doesNotMatch(INIT_SH, METRICS_DEPLOY_KEYS);
	assert.doesNotMatch(INIT_SH, /logs\/dts-metrics/);
});

test("image version files do not declare a dts-metrics image", () => {
	// imgversion.conf is frozen; historical comments may remain, but no active declaration.
	assert.doesNotMatch(IMGVERSION, /^\s*IMAGE_DTS_METRICS=/m);
	assert.doesNotMatch(IMGVERSION_SOURCE, /^\s*IMAGE_DTS_METRICS=/m);
});

test("build no longer compiles, images or packages dts-metrics", () => {
	assert.doesNotMatch(BUILD_SH, /dts-metrics|build_metrics_webapp|IMAGE_DTS_METRICS/);
	assert.doesNotMatch(ROOT_POM, /<module>dts-metrics<\/module>/);
	for (const path of ["source/dts-metrics", "source/dts-metrics-webapp", "builds/dts-metrics"]) {
		assert.equal(existsSync(repoFile(`${path}/pom.xml`)) || existsSync(repoFile(`${path}/package.json`)) || existsSync(repoFile(`${path}/Dockerfile`)), false, path);
	}
});

test("platform no longer trusts a dts-metrics service identity", () => {
	assert.doesNotMatch(PLATFORM_APPLICATION_YML, /^\s+dts-metrics:/m);
	assert.doesNotMatch(PLATFORM_APPLICATION_YML, /DTS_INBOUND_FROM_METRICS/);
});
