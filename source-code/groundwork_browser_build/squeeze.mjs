// What a release asks of a JavaScript runtime (Node or Bun, groundwork-browser-build.squeeze): one request, JSON on
// standard input, {minify: {program, target, files}} or {compress: {level, files}}. A failure is said on standard error,
// and the exit code is 1.
import { createRequire } from 'node:module';
import { promises as fs, readFileSync } from 'node:fs';
import { promisify } from 'node:util';
import zlib from 'node:zlib';

const { minify, compress } = JSON.parse(readFileSync(0, 'utf8'));

// Every module is a classic script sharing its top-level names with the others: module false and toplevel false keep them.
async function minifyScripts({ program, target, files }) {
  const oxc = createRequire(import.meta.url)(program);
  for (const file of files) {
    const { code, errors } = oxc.minifySync(file, await fs.readFile(file, 'utf8'), {
      module: false, compress: { target }, mangle: { toplevel: false }, codegen: { legalComments: 'inline' },
    });
    const failed = errors.filter((e) => e.severity === 'Error');
    if (failed.length) throw new Error(`${file}: ${failed.map((e) => e.codeframe ?? e.message).join('; ')}`);
    await fs.writeFile(file, code);
  }
}

// A file that wouldn't get smaller has no copy: it goes out as it is.
async function compressFiles({ level, files }) {
  const brotli = promisify(zlib.brotliCompress);
  await Promise.all(files.map(async (file) => {
    const bytes = await fs.readFile(file);
    const packed = await brotli(bytes, { params: {
      [zlib.constants.BROTLI_PARAM_QUALITY]: level, [zlib.constants.BROTLI_PARAM_SIZE_HINT]: bytes.length } });
    if (packed.length < bytes.length) await fs.writeFile(`${file}.br`, packed);
    else await fs.rm(`${file}.br`, { force: true });
  }));
}

try {
  if (minify) await minifyScripts(minify);
  if (compress) await compressFiles(compress);
} catch (e) {
  console.error(e.message);
  process.exit(1);
}
