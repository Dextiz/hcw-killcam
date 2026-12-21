// Optional local estimate. RuneLite makes the eligibility decision.
const fs = require('node:fs');
const path = require('node:path');
const {Worker} = require('node:worker_threads');

function sources(dir) {
  return fs.readdirSync(dir, {withFileTypes: true}).flatMap(entry => {
    const file = path.join(dir, entry.name);
    if (entry.isDirectory()) return sources(file);
    if (!entry.name.endsWith('.java')) return [];
    // Java 11 strings and chars can contain comment delimiters.
    return [fs.readFileSync(file, 'utf8').replace(/\r\n/g, '\n')
      .replace(/"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\/\*[\s\S]*?\*\/|\/\/[^\n]*/g,
        token => token.startsWith('/') ? '' : token)];
  });
}

// An installed editor may already have the offline tokenizer and both BPE tables.
async function offlineCounts(directory, names, source) {
  const worker = new Worker(path.resolve(directory, 'tikTokenizerWorker.js'));
  let id = 0;
  function call(fn, ...args) {
    return new Promise((resolve, reject) => {
      function error(err) {
        worker.off('message', receive);
        reject(err);
      }
      function receive(message) {
        worker.off('error', error);
        if (message.err) reject(message.err);
        else resolve(message.res);
      }
      worker.once('error', error);
      worker.once('message', receive);
      worker.postMessage({id: ++id, fn, args});
    });
  }
  try {
    for (const name of names) {
      const key = await call('init', path.join(directory, name + '.tiktoken'), name, true);
      console.log(name, (await call('encode', key, source)).length);
    }
  } finally {
    await worker.terminate();
  }
}

async function main() {
  const source = sources(path.resolve(__dirname, '../main/java')).join('\n');
  const encodings = ['cl100k_base', 'o200k_base'];
  if (process.argv[2]) return offlineCounts(process.argv[2], encodings, source);
  const {getEncoding} = require('js-tiktoken');
  for (const name of encodings) console.log(name, getEncoding(name).encode(source).length);
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
