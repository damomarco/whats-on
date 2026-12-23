// Packs the code into the compose file: node deploy/pack.js  ->  deploy/out/*.yaml
// The files in deploy/out are ignored by git: put your own keys and addresses in them.
const fs = require('fs'), path = require('path'), { execFileSync } = require('child_process');
const root = path.join(__dirname, '..'), out = path.join(__dirname, 'out');
fs.mkdirSync(out, { recursive: true });
function pack(name, cwd, files) {
  // relative paths only: some tar builds read "C:" as a remote host
  const tgz = 'deploy/out/' + name + '.tgz';
  execFileSync('tar', ['-czf', path.relative(cwd, path.join(root, tgz)).split(path.sep).join('/'), ...files], { cwd });
  const b64 = fs.readFileSync(path.join(root, tgz)).toString('base64');
  const yaml = fs.readFileSync(path.join(__dirname, name + '.compose.yaml'), 'utf8').replace('__APP_B64__', b64);
  fs.writeFileSync(path.join(out, name + '.compose.yaml'), yaml);
  console.log('deploy/out/' + name + '.compose.yaml (' + b64.length + ' characters of code)');
}
pack('server', root, ['server.js', 'public']);
