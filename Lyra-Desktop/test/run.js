'use strict';
// 用法：node test/run.js test/smoke.js —— 以测试模式启动 Electron，执行脚本后自动退出
const { spawn } = require('child_process');
const path = require('path');

const script = path.resolve(__dirname, '..', process.argv[2] || 'test/smoke.js');
const electron = require('electron');
const child = spawn(electron, [path.join(__dirname, '..')], {
  stdio: 'inherit',
  env: Object.assign({}, process.env, { LYRA_TEST: script }),
});
child.on('exit', (code) => process.exit(code || 0));