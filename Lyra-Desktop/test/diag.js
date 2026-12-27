'use strict';
module.exports = async function (win) {
  const logs = [];
  win.webContents.on('console-message', (_e, level, message, line, source) => {
    logs.push(`[console:${level}] ${message} @${source}:${line}`);
  });
  win.webContents.on('preload-error', (_e, p, err) => console.log('[preload-error]', p, err));
  await new Promise((r) => setTimeout(r, 4000));
  const run = (c) => win.webContents.executeJavaScript(c, true).catch((e) => 'ERR: ' + e.message);
  console.log('view length:', await run(`document.getElementById('view').innerHTML.length`));
  console.log('view head:', (await run(`document.getElementById('view').innerHTML.slice(0,600)`)));
  console.log('globals:', await run(`JSON.stringify({U: typeof U, Views: typeof Views, Player: typeof Player, App: typeof App, lyra: typeof lyra, stack: __LYRA__ && __LYRA__.S.stack.length, route: __LYRA__ && __LYRA__.S.route})`));
  console.log('app.html:', await run(`document.getElementById('app').className`));
  console.log('LOGS:\n' + logs.join('\n'));
};