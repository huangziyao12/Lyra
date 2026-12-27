'use strict';
// 用法：node test/run.js test/smoke.js —— 以测试模式启动 Electron，执行脚本后自动退出
// 测试使用独立 userData 目录，避免与用户正在运行的 Lyra 实例抢单实例锁/缓存
const { spawn } = require('child_process');
const fs = require('fs');
const os = require('os');
const path = require('path');

const script = path.resolve(__dirname, '..', process.argv[2] || 'test/smoke.js');
const electron = require('electron');
const appPath = path.join(__dirname, '..');
// 打包版测试：LYRA_TEST_EXE 指向打包后的 Lyra.exe（如 release/win-unpacked/Lyra.exe），直接测成品
const exe = process.env.LYRA_TEST_EXE ? path.resolve(process.env.LYRA_TEST_EXE) : electron;
const args = process.env.LYRA_TEST_EXE ? [] : [appPath];
const userData = process.env.LYRA_TEST_USERDATA || path.join(os.tmpdir(), 'lyra-test-' + process.pid);
fs.mkdirSync(userData, { recursive: true });
args.push(`--user-data-dir=${userData}`);
const child = spawn(exe, args, {
  stdio: 'inherit',
  env: Object.assign({}, process.env, { LYRA_TEST: script }),
});
child.on('exit', (code) => process.exit(code || 0));