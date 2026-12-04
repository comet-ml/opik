import { spawn } from "node:child_process";
import { watch } from "node:fs";

const BUILD =
  "tsup --no-clean && tsc -p tsconfig.build.json && cp src/styles.css dist/styles.css && npm run emit";

let running = false;
let queued = false;
let timer: ReturnType<typeof setTimeout> | undefined;

const build = (): void => {
  if (running) {
    queued = true;
    return;
  }
  running = true;
  spawn(BUILD, { shell: true, stdio: "inherit" }).on("exit", () => {
    running = false;
    if (queued) {
      queued = false;
      build();
    }
  });
};

for (const dir of ["src", "libraries"]) {
  watch(dir, { recursive: true }, () => {
    clearTimeout(timer);
    timer = setTimeout(build, 100);
  });
}
build();
