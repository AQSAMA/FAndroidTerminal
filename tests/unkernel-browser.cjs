// SPDX-License-Identifier: GPL-3.0-only
// From repository root, after running scripts/prepare_unkernel.py app/build/generated/unkernelAssets:
// node tests/unkernel-browser.cjs <directory with pinned unkernel.wasm and alpine.erofs> [chromium]
// Requires playwright, JSPI-capable Chromium, curl and access to the official Alpine CDN.
const { chromium } = require('playwright');
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const { execFile } = require('node:child_process');
const run = require('node:util').promisify(execFile);
const stage = process.argv[2];
const origin = 'https://unkernel.fandroid.invalid';
const mirror = /^\/mirror\/alpine\/v3\.24\/(main|community)\/aarch64\/(?:APKINDEX\.tar\.gz|[a-zA-Z0-9][a-zA-Z0-9._+-]{0,180}\.apk)$/;
const root = 'app/src/main/assets/unkernel/';
const generated = 'app/build/generated/unkernelAssets/unkernel/';
const pins = {
  'unkernel.wasm': '462be42ae29e3b0797dbb49fd55bf1a092d8b7f31c4dcd781c42038edd52d61b',
  'alpine.erofs': '562fe5903b78ff621cb06ba89c16a07a62eb951fbbad3a2873975a09541c28bc'
};
const mime = {mjs: 'application/javascript', wasm: 'application/wasm', html: 'text/html', css: 'text/css'};
async function main() {
  const browser = await chromium.launch({headless: true, executablePath: process.argv[3], args: ['--disable-gpu']});
  try {
    const page = await browser.newPage({viewport: {width: 394, height: 697}, deviceScaleFactor: 2});
    page.on('pageerror', console.error);
    page.on('console', message => { if (message.type() === 'error') console.error(message.text()); });
    let online = true;
    let network = 0;
    await page.route('**/*', async route => {
      const url = new URL(route.request().url());
      assert.equal(url.origin, origin);
      const file = url.pathname.slice(1);
      if (mirror.test(url.pathname)) {
        assert.ok(online, 'No network in offline guest');
        network++;
        const href = 'https://dl-cdn.alpinelinux.org' + url.pathname.slice(7);
        console.log('GET', href);
        try {
          const {stdout} = await run('curl', ['--max-time', '45', '-fsS', href], {encoding: 'buffer', maxBuffer: 32 << 20});
          return route.fulfill({body: stdout, contentType: 'application/octet-stream'});
        } catch (e) {
          console.error(e.message);
          return route.fulfill({status: 502});
        }
      }
      assert.match(file, /^[A-Za-z0-9.-]+$/);
      let body;
      if (Object.hasOwn(pins, file)) {
        body = fs.readFileSync(path.join(stage, file));
        assert.equal(crypto.createHash('sha256').update(body).digest('hex'), pins[file]);
      } else {
        body = fs.readFileSync((fs.existsSync(root + file) ? root : generated) + file);
      }
      // Test-only readout of xterm's displayed buffer, without a guest or Android bridge.
      if (file === 'console.mjs') {
        body = body.toString()
          .replace('openGuest().catch(async e => {', 'openGuest().catch(async e => {console.error(e.stack);')
          .replace('const current = vm;', [
            'const current = vm;',
            'const realWrite = vm.write.bind(vm), realSync = vm.sync.bind(vm);',
            'window.bootAcceptedInput = false;',
            'vm.write = () => { window.bootAcceptedInput = true; };',
            'input("x"); vm.write = realWrite;',
            'window.stallSync = () => { vm.sync = () => new Promise(() => {}); };',
            'window.restoreSync = () => { vm.sync = realSync; };'
          ].join('\n')) +
          '\nwindow.screenText=()=>Array.from({length:term.buffer.active.length},(_,i)=>term.buffer.active.getLine(i).translateToString(true)).join("\\n");';
      }
      return route.fulfill({body, contentType: mime[file.split('.').pop()] || 'application/octet-stream'});
    });
    async function boot() {
      await page.goto(origin + '/index.html?packages=' + (online ? 'on' : 'off'));
      await page.waitForFunction(() => document.title !== 'boot');
      assert.equal(await page.title(), 'active', await page.locator('#message').textContent());
      assert.equal(await page.evaluate(() => window.bootAcceptedInput), false);
    }
    async function command(input, expected) {
      await page.locator('.xterm-helper-textarea').focus();
      await page.keyboard.type(input);
      await page.keyboard.press('Enter');
      await page.waitForFunction(s => window.screenText().includes(s), expected);
      console.log(await page.evaluate(() => window.screenText().trim().slice(-200)));
    }
    async function stop() {
      await page.evaluate(() => window.requestSyncAndStop());
      assert.equal(await page.title(), 'off');
    }
    await boot();
    assert.equal(await page.locator('#status').innerText(), 'Alpine VM');
    assert.equal(await page.locator('#network').innerText(), 'Package downloads allowed');
    assert.deepEqual(await page.locator('footer button').allTextContents(), ['Esc', 'Tab', 'Ctrl', '←', '↑', '↓', '→', '↵']);
    await command('echo $((37 * 37)) > ~/persist; cat ~/persist', '1369');
    await page.click('#packages');
    await page.click('#update');
    await page.waitForFunction(() => !document.getElementById('install').disabled, null, {timeout: 185000});
    console.log(await page.locator('#response').innerText());
    assert.equal(await page.locator('#response').innerText(), 'Package index refreshed');
    await page.fill('#name', 'tree');
    await page.click('#install');
    await page.waitForFunction(() => !document.getElementById('install').disabled, null, {timeout: 185000});
    const result = await page.locator('#response').innerText();
    console.log(result);
    assert.match(result, /^Installed tree \S+$/);
    assert.ok(await page.locator('#command-output').isHidden());
    await page.click('#details-label');
    assert.match(await page.locator('#command-output').innerText(), /Installing tree/);
    await page.click('#details-label');
    assert.ok(network > 0);
    await page.screenshot({path: path.join(stage, 'unkernel-packages.png')});
    assert.ok(await page.locator('#install').isHidden());
    assert.ok(await page.locator('#done').isVisible());
    const beforeUpgrade = network;
    await page.click('#done');
    assert.ok(await page.locator('#manager').isHidden());
    await page.click('#packages');
    await page.click('#another');
    assert.equal(await page.locator('#name').inputValue(), '');
    assert.equal(await page.evaluate(() => document.activeElement.id), 'name');
    assert.equal(network, beforeUpgrade);
    const confirm = page.getByRole('dialog', {name: 'Upgrade all packages?'});
    await page.click('#upgrade');
    assert.ok(await confirm.isVisible());
    assert.match(await confirm.innerText(), /Android apps and other environments stay unchanged/);
    assert.equal(await page.evaluate(() => document.activeElement.id), 'upgrade-cancel');
    await confirm.getByRole('button', {name: 'Cancel', exact: true}).click();
    assert.ok(await confirm.isHidden());
    assert.equal(network, beforeUpgrade);
    assert.equal(await page.locator('#response').innerText(), result);
    await page.click('#upgrade');
    assert.ok(await page.evaluate(() => window.closeManager()));
    assert.ok(await confirm.isHidden());
    assert.ok(await page.locator('#manager').isVisible());
    assert.equal(network, beforeUpgrade);
    await page.click('#upgrade');
    await confirm.getByRole('button', {name: 'Upgrade all', exact: true}).click();
    assert.ok(await confirm.isHidden());
    await page.waitForFunction(() => !document.getElementById('upgrade').disabled, null, {timeout: 185000});
    console.log(await page.locator('#response').innerText());
    assert.match(await page.locator('#response').innerText(), /^(Upgraded \d+ packages?|Package upgrade complete)$/);
    await page.fill('#name', 'fandroid-nonexistent-fixture-package-0');
    await page.click('#install');
    await page.waitForFunction(() => !document.getElementById('install').disabled, null, {timeout: 185000});
    assert.equal(await page.locator('#response').innerText(), 'Package action failed');
    assert.ok(await page.locator('#command-output').isHidden());
    await page.click('#details-label');
    assert.match(await page.locator('#command-output').innerText(), /no such package/);
    assert.ok(await page.evaluate(() => window.closeManager()));
    await stop();
    online = false;
    await boot();
    assert.equal(await page.locator('#status').innerText(), 'Alpine VM');
    assert.equal(await page.locator('#network').innerText(), 'Network off');
    await command('cat ~/persist; tree --version', 'tree v');
    assert.ok(await page.evaluate(() => window.screenText().includes('1369')));
    await command('uname -sr; cat /etc/alpine-release', '3.24.4');
    await command('mkdir -p notes; mv persist notes/; tree notes', '1 file');
    await page.waitForFunction(() => window.screenText().trim().endsWith('⇒'));
    await page.screenshot({path: path.join(stage, 'unkernel-console.png')});
    await page.click('#packages');
    assert.ok(await page.locator('#add').isHidden());
    assert.ok(await page.locator('#maintenance').isHidden());
    assert.ok(await page.evaluate(() => window.closeManager()));
    await stop();
    await page.setViewportSize({width: 338, height: 420});
    await page.goto(origin + '/index.html?packages=off&lang=ar&reader=on');
    await page.waitForFunction(() => document.title === 'active');
    assert.equal(await page.locator('html').getAttribute('dir'), 'rtl');
    assert.equal(await page.locator('main').getAttribute('dir'), 'ltr');
    assert.equal(await page.locator('#status').innerText(), 'ألباين الافتراضي');
    assert.equal(await page.locator('#network').innerText(), 'بلا شبكة');
    for (const width of [300, 320, 338, 360, 376, 411]) {
      await page.setViewportSize({width, height: 420});
      assert.ok(await page.locator('footer').evaluate(el => el.scrollWidth <= el.clientWidth));
      for (const id of ['esc', 'tab', 'ctrl', 'left', 'up', 'down', 'right', 'enter']) {
        const key = await page.locator('#' + id).boundingBox();
        assert.ok(key && key.x >= 0 && key.x + key.width <= width + 0.01 && key.width >= 40, 'visible key: ' + id);
      }
    }
    await page.setViewportSize({width: 338, height: 420});
    await command('cat notes/persist', '1369');
    await page.screenshot({path: path.join(stage, 'unkernel-ar.png')});
    await page.evaluate(() => window.stallSync());
    await page.evaluate(() => window.requestSyncAndStop());
    assert.equal(await page.title(), 'unsaved');
    await command('echo $((59 * 59))', '3481');
    await page.evaluate(() => window.restoreSync());
    await stop();
    console.log('PASS: boot input blocked; hung sync timed out, input recovered and retry saved the disk');
    console.log('PASS: console input, apk update/add/upgrade, sync, offline reboot, persisted files, Arabic and screen reader mode');
  } finally {
    await browser.close();
  }
}
main().catch(e => { console.error(e); process.exitCode = 1; });
