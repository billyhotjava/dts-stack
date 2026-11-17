import { defineConfig } from "@playwright/test";
export default defineConfig({
    testDir: "./e2e", testMatch: "department-dimension.mock.spec.ts", timeout: 45000, workers: 1, retries: 0,
    reporter: [["list"]], outputDir: "/tmp/t06-department-dimension-browser",
    use: {baseURL:"http://127.0.0.1:4186",headless:true,
        launchOptions:{executablePath:process.env.PLAYWRIGHT_EXECUTABLE_PATH,args:["--no-sandbox","--disable-dev-shm-usage"]},
        screenshot:"only-on-failure",trace:"retain-on-failure"},
    webServer:{command:"pnpm exec vite preview --host 127.0.0.1 --port 4186 --strictPort",url:"http://127.0.0.1:4186",reuseExistingServer:false,timeout:30000},
});
