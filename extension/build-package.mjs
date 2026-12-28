import { chmod, copyFile, lstat, mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const [target, output, flag] = process.argv.slice(2);
if (!["chromium", "firefox"].includes(target) || !output || (flag && flag !== "--fixture")) {
  console.error("Usage: node extension/build-package.mjs chromium|firefox <new-directory> [--fixture]");
  process.exit(2);
}

const destination = path.resolve(output);
if (destination === here || destination.startsWith(here + path.sep)) {
  throw new Error("Use a new directory outside extension/.");
}
try {
  await lstat(destination);
  throw new Error("The destination already exists. Specify a new directory.");
} catch (error) {
  if (error.code !== "ENOENT") throw error;
}

const manifest = JSON.parse(await readFile(path.join(here, "manifest.json"), "utf8"));
if (target === "firefox") {
  delete manifest.minimum_chrome_version;
  manifest.background = { scripts: ["config.js", "contract.js", "background.js"] };
  manifest.browser_specific_settings = { gecko: { id: "central-trabalho@local", strict_min_version: "128.0" } };
}
if (flag === "--fixture") {
  manifest.name += " (local test)";
  // Browser match patterns permit localhost on every port. The runtime additionally pins port and path.
  manifest.optional_host_permissions.push("http://127.0.0.1/*");
}

await mkdir(destination, { recursive: true, mode: 0o700 });
await chmod(destination, 0o700);
await writeFile(path.join(destination, "manifest.json"), JSON.stringify(manifest, null, 2) + "\n");
await writeFile(path.join(destination, "config.js"),
  `globalThis.CentralConfig = Object.freeze({ fixtureAllowed: ${flag === "--fixture"} });\n`);
for (const file of ["background.js", "content.js", "contract.js", "popup.html", "popup.css", "popup.js"]) {
  await copyFile(path.join(here, file), path.join(destination, file));
}
for (const legalFile of ["LICENSE", "NOTICE"]) {
  await copyFile(path.join(here, "..", legalFile), path.join(destination, legalFile));
}
console.log(destination);
