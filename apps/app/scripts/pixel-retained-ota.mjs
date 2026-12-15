// spec/release/os.md, "A private bridge qualifies only the retained v1508 to public v1532 installation"; spec/release/os.md, "Story: Sign a preserving OS update"
import { basename, dirname, join } from "node:path";
import process from "node:process";

const args = process.argv.slice(2);
const root = dirname(import.meta.dirname);
const work = dirname(root);
const scratch = process.cwd();
const [pathFlag, tools, keyFlag, key, incremental, from, to, out] = args;
const previous = (file) => /^previous-([a-f0-9]{64})\.zip$/.exec(basename(file))?.[1];
if (args.length !== 8 || pathFlag !== "-p" || tools !== root || keyFlag !== "-k" || incremental !== "-i" ||
    !/^\/dev\/shm\/alpha-os-ota-[a-f0-9]{16}\/releasekey$/.test(key) ||
    dirname(scratch) !== work || !basename(scratch).startsWith(".retained-ota-")) process.exit(64);

const source = previous(from);
const target = previous(to);
if (!source || !target || source === target ||
    from !== join(work, `previous-${source}.zip`) || to !== join(work, `previous-${target}.zip`) ||
    out !== join(scratch, "package", `incremental-${source}-${target}.zip`)) process.exit(64);

const binary = join(root, "bin", "ota_from_target_files");
process.execve(binary, [binary, "-p", root, "-k", key, "--enable_fec_computation", "-i", from, to, out], {
  PATH: join(root, "bin") + ":/usr/bin:/bin", HOME: scratch, TMPDIR: "/tmp", LANG: "C.UTF-8",
});
