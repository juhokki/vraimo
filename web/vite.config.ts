import fs from "node:fs";
import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

function apiPort(): number {
  try {
    return JSON.parse(fs.readFileSync(new URL("../config.json", import.meta.url), "utf8")).port ?? 8080;
  } catch {
    return 8080;
  }
}

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      "/api": `http://localhost:${apiPort()}`,
    },
  },
});
