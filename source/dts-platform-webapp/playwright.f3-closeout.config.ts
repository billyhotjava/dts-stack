import { defineConfig } from "@playwright/test";

export default defineConfig({
	testDir: "./e2e",
	testMatch: "f3-closeout-browser.spec.ts",
	timeout: 45000,
	workers: 1,
	retries: 0,
	reporter: [["list"]],
	outputDir: "/tmp/f3-closeout-browser-components",
	use: {
		baseURL: process.env.E2E_BASE_URL ?? "http://127.0.0.1:18880",
		headless: true,
		launchOptions: {
			executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH ?? "/usr/bin/google-chrome",
			args: ["--host-resolver-rules=MAP f3-ui.test 127.0.0.1", "--no-proxy-server"],
		},
		trace: "retain-on-failure",
		screenshot: "only-on-failure",
	},
});
